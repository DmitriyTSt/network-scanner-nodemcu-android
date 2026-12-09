**English** · [Русский](README.ru.md)

# NodeMCU Network Scanner

A local network scanner: an Android app and a NodeMCU (ESP8266) board.

In features the project is close to [Fing]: a list of devices on the network, their vendors, network names and open ports. The code is open; no account, cloud or subscription is needed. The client is an Android app. The backend is a [NodeMCU] board ([ESP8266]) plugged into the phone over USB-OTG. The board joins the Wi-Fi network itself and runs the network operations on the local network. The phone drives the board, recognizes devices and keeps the history.

<table>
  <tr>
    <td><img src="docs/screenshots/home.png" width="260" alt="Home: board, Wi-Fi, network history"></td>
    <td><img src="docs/screenshots/network.png" width="260" alt="Devices on the network"></td>
    <td><img src="docs/screenshots/device.png" width="260" alt="Device details"></td>
  </tr>
  <tr>
    <td align="center">Board, Wi-Fi and history</td>
    <td align="center">Devices on the network</td>
    <td align="center">Device details</td>
  </tr>
</table>

<sub>The screenshots show a made-up network in the debug build's demo mode. The type, vendor and name of every device are still computed by the app. The UI is in Russian.</sub>

## Why not just an app

Every Android release takes away more of an app's access to the local network. Without root, a scanner first loses the MAC addresses of other devices, and with them the vendor, recognition and per-device history. Only bare IPs remain.

| Android | What was closed | Why it hurts a scanner |
|---|---|---|
| any, without root | raw sockets (`CAP_NET_RAW`) | the app can't send its own ARP requests, the main way to find hosts |
| 10 (API 29) | [access to `/proc/net`][a10], including `/proc/net/arp` | the app can't read the system ARP table, so no neighbor MACs |
| 11 (targetSdk 30) | [netlink queries about network interfaces][a11] and `getHardwareAddress()`; developers report that `ip neigh` stops working too | the workaround to the same ARP table is gone |
| 17 (targetSdk 37) | [the local network is blocked by default][a17] and needs the `ACCESS_LOCAL_NETWORK` runtime permission | every LAN scanner has to ask the user for permission |

NodeMCU has none of these limits. On the Wi-Fi network it is a full participant with its own lwIP stack: it sends ARP, ICMP, multicast/UDP and TCP by itself. As a result, the app needs no permissions at all, and its manifest doesn't even request `INTERNET`. The phone never touches the network; it only talks to USB.

```text
 Android phone   ── USB-OTG ──  NodeMCU (ESP8266, CH340)  ── Wi-Fi 2.4 GHz ──  local network
 Compose UI, Room,              JSON lines over UART          ARP, ICMP, DNS, mDNS, NetBIOS,
 OUI database, recognition      115200 baud                   SSDP/UPnP, WS-Discovery, TCP
```

## Features

- **Live device list**: a device shows up as soon as the board finds it, and its names arrive right after.
- **Quick scan** of a /24 takes about 5–7 seconds, a **full scan** about 30 seconds. The full scan makes extra passes for sleeping devices and queries every name source.
- **Vendor** comes from a local copy of the IEEE OUI registries (MA-L, MA-M, MA-S).
- **Type and model** come from local rules, with a confidence level and the list of matched evidence shown on the device page.
- **Network history**: a "new" badge, IP changes, an "(r)" mark for randomized MACs and manual merging of records. User-set name, type and note survive new scans.
- **Ping** with RTT and packet loss.
- **TCP ports**: 105 popular ports, a custom range or all of 1–65535. Open ports are probed for HTTP status, `Server`, `<title>`, realm and TLS certificate fields. Tapping a port opens the web UI or a matching app (ssh, smb, rtsp…).
- **Privacy**: Wi-Fi passwords are encrypted with an Android Keystore key, and the board keeps them in RAM only. Scan results never leave the phone.

## How the network is scanned

| Method | What it gives | Mode |
|---|---|---|
| ARP | IP + MAC of every host, even one that ignores ping | quick, full |
| ICMP echo | reachability and RTT | quick, full |
| Reverse DNS (PTR) | hostname from the router, often from DHCP | quick, full |
| mDNS / DNS-SD | `.local` names, services (AirPlay, Cast, IPP…), model from TXT | full |
| NetBIOS (NBSTAT) | Windows/Samba name and workgroup | full |
| SSDP + UPnP XML | `friendlyName`, manufacturer, model, device type | full |
| WS-Discovery | printers, ONVIF cameras, Windows computer name | full |
| TCP connect + probes | open ports, HTTP headers, TLS certificate | on demand from the device page |

Implementation notes:

- **ARP capture.** lwIP on the ESP8266 has an ARP table of only 10 entries. So incoming ARP frames are captured with the linker wrap `-Wl,--wrap=etharp_input` and stored in a ring buffer of their own: results don't depend on the table size.
- **Waking sleepers.** For a full scan the app sends the board the known devices from history. The board sends them unicast ARP; the access point buffers the frame and wakes the sleeping phone.
- **TLS without crypto.** In TLS 1.2 the server certificate travels in the clear. The board only needs to send a ClientHello and parse the DER, with no BearSSL.
- **Limited ESP8266 memory.** Enrichment runs as a cooperative state machine with bounded queues. XML is parsed as a stream and never stored whole. About 22 KB of heap is still free at the end of a full scan.

## Hardware

- A NodeMCU board with an ESP8266 (ESP-12E/ESP-12N) and a CH340 USB-UART chip.
- An OTG adapter for the phone.
- An Android 8.0+ phone with USB host support.

## Quick start

Firmware (needs [PlatformIO](https://platformio.org/)):

```bash
cd nodemcu && pio run -t upload
```

App:

```bash
cd android && ./gradlew assembleDebug
```

Plug the board into the phone through OTG, allow USB access, pick a Wi-Fi network and tap «Сканировать сеть» (Scan network).

### Checking the board from a computer

You can test the firmware without a phone. `tools/nmcu.py` talks to the board over the same protocol:

```bash
python3 -m venv tools/.venv && tools/.venv/bin/pip install -r tools/requirements.txt
```

```bash
tools/.venv/bin/python tools/nmcu.py hello
```

For Wi-Fi there is an interactive `session`: you type the SSID and password in the terminal (the password never reaches the log), then run `scan`, `scan full`, `ports <ip>` and `ping <ip>`. See [docs/development.md](docs/development.md) for details.

## Limitations

- Wi-Fi 2.4 GHz and IPv4 only: that's the ESP8266.
- The board runs one long operation at a time.
- Only the board's own subnet is scanned. With client isolation (AP isolation) the other devices are invisible.
- Scanning all 65,535 ports of a silent host takes hours: that's TCP connect with 4 sockets.
- Recognition uses local rules, not a cloud database, so it can't name the model of every device.

## Documentation

The docs are in Russian.

- [Requirements](docs/requirements.md): what the product does and why.
- [Architecture](docs/architecture.md): components, states, storage.
- [Protocol](docs/protocol.md): commands and events between the phone and the board.
- [Scanning](docs/scanning.md): discovery and recognition algorithms, measurements on a real network.
- [Build and test](docs/development.md).
- [Roadmap](docs/roadmap.md).

---

A hobby project. The code was written with the help of an AI assistant; the task definitions, architecture decisions and testing on real hardware are by the project author.

Only scan networks you are allowed to explore.

Fing is a trademark of its owner. This project is not affiliated with Fing and does not use its code or data. The project uses its own discovery algorithm, described in [docs/scanning.md](docs/scanning.md).

[Fing]: https://www.fing.com/
[NodeMCU]: https://en.wikipedia.org/wiki/NodeMCU
[ESP8266]: https://en.wikipedia.org/wiki/ESP8266
[a10]: https://developer.android.com/about/versions/10/privacy/changes
[a11]: https://developer.android.com/about/versions/11/privacy/mac-address
[a17]: https://developer.android.com/privacy-and-security/local-network-permission
