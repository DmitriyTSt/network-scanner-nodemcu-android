#include "port_table.h"

#include <string.h>

#ifdef ARDUINO
#include <pgmspace.h>
#else
#define PROGMEM
#define memcpy_P memcpy
#endif

namespace netcore {
namespace {

#define H kProbeHttp
#define T kProbeTls
#define N kProbeNone

// Формат строк разбирает Android-тест (PopularPortsTest): {порт, проба, "сервис"},
// по одной записи на строку, по возрастанию порта.
const PortEntry kPopular[] PROGMEM = {
    {21, N, "ftp"},
    {22, N, "ssh"},
    {23, N, "telnet"},
    {25, N, "smtp"},
    {53, N, "domain"},
    {80, H, "http"},
    {81, H, "http-alt"},
    {88, N, "kerberos"},
    {110, N, "pop3"},
    {111, N, "rpcbind"},
    {135, N, "msrpc"},
    {139, N, "netbios-ssn"},
    {143, N, "imap"},
    {389, N, "ldap"},
    {427, N, "svrloc"},
    {443, T, "https"},
    {445, N, "microsoft-ds"},
    {465, T, "smtps"},
    {515, N, "printer"},
    {548, N, "afp"},
    {554, N, "rtsp"},
    {587, N, "submission"},
    {631, H, "ipp"},
    {636, T, "ldaps"},
    {853, T, "domain-s"},
    {873, N, "rsync"},
    {993, T, "imaps"},
    {995, T, "pop3s"},
    {1080, N, "socks"},
    {1194, N, "openvpn"},
    {1400, H, "sonos"},
    {1433, N, "ms-sql"},
    {1521, N, "oracle"},
    {1723, N, "pptp"},
    {1883, N, "mqtt"},
    {2020, H, "onvif"},
    {2049, N, "nfs"},
    {2375, H, "docker"},
    {2376, T, "docker-tls"},
    {2869, H, "upnp-event"},
    {3000, H, "http-alt"},
    {3128, N, "http-proxy"},
    {3283, N, "apple-ard"},
    {3306, N, "mysql"},
    {3389, N, "rdp"},
    {3689, H, "daap"},
    {4443, T, "https-alt"},
    {5000, H, "http-alt"},
    {5001, T, "https-alt"},
    {5009, N, "airport-admin"},
    {5060, N, "sip"},
    {5222, N, "xmpp"},
    {5357, H, "wsdapi"},
    {5432, N, "postgresql"},
    {5555, N, "adb"},
    {5601, H, "kibana"},
    {5900, N, "vnc"},
    {5901, N, "vnc-1"},
    {5985, H, "winrm"},
    {5986, T, "winrm-tls"},
    {6379, N, "redis"},
    {6443, T, "kubernetes"},
    {6466, N, "androidtv-remote"},
    {6467, N, "androidtv-pair"},
    {6668, N, "tuya"},
    {7000, H, "airplay"},
    {7547, H, "tr-069"},
    {7680, N, "win-delivery"},
    {8000, H, "http-alt"},
    {8001, H, "http-alt"},
    {8002, T, "https-alt"},
    {8008, H, "http-alt"},
    {8009, T, "googlecast"},
    {8060, H, "roku"},
    {8080, H, "http-proxy"},
    {8081, H, "http-alt"},
    {8083, H, "http-alt"},
    {8086, H, "influxdb"},
    {8088, H, "http-alt"},
    {8123, H, "home-assistant"},
    {8200, H, "dlna"},
    {8291, N, "winbox"},
    {8443, T, "https-alt"},
    {8554, N, "rtsp-alt"},
    {8843, T, "https-alt"},
    {8880, H, "http-alt"},
    {8883, T, "mqtts"},
    {8888, H, "http-alt"},
    {9000, H, "http-alt"},
    {9001, H, "http-alt"},
    {9080, H, "http-alt"},
    {9090, H, "http-alt"},
    {9091, H, "transmission"},
    {9100, N, "jetdirect"},
    {9200, H, "elasticsearch"},
    {9443, T, "https-alt"},
    {10000, T, "webmin"},
    {11211, N, "memcached"},
    {27017, N, "mongodb"},
    {32400, H, "plex"},
    {34567, N, "dvr"},
    {37777, N, "dahua"},
    {49152, H, "upnp"},
    {49153, H, "upnp"},
    {62078, N, "iphone-sync"},
};

#undef H
#undef T
#undef N

constexpr uint16_t kPopularCount = uint16_t(sizeof(kPopular) / sizeof(kPopular[0]));

}  // namespace

uint16_t popularPortCount() { return kPopularCount; }

PortEntry popularPortAt(uint16_t i) {
  PortEntry e;
  memcpy_P(&e, &kPopular[i], sizeof(e));
  return e;
}

bool findPort(uint16_t port, PortEntry* out) {
  uint16_t lo = 0, hi = kPopularCount;
  while (lo < hi) {
    uint16_t mid = uint16_t((lo + hi) / 2);
    PortEntry e = popularPortAt(mid);
    if (e.port == port) {
      if (out) *out = e;
      return true;
    }
    if (e.port < port) {
      lo = uint16_t(mid + 1);
    } else {
      hi = mid;
    }
  }
  return false;
}

void PortIter::popular() {
  popular_ = true;
  from_ = 0;
  total_ = kPopularCount;
  issued_ = 0;
}

void PortIter::range(uint16_t from, uint16_t to) {
  popular_ = false;
  from_ = from;
  total_ = to >= from ? uint32_t(to) - from + 1 : 0;
  issued_ = 0;
}

bool PortIter::peek(uint16_t* port) const {
  if (done()) return false;
  *port = popular_ ? popularPortAt(uint16_t(issued_)).port : uint16_t(from_ + issued_);
  return true;
}

void PortIter::advance() {
  if (!done()) issued_++;
}

}  // namespace netcore
