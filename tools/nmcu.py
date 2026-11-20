#!/usr/bin/env python3
"""Хост-клиент протокола NodeMCU (docs/protocol.md) для проверки прошивки с компьютера.

Примеры:
  tools/.venv/bin/python tools/nmcu.py hello
  tools/.venv/bin/python tools/nmcu.py status
  tools/.venv/bin/python tools/nmcu.py scan --cancel-after 2
  tools/.venv/bin/python tools/nmcu.py ping 192.168.1.1 --count 4 --cancel-after 2
  tools/.venv/bin/python tools/nmcu.py ports 192.168.1.1 --profile range --from 1 --to 1024
  tools/.venv/bin/python tools/nmcu.py raw '{"v":1,"type":"cmd","name":"x","id":"c-1","data":{}}'
  tools/.venv/bin/python tools/nmcu.py session --fifo /tmp/nmcu.fifo --log /tmp/nmcu.log

session спрашивает SSID и пароль в терминале (пароль — через getpass, не
отображается и не пишется в лог), подключает плату к Wi-Fi и затем выполняет
команды, построчно записываемые в FIFO: hello | status | scan [full] [N] [ping=<ip>] [hint=<ip>[/<mac>]] [stage=<этап>] |
wifiscan [cancel] | ping <ip> [--count N] [--interval-ms MS] [--timeout-ms MS]
[--cancel-after K] | ports <ip> [--profile P] [--from A --to B] [--mac M] [--cancel-after N]
[--cancel-stage service_probe] [--busy] | wifi (повторить подключение) | raw <json> | quit.
scan ping=<ip> во время скана отправляет ping_start (ожидается BUSY).
"""

import argparse
import getpass
import glob
import json
import os
import shlex
import sys
import threading
import time

import serial  # pyserial

PROTOCOL = 1


def default_port():
    ports = sorted(glob.glob("/dev/cu.usbserial-*") + glob.glob("/dev/cu.wchusbserial*"))
    return ports[0] if ports else None


def redact(line):
    try:
        obj = json.loads(line)
    except ValueError:
        return line
    data = obj.get("data")
    if isinstance(data, dict) and "password" in data:
        data["password"] = "***"
        return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
    return line


class Board:
    def __init__(self, port, log_path=None, quiet=False):
        self.ser = serial.Serial()
        self.ser.port = port
        self.ser.baudrate = 115200
        self.ser.timeout = 0.1
        # NodeMCU: RTS -> EN (reset), DTR -> GPIO0. macOS поднимает обе линии при open;
        # pyserial снимает сначала DTR, затем RTS, и одиночный RTS сбрасывает плату.
        # Поэтому пропускаем его установку DTR (dsrdtr=True на время open)
        # и снимаем линии вручную: сначала RTS, потом DTR.
        self.ser.dsrdtr = True
        self.ser.rtscts = False
        self.ser.open()
        self.ser.rts = False
        self.ser.dtr = False
        self.seq = 0
        self.buf = b""
        self.log = open(log_path, "a", encoding="utf-8") if log_path else None
        self.quiet = quiet
        self.t0 = time.time()

    def _emit(self, direction, text):
        stamp = "%8.3f" % (time.time() - self.t0)
        line = "%s %s %s" % (stamp, direction, text)
        if not self.quiet:
            print(line, flush=True)
        if self.log:
            self.log.write(line + "\n")
            self.log.flush()

    def next_id(self):
        self.seq += 1
        return "c-%06d" % self.seq

    def send(self, name, data=None, cmd_id=None):
        cmd_id = cmd_id or self.next_id()
        obj = {"v": PROTOCOL, "type": "cmd", "name": name, "id": cmd_id, "data": data or {}}
        line = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
        self._emit(">>", redact(line))
        self.ser.write(line.encode("utf-8") + b"\n")
        self.ser.flush()
        return cmd_id

    def send_raw(self, line):
        self._emit(">>", redact(line))
        self.ser.write(line.encode("utf-8") + b"\n")
        self.ser.flush()

    def read_event(self, timeout):
        """Возвращает следующий JSON-объект (или None по таймауту). Не-JSON строки логируются как шум."""
        deadline = time.time() + timeout
        while time.time() < deadline:
            if b"\n" in self.buf:
                raw, self.buf = self.buf.split(b"\n", 1)
                text = raw.rstrip(b"\r").decode("utf-8", errors="replace")
                if not text.strip():
                    continue
                try:
                    obj = json.loads(text)
                except ValueError:
                    self._emit("~~", repr(text[:120]))
                    continue
                self._emit("<<", text)
                return obj
            chunk = self.ser.read(4096)
            if chunk:
                self.buf += chunk
        return None

    def wait_terminal(self, cmd_id, timeout, on_event=None):
        """Ждёт result/error/done/cancelled для cmd_id. timeout — тишина без событий."""
        while True:
            ev = self.read_event(timeout)
            if ev is None:
                print("!! timeout: no events for %.1fs" % timeout, flush=True)
                return None
            if on_event:
                on_event(ev)
            if ev.get("id") == cmd_id and ev.get("name") in ("result", "error", "done", "cancelled"):
                return ev

    def hello(self):
        for attempt in range(3):
            cid = self.send("hello", {"protocol": PROTOCOL, "app": "nmcu.py"})
            ev = self.wait_terminal(cid, 2.0)
            if ev is not None:
                return ev
        return None


def run_scan(board, cancel_after=None, ping_ip=None, full=False, hints=None, cancel_stage=None):
    """scan_start. full — полный режим; hints — [{"ip":..,"mac":..}]; cancel_stage — cancel на начале этапа."""
    devices = {}
    state = {"cancel_sent": False, "ping_sent": False}
    cid = board.next_id()

    def dev(d):
        return devices.setdefault(d.get("ip"), {"mac": d.get("mac"), "source": d.get("source"), "rtt": None,
                                                "info": []})

    def cancel():
        if not state["cancel_sent"]:
            state["cancel_sent"] = True
            board.send("cancel", {"target_id": cid})

    def on_event(ev):
        if ev.get("id") != cid:
            return
        d = ev.get("data", {})
        name = ev.get("name")
        if ping_ip and not state["ping_sent"] and name == "progress":
            # Проверка BUSY: вторая длительная операция во время скана.
            state["ping_sent"] = True
            board.send("ping_start", {"ip": ping_ip, "count": 4, "interval_ms": 1000, "timeout_ms": 1000})
        if name == "progress" and cancel_stage and d.get("stage") == cancel_stage:
            cancel()
        if name == "device_found":
            x = dev(d)
            x["mac"] = d.get("mac") or x["mac"]
            if cancel_after is not None and len(devices) >= cancel_after:
                cancel()
        elif name == "device_info":
            x = dev(d)
            x["mac"] = d.get("mac") or x["mac"]
            fields = d.get("fields", {})
            if "rtt_ms" in fields:
                x["rtt"] = fields["rtt_ms"]
            rest = {k: v for k, v in fields.items() if k != "rtt_ms"}
            if rest:
                x["info"].append((d.get("source"), rest))

    data = {"mode": "full" if full else "quick"}
    if hints:
        data["hints"] = hints
    started = time.time()
    board.send("scan_start", data, cmd_id=cid)
    end = board.wait_terminal(cid, 6.0, on_event)
    elapsed = time.time() - started
    print("\n== %s, %d devices, %.1fs" % (end.get("name") if end else "TIMEOUT", len(devices), elapsed))

    def ip_key(ip):
        return tuple(int(x) for x in ip.split("."))

    for ip in sorted(devices, key=ip_key):
        x = devices[ip]
        rtt = "" if x["rtt"] is None else "%s ms" % x["rtt"]
        print("  %-15s %s  %-5s %s" % (ip, x["mac"], x["source"], rtt))
        for source, fields in x["info"]:
            print("      %-8s %s" % (source, json.dumps(fields, ensure_ascii=False)))
    if end:
        print("  %s" % json.dumps(end.get("data", {}), ensure_ascii=False))
    return end, devices


def parse_hint(text):
    """"ip" или "ip/mac" → объект hint протокола."""
    ip, _, mac = text.partition("/")
    return {"ip": ip, "mac": mac} if mac else {"ip": ip}


def run_wifi_scan(board, cancel=False):
    networks = []
    cid = board.next_id()

    def on_event(ev):
        if ev.get("id") == cid and ev.get("name") == "wifi_network":
            networks.append(ev.get("data", {}))
            if cancel and len(networks) == 1:
                board.send("cancel", {"target_id": cid})

    board.send("wifi_scan", {}, cmd_id=cid)
    end = board.wait_terminal(cid, 6.0, on_event)
    print("\n== %s, %d networks" % (end.get("name") if end else "TIMEOUT", len(networks)))
    for n in networks:
        print("  %-32s %4s dBm  ch%-2s %-8s %s" % (n.get("ssid"), n.get("rssi"), n.get("channel"), n.get("auth"), n.get("bssid")))
    return end, networks


def run_ping(board, ip, count=4, interval_ms=1000, timeout_ms=1000, cancel_after=None):
    """ping_start; cancel_after — отправить cancel после K выборок."""
    samples = []
    cid = board.next_id()

    def on_event(ev):
        if ev.get("id") == cid and ev.get("name") == "ping_sample":
            samples.append(ev.get("data", {}))
            if cancel_after is not None and len(samples) == cancel_after:
                board.send("cancel", {"target_id": cid})

    started = time.time()
    board.send("ping_start", {"ip": ip, "count": count, "interval_ms": interval_ms, "timeout_ms": timeout_ms},
               cmd_id=cid)
    end = board.wait_terminal(cid, 6.0, on_event)
    elapsed = time.time() - started
    name = end.get("name") if end else "TIMEOUT"
    print("\n== ping %s: %s, %d samples, %.1fs" % (ip, name, len(samples), elapsed))
    for smp in samples:
        rtt = "" if smp.get("rtt_ms") is None else "%s ms" % smp.get("rtt_ms")
        print("  seq=%-3s %-7s %s" % (smp.get("seq"), smp.get("status"), rtt))
    if end:
        print("  %s" % json.dumps(end.get("data", {}), ensure_ascii=False))
    return end, samples


def run_ports(board, ip, profile="popular", frm=None, to=None, mac=None, cancel_after=None, cancel_stage=None,
              busy=False):
    """ports_start; cancel_after — cancel, когда проверено N портов; busy — во время скана
    отправить ping_start и ports_start (ожидается BUSY)."""
    opened = []
    infos = []
    other = []
    state = {"cancelled": False, "busy_sent": False, "last": None}
    cid = board.next_id()

    def cancel():
        if not state["cancelled"]:
            state["cancelled"] = True
            board.send("cancel", {"target_id": cid})

    def on_event(ev):
        if ev.get("id") != cid:
            return
        name = ev.get("name")
        d = ev.get("data", {})
        if name == "port_result":
            (opened if d.get("state") == "open" else other).append(d)
        elif name == "port_info":
            infos.append(d)
        elif name == "progress":
            state["last"] = d
            if busy and not state["busy_sent"]:
                state["busy_sent"] = True
                board.send("ping_start", {"ip": ip, "count": 1, "interval_ms": 1000, "timeout_ms": 1000})
                board.send("ports_start", {"ip": ip, "profile": "popular"})
            if cancel_after is not None and d.get("stage") == "ports" and (d.get("completed") or 0) >= cancel_after:
                cancel()
            if cancel_stage and d.get("stage") == cancel_stage:
                cancel()

    data = {"ip": ip, "profile": profile}
    if profile == "range":
        data["from"] = frm
        data["to"] = to
    if mac:
        data["mac"] = mac
    started = time.time()
    board.send("ports_start", data, cmd_id=cid)
    end = board.wait_terminal(cid, 6.0, on_event)
    elapsed = time.time() - started
    name = end.get("name") if end else "TIMEOUT"
    print("\n== ports %s %s: %s, open %d, %.1fs" % (ip, profile, name, len(opened), elapsed))
    for d in sorted(opened, key=lambda x: x.get("port")):
        print("  %5s/tcp open   %s" % (d.get("port"), d.get("service_guess", "")))
    for d in other:
        print("  %5s/tcp %s" % (d.get("port"), d.get("state")))
    for d in infos:
        print("  %5s %-4s %s" % (d.get("port"), d.get("source"), json.dumps(d.get("fields", {}), ensure_ascii=False)))
    if end:
        print("  %s" % json.dumps(end.get("data", {}), ensure_ascii=False))
    return end, opened, infos


def add_ports_args(p):
    p.add_argument("ip")
    p.add_argument("--profile", choices=["popular", "range", "all"], default="popular")
    p.add_argument("--from", dest="frm", type=int, default=1)
    p.add_argument("--to", type=int, default=1024)
    p.add_argument("--mac", help="MAC цели для адресного ARP")
    p.add_argument("--cancel-after", type=int, help="отправить cancel, когда проверено N портов")
    p.add_argument("--cancel-stage", help="отправить cancel в начале этапа (service_probe)")
    p.add_argument("--busy", action="store_true", help="во время скана отправить ping_start и ports_start")


def ports_from_args(board, a):
    return run_ports(board, a.ip, a.profile, a.frm, a.to, a.mac, a.cancel_after, a.cancel_stage, a.busy)


def add_ping_args(p):
    p.add_argument("ip")
    p.add_argument("--count", type=int, default=4)
    p.add_argument("--interval-ms", type=int, default=1000)
    p.add_argument("--timeout-ms", type=int, default=1000)
    p.add_argument("--cancel-after", type=int, help="отправить cancel после K выборок")


def wifi_connect(board, ssid=None):
    ssid = ssid or input("SSID: ")
    password = getpass.getpass("Пароль Wi-Fi (не отображается): ")
    cid = board.send("wifi_connect", {"ssid": ssid, "password": password})
    password = None  # noqa: F841 — не держим копию дольше нужного
    return board.wait_terminal(cid, 6.0)


def session(board, fifo_path):
    if board.hello() is None:
        print("!! плата не ответила на hello", flush=True)
    wifi_connect(board)
    if not os.path.exists(fifo_path):
        os.mkfifo(fifo_path)
    print("\nОжидаю команды в %s (hello|status|scan [full] [N] [hint=IP/MAC] [stage=X]|wifiscan|ping|ports|wifi|raw <json>|quit)" % fifo_path, flush=True)
    ping_parser = argparse.ArgumentParser(prog="ping", add_help=False)
    add_ping_args(ping_parser)
    ports_parser = argparse.ArgumentParser(prog="ports", add_help=False)
    add_ports_args(ports_parser)

    while True:
        with open(fifo_path, "r", encoding="utf-8") as fifo:
            for line in fifo:
                cmd = line.strip()
                if not cmd:
                    continue
                if cmd == "quit":
                    return
                if cmd == "hello":
                    board.hello()
                elif cmd == "status":
                    board.wait_terminal(board.send("wifi_status"), 3.0)
                elif cmd.startswith("wifiscan"):
                    run_wifi_scan(board, cancel=cmd.endswith("cancel"))
                elif cmd == "wifi":
                    wifi_connect(board)
                elif cmd.startswith("scan"):
                    # scan [full] [N] [ping=IP] [hint=IP[/MAC]]... [stage=ИМЯ]
                    cancel_after = None
                    ping_ip = None
                    full = False
                    hints = []
                    stage = None
                    for part in cmd.split()[1:]:
                        if part == "full":
                            full = True
                        elif part.startswith("ping="):
                            ping_ip = part[5:]
                        elif part.startswith("hint="):
                            hints.append(parse_hint(part[5:]))
                        elif part.startswith("stage="):
                            stage = part[6:]
                        else:
                            cancel_after = int(part)
                    run_scan(board, cancel_after, ping_ip, full, hints or None, stage)
                elif cmd.startswith("ping "):
                    try:
                        a = ping_parser.parse_args(shlex.split(cmd)[1:])
                    except SystemExit:
                        print("?? ping <ip> [--count N] [--interval-ms MS] [--timeout-ms MS] [--cancel-after K]",
                              flush=True)
                        continue
                    run_ping(board, a.ip, a.count, a.interval_ms, a.timeout_ms, a.cancel_after)
                elif cmd.startswith("ports "):
                    try:
                        a = ports_parser.parse_args(shlex.split(cmd)[1:])
                    except SystemExit:
                        print("?? ports <ip> [--profile popular|range|all] [--from A --to B] [--cancel-after N]", flush=True)
                        continue
                    ports_from_args(board, a)
                elif cmd.startswith("raw "):
                    board.send_raw(cmd[4:])
                    while board.read_event(1.0) is not None:
                        pass
                else:
                    print("?? неизвестная команда: %s" % cmd, flush=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port", default=default_port())
    ap.add_argument("--log")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("hello")
    sub.add_parser("status")
    wp = sub.add_parser("wifiscan")
    wp.add_argument("--cancel", action="store_true", help="отменить после первой сети")
    sp = sub.add_parser("scan")
    sp.add_argument("--cancel-after", type=int, help="отправить cancel после N найденных устройств")
    sp.add_argument("--ping-during", metavar="IP", help="отправить ping_start во время скана (ожидается BUSY)")
    sp.add_argument("--full", action="store_true", help="полный режим (имена, сервисы, повторы)")
    sp.add_argument("--hint", action="append", metavar="IP[/MAC]", help="известное устройство для полного режима")
    sp.add_argument("--cancel-stage", metavar="STAGE", help="отправить cancel в начале этапа (mdns, upnp, ...)")
    pp = sub.add_parser("ping")
    add_ping_args(pp)
    pts = sub.add_parser("ports")
    add_ports_args(pts)
    rp = sub.add_parser("raw")
    rp.add_argument("line")
    rp.add_argument("--wait", type=float, default=2.0)
    mp = sub.add_parser("monitor")
    mp.add_argument("--seconds", type=float, default=10.0)
    ssp = sub.add_parser("session")
    ssp.add_argument("--fifo", required=True)
    args = ap.parse_args()

    if not args.port:
        sys.exit("Порт не найден: подключите NodeMCU или укажите --port")
    board = Board(args.port, args.log)

    if args.cmd == "hello":
        sys.exit(0 if board.hello() else 1)
    if args.cmd == "status":
        board.hello()
        board.wait_terminal(board.send("wifi_status"), 3.0)
    elif args.cmd == "wifiscan":
        board.hello()
        run_wifi_scan(board, args.cancel)
    elif args.cmd == "scan":
        board.hello()
        hints = [parse_hint(h) for h in args.hint] if args.hint else None
        run_scan(board, args.cancel_after, args.ping_during, args.full, hints, args.cancel_stage)
    elif args.cmd == "ping":
        board.hello()
        run_ping(board, args.ip, args.count, args.interval_ms, args.timeout_ms, args.cancel_after)
    elif args.cmd == "ports":
        board.hello()
        ports_from_args(board, args)
    elif args.cmd == "raw":
        board.send_raw(args.line)
        while board.read_event(args.wait) is not None:
            pass
    elif args.cmd == "monitor":
        end = time.time() + args.seconds
        while time.time() < end:
            board.read_event(end - time.time())
    elif args.cmd == "session":
        session(board, args.fifo)


if __name__ == "__main__":
    main()
