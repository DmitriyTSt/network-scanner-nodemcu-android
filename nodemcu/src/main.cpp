// Прошивка NodeMCU для network-scanner: USB JSON Lines (docs/protocol.md).
// Команды: hello, wifi_status, wifi_scan, wifi_connect, scan_start(quick|full), ping_start, ports_start, cancel.

#include <Arduino.h>
#include <ArduinoJson.h>
#include <string.h>

#include "config.h"
#include "line_reader.h"
#include "output.h"
#include "ping.h"
#include "port_scan.h"
#include "scanner.h"
#include "subnet.h"
#include "wifi_ctl.h"
#include "wifi_scan.h"

namespace {

enum class OpKind { None, WifiConnect, WifiScan, Scan, Ping, Ports };

struct Operation {
  OpKind kind = OpKind::None;
  char id[cfg::kMaxIdLength + 1] = {};
  uint32_t last_event_ms = 0;
};

netcore::LineReader reader;
Output out;
WifiCtl wifi;
Scanner scanner;
WifiScan wifi_scan;
Ping ping;
PortScan port_scan;
Operation op;
bool hello_done = false;

// ---- события операции -------------------------------------------------------

bool opEvent(const char* name, JsonVariantConst data, bool critical) {
  op.last_event_ms = millis();
  return out.event(name, op.id, data, critical);
}

void finishOp() {
  if (op.kind == OpKind::Scan) scanner.stop();
  if (op.kind == OpKind::WifiScan) wifi_scan.stop();
  if (op.kind == OpKind::Ping) ping.stop();
  if (op.kind == OpKind::Ports) port_scan.stop();
  op.kind = OpKind::None;
  op.id[0] = 0;
}

void failOp(const char* code, const char* message, bool retryable) {
  out.error(op.id, code, message, retryable);
  finishOp();
}

void beginOp(OpKind kind, const char* id) {
  op.kind = kind;
  strncpy(op.id, id, cfg::kMaxIdLength);
  op.id[cfg::kMaxIdLength] = 0;
  op.last_event_ms = millis();
}

// ---- команды ------------------------------------------------------------------

void result(const char* id, JsonVariantConst data) { out.event("result", id, data, true); }

void cmdHello(const char* id, JsonObjectConst data) {
  JsonVariantConst p = data["protocol"];
  if (!p.isNull() && (!p.is<int>() || p.as<int>() < cfg::kProtocolVersion)) {
    out.error(id, "PROTOCOL_MISMATCH", "Unsupported protocol version", false);
    return;
  }
  // Повторный hello начинает новый протокольный сеанс: прежняя операция
  // не восстанавливается, её неотправленные события отбрасываются.
  if (op.kind == OpKind::WifiConnect) wifi.cancel();
  finishOp();
  out.clear();
  hello_done = true;
  JsonDocument d;
  d["protocol"] = cfg::kProtocolVersion;
  d["firmware"] = FIRMWARE_VERSION;
  d["board"] = "esp8266";
  d["ready"] = true;
  d["mac"] = WiFi.macAddress();
  JsonArray caps = d["capabilities"].to<JsonArray>();
  caps.add("wifi_scan");
  caps.add("ping");
  caps.add("scan_full");
  caps.add("rdns");
  caps.add("scan_hints");
  caps.add("ports");
  result(id, d.as<JsonVariantConst>());
}

void cmdWifiStatus(const char* id) {
  JsonDocument d;
  wifi.fillStatus(d.to<JsonObject>());
  result(id, d.as<JsonVariantConst>());
}

void wipeString(JsonVariant v) {
  // ArduinoJson хранит копию строки в своём пуле — затираем её на месте.
  const char* s = v.as<const char*>();
  if (s) memset(const_cast<char*>(s), 0, strlen(s));
}

void cmdWifiConnect(const char* id, JsonObject data) {
  JsonVariant ssid = data["ssid"];
  JsonVariant pass = data["password"];
  if (!ssid.is<const char*>() || !pass.is<const char*>()) {
    wipeString(pass);
    out.error(id, "INVALID_ARGUMENT", "ssid and password must be strings", false);
    return;
  }
  size_t ssid_len = strlen(ssid.as<const char*>());
  size_t pass_len = strlen(pass.as<const char*>());
  if (ssid_len == 0 || ssid_len > 32 || pass_len > 64) {
    wipeString(pass);
    out.error(id, "INVALID_ARGUMENT", "ssid must be 1-32 bytes, password up to 64 bytes", false);
    return;
  }
  beginOp(OpKind::WifiConnect, id);
  wifi.startConnect(ssid.as<const char*>(), pass.as<const char*>());
  wipeString(pass);
  JsonDocument d;
  d["state"] = "connecting";
  opEvent("wifi_state", d.as<JsonVariantConst>(), false);
}

void cmdWifiScan(const char* id) {
  if (!wifi_scan.start()) {
    out.error(id, "WIFI_ERROR", "Wi-Fi scan could not be started", true);
    return;
  }
  beginOp(OpKind::WifiScan, id);
  JsonDocument d;
  d["state"] = "scanning";
  opEvent("wifi_state", d.as<JsonVariantConst>(), false);
}

void cmdScanStart(const char* id, JsonObjectConst data) {
  const char* mode = data["mode"] | "";
  bool full = strcmp(mode, "full") == 0;
  if (!full && strcmp(mode, "quick") != 0) {
    out.error(id, "INVALID_ARGUMENT", "mode must be quick or full", false);
    return;
  }
  // hints: [{"ip":"a.b.c.d","mac":"aa:bb:.."}] — известные устройства для «пробуждения».
  static Scanner::Hint hints[cfg::kMaxHints];
  uint8_t hint_count = 0;
  JsonVariantConst hv = data["hints"];
  if (!hv.isNull()) {
    if (!full || !hv.is<JsonArrayConst>() || hv.as<JsonArrayConst>().size() > cfg::kMaxHints) {
      out.error(id, "INVALID_ARGUMENT", "hints must be an array of up to 32 objects (mode=full only)", false);
      return;
    }
    for (JsonVariantConst h : hv.as<JsonArrayConst>()) {
      Scanner::Hint& dst = hints[hint_count];
      const char* ip = h["ip"].is<const char*>() ? h["ip"].as<const char*>() : nullptr;
      JsonVariantConst mac = h["mac"];
      bool ok = ip != nullptr && netcore::parseIpv4(ip, &dst.ip);
      dst.has_mac = false;
      if (ok && !mac.isNull()) {
        ok = mac.is<const char*>() && netcore::parseMac(mac.as<const char*>(), dst.mac);
        dst.has_mac = ok;
      }
      if (!ok) {
        out.error(id, "INVALID_ARGUMENT", "hint must have ip and optional mac", false);
        return;
      }
      hint_count++;
    }
  }
  if (!wifi.connected()) {
    out.error(id, "NOT_READY", "Wi-Fi is not connected", true);
    return;
  }
  const char* code = nullptr;
  const char* message = nullptr;
  uint32_t ip = __builtin_bswap32(uint32_t(WiFi.localIP()));
  uint32_t mask = __builtin_bswap32(uint32_t(WiFi.subnetMask()));
  if (!scanner.start(id, wifi.staNetif(), ip, mask, full, hints, hint_count, &code, &message)) {
    out.error(id, code, message, false);
    return;
  }
  beginOp(OpKind::Scan, id);
  JsonDocument d;
  d["stage"] = "discovery";
  d["completed"] = 0;
  opEvent("progress", d.as<JsonVariantConst>(), false);
}

// Целое поле в диапазоне [lo, hi]; дробные числа, строки и отсутствие поля отклоняются.
bool intInRange(JsonVariantConst v, long lo, long hi, long* out) {
  if (!v.is<long>()) return false;
  long x = v.as<long>();
  if (x < lo || x > hi) return false;
  *out = x;
  return true;
}

void cmdPingStart(const char* id, JsonObjectConst data) {
  uint32_t ip = 0;
  long count = 0, interval_ms = 0, timeout_ms = 0;
  if (!data["ip"].is<const char*>() || !netcore::parseIpv4(data["ip"].as<const char*>(), &ip)) {
    out.error(id, "INVALID_ARGUMENT", "ip must be an IPv4 address string", false);
    return;
  }
  if (!intInRange(data["count"], 1, cfg::kPingMaxCount, &count)) {
    out.error(id, "INVALID_ARGUMENT", "count must be an integer 1-20", false);
    return;
  }
  if (!intInRange(data["interval_ms"], cfg::kPingMinMs, cfg::kPingMaxMs, &interval_ms) ||
      !intInRange(data["timeout_ms"], cfg::kPingMinMs, cfg::kPingMaxMs, &timeout_ms)) {
    out.error(id, "INVALID_ARGUMENT", "interval_ms and timeout_ms must be integers 200-5000", false);
    return;
  }
  if (!wifi.connected()) {
    out.error(id, "NOT_READY", "Wi-Fi is not connected", true);
    return;
  }
  if (!ping.start(id, ip, uint8_t(count), uint32_t(interval_ms), uint32_t(timeout_ms))) {
    out.error(id, "OUT_OF_MEMORY", "Cannot allocate ICMP socket", true);
    return;
  }
  beginOp(OpKind::Ping, id);
}

void cmdPortsStart(const char* id, JsonObjectConst data) {
  uint32_t ip = 0;
  if (!data["ip"].is<const char*>() || !netcore::parseIpv4(data["ip"].as<const char*>(), &ip)) {
    out.error(id, "INVALID_ARGUMENT", "ip must be an IPv4 address string", false);
    return;
  }
  const char* profile = data["profile"] | "";
  PortScan::Profile p;
  long from = 1, to = 65535;
  if (strcmp(profile, "popular") == 0) {
    p = PortScan::Profile::Popular;
  } else if (strcmp(profile, "all") == 0) {
    p = PortScan::Profile::All;
  } else if (strcmp(profile, "range") == 0) {
    p = PortScan::Profile::Range;
    if (!intInRange(data["from"], 1, 65535, &from) || !intInRange(data["to"], 1, 65535, &to) || from > to) {
      out.error(id, "INVALID_ARGUMENT", "from and to must be integers 1-65535, from <= to", false);
      return;
    }
  } else {
    out.error(id, "INVALID_ARGUMENT", "profile must be popular, range or all", false);
    return;
  }
  uint8_t mac[6];
  bool has_mac = false;
  JsonVariantConst mv = data["mac"];
  if (!mv.isNull()) {
    if (!mv.is<const char*>() || !netcore::parseMac(mv.as<const char*>(), mac)) {
      out.error(id, "INVALID_ARGUMENT", "mac must be aa:bb:cc:dd:ee:ff", false);
      return;
    }
    has_mac = true;
  }
  if (!wifi.connected()) {
    out.error(id, "NOT_READY", "Wi-Fi is not connected", true);
    return;
  }
  uint32_t self = __builtin_bswap32(uint32_t(WiFi.localIP()));
  uint32_t mask = __builtin_bswap32(uint32_t(WiFi.subnetMask()));
  netcore::Subnet subnet;
  if (!netcore::Subnet::fromIpMask(self, mask, &subnet) || !subnet.contains(ip) || ip == self) {
    out.error(id, "INVALID_ARGUMENT", "ip must be another host in the board subnet", false);
    return;
  }
  port_scan.start(id, wifi.staNetif(), ip, has_mac ? mac : nullptr, p, uint16_t(from), uint16_t(to));
  beginOp(OpKind::Ports, id);
  JsonDocument d;
  d["stage"] = "ports";
  d["completed"] = 0;
  d["total"] = p == PortScan::Profile::Popular ? netcore::popularPortCount() : uint32_t(to - from + 1);
  opEvent("progress", d.as<JsonVariantConst>(), false);
}

void cmdCancel(const char* id, JsonObjectConst data) {
  const char* target = data["target_id"] | "";
  if (op.kind == OpKind::None || strcmp(target, op.id) != 0) {
    out.error(id, "OPERATION_NOT_ACTIVE", "No active operation with this id", false);
    return;
  }
  result(id, JsonVariantConst());
  JsonDocument d;
  if (op.kind == OpKind::Scan) {
    d["checked"] = scanner.checked();
    d["devices"] = scanner.devices();
  } else if (op.kind == OpKind::WifiScan) {
    d["networks"] = wifi_scan.emitted();
  } else if (op.kind == OpKind::Ping) {
    d["sent"] = ping.stats().sent();
    d["received"] = ping.stats().received();
  } else if (op.kind == OpKind::Ports) {
    port_scan.fillCounters(d.to<JsonObject>());
  } else if (op.kind == OpKind::WifiConnect) {
    wifi.cancel();
  }
  opEvent("cancelled", d.as<JsonVariantConst>(), true);
  finishOp();
}

void handleLine(char* line, size_t len) {
  JsonDocument doc;
  DeserializationError err = deserializeJson(doc, line, len);
  if (err || !doc.is<JsonObject>()) {
    out.error(nullptr, "INVALID_JSON", "Line is not a JSON object", false);
    return;
  }
  JsonVariantConst v = doc["v"];
  const char* id = doc["id"] | "";
  if (strlen(id) > cfg::kMaxIdLength) id = "";
  if (!v.is<int>()) {
    out.error(id, "INVALID_ARGUMENT", "Missing protocol field v", false);
    return;
  }
  if (v.as<int>() != cfg::kProtocolVersion) {
    out.error(id, "PROTOCOL_MISMATCH", "Unsupported envelope version", false);
    return;
  }
  const char* type = doc["type"] | "";
  const char* name = doc["name"] | "";
  if (strcmp(type, "cmd") != 0 || !*name || !*id || !doc["data"].is<JsonObject>()) {
    out.error(id, "INVALID_ARGUMENT", "Command must have type=cmd, name, id and data object", false);
    wipeString(doc["data"]["password"]);
    return;
  }
  JsonObject data = doc["data"].as<JsonObject>();
  bool known = !strcmp(name, "hello") || !strcmp(name, "wifi_status") || !strcmp(name, "wifi_connect") ||
               !strcmp(name, "scan_start") || !strcmp(name, "cancel") || !strcmp(name, "wifi_scan") ||
               !strcmp(name, "ping_start") || !strcmp(name, "ports_start");
  if (!known) {
    out.error(id, "INVALID_COMMAND", "Unknown command", false);
  } else if (strcmp(name, "hello") == 0) {
    cmdHello(id, data);
  } else if (!hello_done) {
    out.error(id, "NOT_READY", "Handshake required", true);
  } else if (strcmp(name, "wifi_status") == 0) {
    cmdWifiStatus(id);
  } else if (strcmp(name, "cancel") == 0) {
    cmdCancel(id, data);
  } else if (op.kind != OpKind::None) {
    out.error(id, "BUSY", "Another long operation is running", true);
  } else if (strcmp(name, "wifi_connect") == 0) {
    cmdWifiConnect(id, data);
  } else if (strcmp(name, "scan_start") == 0) {
    cmdScanStart(id, data);
  } else if (strcmp(name, "wifi_scan") == 0) {
    cmdWifiScan(id);
  } else if (strcmp(name, "ping_start") == 0) {
    cmdPingStart(id, data);
  } else if (strcmp(name, "ports_start") == 0) {
    cmdPortsStart(id, data);
  }
  wipeString(doc["data"]["password"]);
}

// ---- цикл -----------------------------------------------------------------------

void readSerial() {
  int budget = 512;
  while (budget-- > 0 && Serial.available() > 0) {
    char c = char(Serial.read());
    switch (reader.feed(c)) {
      case netcore::LineReader::Result::Line:
        handleLine(reader.line(), reader.length());
        reader.clear();
        return;  // по одной команде за проход loop()
      case netcore::LineReader::Result::Overflow:
        out.error(nullptr, "MESSAGE_TOO_LARGE", "Line exceeds 4096 bytes", false);
        break;
      case netcore::LineReader::Result::None:
        break;
    }
  }
}

void stepOperation() {
  const char* code = nullptr;
  const char* message = nullptr;
  switch (op.kind) {
    case OpKind::None:
      return;
    case OpKind::WifiConnect: {
      WifiCtl::Poll p = wifi.poll(&code, &message);
      if (p == WifiCtl::Poll::Connected) {
        JsonDocument d;
        JsonObject o = d.to<JsonObject>();
        wifi.fillStatus(o);
        o.remove("connected");
        o["state"] = "connected";
        opEvent("done", d.as<JsonVariantConst>(), true);
        finishOp();
        return;
      }
      if (p == WifiCtl::Poll::Failed) {
        failOp(code, message, true);
        return;
      }
      break;
    }
    case OpKind::WifiScan: {
      WifiScan::Status s = wifi_scan.step(out, op.id, &code, &message);
      if (s == WifiScan::Status::Failed) {
        failOp(code, message, true);
        return;
      }
      if (s == WifiScan::Status::Done) {
        JsonDocument d;
        d["count"] = wifi_scan.emitted();
        opEvent("done", d.as<JsonVariantConst>(), true);
        finishOp();
        return;
      }
      break;
    }
    case OpKind::Scan: {
      Scanner::Status s = scanner.step(out, &code, &message);
      if (s == Scanner::Status::Failed) {
        failOp(code, message, true);
        return;
      }
      if (s == Scanner::Status::Done) {
        JsonDocument d;
        d["devices"] = scanner.devices();
        d["completed"] = true;
        scanner.fillStats(d["stats"].to<JsonObject>(), out.highWater());
        opEvent("done", d.as<JsonVariantConst>(), true);
        finishOp();
        return;
      }
      break;
    }
    case OpKind::Ports: {
      PortScan::Status s = port_scan.step(out, &code, &message);
      if (s == PortScan::Status::Failed) {
        failOp(code, message, true);
        return;
      }
      if (s == PortScan::Status::Done) {
        JsonDocument d;
        port_scan.fillDone(d.to<JsonObject>(), out.highWater());
        opEvent("done", d.as<JsonVariantConst>(), true);
        finishOp();
        return;
      }
      break;
    }
    case OpKind::Ping: {
      bool overflow = false;
      Ping::Status s = ping.step(out, &overflow);
      if (overflow) {
        failOp("QUEUE_OVERFLOW", "Outgoing queue is full; ping stopped to avoid losing samples", true);
        return;
      }
      if (s == Ping::Status::Done) {
        const netcore::PingStats& st = ping.stats();
        char buf[3][16];  // живут до сериализации в opEvent
        JsonDocument d;
        d["sent"] = st.sent();
        d["received"] = st.received();
        d["loss_percent"] = st.lossPercent();
        if (st.hasRtt()) {
          // Без ответов RTT-полей нет вовсе (docs/protocol.md §8).
          netcore::formatTenths(st.minTenths(), buf[0], sizeof(buf[0]));
          netcore::formatTenths(st.avgTenths(), buf[1], sizeof(buf[1]));
          netcore::formatTenths(st.maxTenths(), buf[2], sizeof(buf[2]));
          d["rtt_min_ms"] = serialized(buf[0]);
          d["rtt_avg_ms"] = serialized(buf[1]);
          d["rtt_max_ms"] = serialized(buf[2]);
        }
        opEvent("done", d.as<JsonVariantConst>(), true);
        finishOp();
        return;
      }
      break;
    }
  }
}

void heartbeat() {
  if (op.kind == OpKind::None) return;
  uint32_t last = op.last_event_ms;
  // События сканера (progress/device_found) тоже считаются признаком жизни.
  if (int32_t(out.lastPushMs() - last) > 0) last = out.lastPushMs();
  if (millis() - last < cfg::kHeartbeatMs) return;
  JsonDocument d;
  d["state"] = "running";
  opEvent("heartbeat", d.as<JsonVariantConst>(), false);
}

void checkWifiLost() {
  if (!wifi.takeLost()) return;
  out.event("wifi_lost", nullptr, JsonVariantConst(), true);
  if (op.kind == OpKind::Scan || op.kind == OpKind::Ping || op.kind == OpKind::Ports) {
    failOp("WIFI_LOST", "Wi-Fi connection lost during operation", true);
  }
}

}  // namespace

void setup() {
  Serial.setRxBufferSize(cfg::kSerialRxBuffer);
  Serial.begin(cfg::kSerialBaud);
  Serial.setDebugOutput(false);
  wifi.begin();
  // Асинхронное событие о старте: Android по нему понимает, что плата
  // перезагрузилась (например, из-за питания), и повторяет handshake.
  JsonDocument d;
  d["firmware"] = FIRMWARE_VERSION;
  d["reset_reason"] = ESP.getResetReason();
  Serial.write('\n');  // отделяем от загрузочного шума ROM
  out.event("boot", nullptr, d.as<JsonVariantConst>(), true);
}

void loop() {
  readSerial();
  checkWifiLost();
  stepOperation();
  heartbeat();
  out.pump();
}
