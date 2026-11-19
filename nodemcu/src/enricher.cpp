#include "enricher.h"

#include <Arduino.h>
#include <new>
#include <string.h>

#include "dns_msg.h"
#include "nbstat.h"
#include "scanner.h"
#include "ssdp.h"
#include "url.h"
#include "xml_extract.h"

using netcore::fnv1a;
using netcore::fnv1aStr;

namespace {

constexpr uint32_t kMdnsGroup = 0xE00000FB;  // 224.0.0.251
constexpr uint32_t kSsdpGroup = 0xEFFFFFFA;  // 239.255.255.250
constexpr uint16_t kMdnsPort = 5353;
constexpr uint16_t kSsdpPort = 1900;
constexpr uint16_t kWsdPort = 3702;
constexpr uint16_t kNbPort = 137;
constexpr uint16_t kDnsPort = 53;
constexpr size_t kMaxInfoJson = 880;  // предел device_info с запасом до буфера Output (1024)
constexpr uint8_t kMaxServicesPerEvent = 6;

const char* const kStageNames[] = {"rdns", "mdns", "netbios", "ssdp", "upnp", "wsd", "wsd", "done"};

// Типы DNS-SD, которые опрашиваются всегда (помимо найденных через _services).
const char* const kMdnsTypes[] = {
    "_services._dns-sd._udp.local", "_device-info._tcp.local", "_workstation._tcp.local",
    "_http._tcp.local",             "_airplay._tcp.local",     "_raop._tcp.local",
    "_companion-link._tcp.local",   "_googlecast._tcp.local",  "_spotify-connect._tcp.local",
    "_ipp._tcp.local",              "_printer._tcp.local",     "_pdl-datastream._tcp.local",
    "_smb._tcp.local",              "_afpovertcp._tcp.local",  "_ssh._tcp.local",
    "_sftp-ssh._tcp.local",         "_hap._tcp.local",         "_androidtvremote2._tcp.local",
    "_yandexio._tcp.local",         "_amzn-wplay._tcp.local",  "_rdlink._tcp.local",
    "_sleep-proxy._udp.local",
};
constexpr uint8_t kMdnsTypeCount = sizeof(kMdnsTypes) / sizeof(kMdnsTypes[0]);

// Ключи TXT, которые передаются в Android (модель/имя устройства), остальное отбрасывается.
const char* const kTxtKeys[] = {"md", "model", "rpMd", "fn", "ty", "manufacturer", "usb_MFG", "usb_MDL", "product"};

const char* const kUpnpTags[] = {"friendlyName", "manufacturer", "modelName", "modelNumber", "modelDescription",
                                 "deviceType"};
const char* const kUpnpKeys[] = {"friendly_name", "manufacturer", "model", "model_number", "model_description",
                                 "device_type"};
const char* const kWsdProbeTags[] = {"Types", "XAddrs", "Address"};
const char* const kWsdGetTags[] = {"FriendlyName", "Manufacturer", "ModelName", "Computer"};
const char* const kWsdGetKeys[] = {"friendly_name", "manufacturer", "model", "computer"};

bool endsWithIgnoreCase(const char* s, const char* suffix) {
  size_t n = strlen(s);
  size_t k = strlen(suffix);
  return n >= k && netcore::equalsIgnoreCase(s + n - k, suffix);
}

// "_airplay._tcp.local" → "_airplay._tcp" (на месте).
void stripLocal(char* s) {
  if (endsWithIgnoreCase(s, ".local")) s[strlen(s) - 6] = 0;
}

// "50.1.168.192.in-addr.arpa" → 192.168.1.50.
bool parseReverse(const char* name, uint32_t* ip) {
  uint32_t parts[4];
  const char* p = name;
  for (int i = 0; i < 4; i++) {
    if (*p < '0' || *p > '9') return false;
    uint32_t v = 0;
    while (*p >= '0' && *p <= '9') v = v * 10 + uint32_t(*p++ - '0');
    if (v > 255 || *p != '.') return false;
    parts[i] = v;
    p++;
  }
  if (!netcore::equalsIgnoreCase(p, "in-addr.arpa")) return false;
  *ip = (parts[3] << 24) | (parts[2] << 16) | (parts[1] << 8) | parts[0];
  return true;
}

void uuid(char* out) {
  uint32_t r[4] = {ESP.random(), ESP.random(), ESP.random(), ESP.random()};
  snprintf(out, 37, "%08x-%04x-4%03x-%04x-%04x%08x", unsigned(r[0]), unsigned(r[1] >> 16), unsigned(r[1] & 0xFFF),
           unsigned((r[2] >> 16 & 0x3FFF) | 0x8000), unsigned(r[2] & 0xFFFF), unsigned(r[3]));
}

uint32_t hashIp(uint32_t ip, const char* kind) { return fnv1aStr(kind, fnv1a(&ip, sizeof(ip))); }

}  // namespace

// ---- рабочая память этапов ---------------------------------------------------------

struct Enricher::MdnsScratch {
  struct Type {
    uint32_t hash;
    bool queried;
    char name[48];
  };
  struct Host {
    uint32_t name_hash;
    uint32_t ip;
    char hostname[cfg::kMaxStringField + 1];
  };
  struct Service {
    uint32_t inst_hash;
    uint32_t target_hash;
    uint16_t port;
    char type[40];
    char name[cfg::kMaxStringField + 1];
  };
  struct Txt {
    uint32_t inst_hash;
    char key[16];
    char value[cfg::kMaxStringField + 1];
  };
  Type types[cfg::kMdnsMaxTypes];
  uint8_t type_count;
  // Разбор одного пакета.
  Host hosts[6];
  uint8_t host_count;
  Service services[12];
  uint8_t service_count;
  Txt txt[6];
  uint8_t txt_count;
  uint8_t query[512];
};

struct Enricher::SsdpScratch {
  struct Entry {
    uint32_t ip;
    bool root;
    char location[96];
  };
  Entry entries[cfg::kSsdpMaxHosts];
  uint8_t count;
  netcore::XmlExtractor xml;
  char msg[160];
};

struct Enricher::WsdScratch {
  struct Entry {
    uint32_t ip;
    char xaddr[96];
    char epr[64];
  };
  Entry entries[cfg::kWsdMaxHosts];
  uint8_t count;
  netcore::XmlExtractor xml;
  char message_id[40];
  char msg[760];
};

// ---- окно запросов -------------------------------------------------------------------

void Enricher::Sweep::reset(uint8_t w, uint32_t t) {
  memset(slots, 0, sizeof(slots));
  window = w > 8 ? 8 : w;
  timeout_ms = t;
  next = 0;
  done = 0;
}

bool Enricher::Sweep::complete(uint16_t host) {
  for (uint8_t i = 0; i < window; i++) {
    if (slots[i].active && slots[i].host == host) {
      slots[i].active = false;
      done++;
      return true;
    }
  }
  return false;
}

bool Enricher::Sweep::finished(uint16_t total) const {
  if (next < total) return false;
  for (uint8_t i = 0; i < window; i++) {
    if (slots[i].active) return false;
  }
  return true;
}

// send(h) → 1: запрос отправлен; 0: нет буферов (повторить позже); -1: узел пропускается.
template <typename F>
void Enricher::pumpSweep(uint32_t now, F send) {
  for (uint8_t i = 0; i < sweep_.window; i++) {
    auto& s = sweep_.slots[i];
    if (s.active && now - s.sent_ms > sweep_.timeout_ms) {
      s.active = false;
      sweep_.done++;
    }
    while (!s.active && sweep_.next < sc_->hostCount()) {
      uint16_t h = sweep_.next;
      int r = send(h);
      if (r < 0) {
        sweep_.next++;
        sweep_.done++;
        continue;
      }
      if (r == 0) return;  // нет буферов — повторим на следующем шаге
      s.active = true;
      s.host = h;
      s.sent_ms = now;
      sweep_.next++;
    }
  }
}

// ---- общий каркас ------------------------------------------------------------------

void Enricher::begin(Scanner* scanner, const char* id, struct netif* nif, uint32_t self_ip, bool full) {
  stop();
  sc_ = scanner;
  nif_ = nif;
  strncpy(id_, id, cfg::kMaxIdLength);
  id_[cfg::kMaxIdLength] = 0;
  self_ip_ = self_ip;
  full_ = full;
  overflow_ = false;
  sent_.clear();
  rdns_names_ = nb_names_ = ssdp_hosts_ = upnp_ok_ = wsd_hosts_ = wsd_ok_ = 0;
  rdns_rx_ = rdns_fail_ = 0;
  rdns_named_ = 0;
  wsd_noaddr_ = 0;
  mdns_rx_ = udp_drops_ = 0;
  skipped_ = 0;
  started_ms_ = millis();
  stage_ = Stage::Rdns;
  stage_started_ms_ = 0;  // этап ещё не запущен
}

void Enricher::stop() {
  endStage();
  stage_ = Stage::Done;
}

void Enricher::endStage() {
  if (udp_.isOpen()) {
    udp_drops_ += udp_.dropped();
    udp_.close();
  }
  http_.stop();
  delete mdns_;
  mdns_ = nullptr;
  delete ssdp_;
  ssdp_ = nullptr;
  delete wsd_;
  wsd_ = nullptr;
}

void Enricher::nextStage(Output& out) {
  (void)out;
  Stage next = full_ ? Stage(uint8_t(stage_) + 1) : Stage::Done;
  // UPnP продолжает этап SSDP, WSD Get — этап WSD: их таблицы переходят дальше,
  // а UDP-сокет уже не нужен.
  if (next == Stage::Upnp || next == Stage::WsdGet) {
    if (udp_.isOpen()) {
      udp_drops_ += udp_.dropped();
      udp_.close();
    }
  } else {
    endStage();
  }
  stage_ = next;
  stage_started_ms_ = 0;
}

void Enricher::progress(Output& out, uint32_t completed, uint32_t total, bool force) {
  uint32_t now = millis();
  if (!force && now - last_progress_ms_ < cfg::kProgressIntervalMs) return;
  JsonDocument d;
  d["stage"] = kStageNames[uint8_t(stage_)];
  if (total > 0) {
    d["completed"] = completed;
    d["total"] = total;
  }
  if (out.event("progress", id_, d.as<JsonVariantConst>(), false)) last_progress_ms_ = now;
}

bool Enricher::canEmit(Output& out) const { return out.freeSpace() >= cfg::kInfoReserve; }

JsonObject Enricher::beginInfo(JsonDocument& d, uint32_t ip, const char* source) {
  char ipbuf[16], macbuf[18];
  snprintf(ipbuf, sizeof(ipbuf), "%u.%u.%u.%u", unsigned(ip >> 24), unsigned((ip >> 16) & 0xFF),
           unsigned((ip >> 8) & 0xFF), unsigned(ip & 0xFF));
  const uint8_t* m = sc_->macFor(ip);
  if (m != nullptr) {
    snprintf(macbuf, sizeof(macbuf), "%02x:%02x:%02x:%02x:%02x:%02x", m[0], m[1], m[2], m[3], m[4], m[5]);
    d["mac"] = macbuf;
  } else {
    sc_->noteUnknown(ip);  // узел ответил, но ARP его ещё не нашёл
  }
  d["ip"] = ipbuf;
  d["source"] = source;
  return d["fields"].to<JsonObject>();
}

bool Enricher::sendInfo(Output& out, JsonDocument& d) {
  if (!out.event("device_info", id_, d.as<JsonVariantConst>(), false)) {
    overflow_ = true;
    return false;
  }
  return true;
}

void Enricher::addField(JsonObject f, const char* key, const char* value) {
  char buf[cfg::kMaxStringField + 1];
  netcore::copyText(buf, sizeof(buf), value, strlen(value));
  netcore::trimSpaces(buf);
  if (buf[0]) f[key] = buf;
}

uint16_t Enricher::hostIndexOf(uint32_t ip) const {
  for (uint16_t i = 0; i < sc_->hostCount(); i++) {
    if (sc_->hostAt(i).ip == ip) return i;
  }
  return 0xFFFF;
}

Enricher::Status Enricher::step(Output& out, const char** code, const char** message) {
  if (stage_ == Stage::Done) return Status::Done;
  uint32_t now = millis();
  if (stage_started_ms_ == 0) {
    if (!startStage(out)) {
      skipped_ |= uint8_t(1u << uint8_t(stage_));
      nextStage(out);
      return stage_ == Stage::Done ? Status::Done : Status::Running;
    }
    stage_started_ms_ = now == 0 ? 1 : now;
    progress(out, 0, 0, true);
  }
  bool finished = stepStage(out, now);
  if (overflow_) {
    *code = "QUEUE_OVERFLOW";
    *message = "Outgoing queue is full; scan stopped to avoid losing observations";
    return Status::Failed;
  }
  if (finished) {
    nextStage(out);
    if (stage_ == Stage::Done) return Status::Done;
  }
  return Status::Running;
}

bool Enricher::startStage(Output& out) {
  (void)out;
  if ((stage_ != Stage::Upnp && stage_ != Stage::WsdGet) && ESP.getFreeHeap() < cfg::kMinHeapForStage) return false;
  id_base_ = uint16_t(ESP.random());
  flag_ = 0;
  mark_ms_ = millis();
  cursor_ = 0;
  switch (stage_) {
    case Stage::Rdns: {
      dns_server_ = __builtin_bswap32(uint32_t(WiFi.dnsIP(0)));
      uint32_t second = __builtin_bswap32(uint32_t(WiFi.dnsIP(1)));
      uint32_t gateway = __builtin_bswap32(uint32_t(WiFi.gatewayIP()));
      if (dns_server_ == 0) dns_server_ = gateway;
      if (dns_server_ == 0) return false;
      dns_fallback_ = (second != 0 && second != dns_server_) ? second : (gateway != dns_server_ ? gateway : 0);
      memset(resolved_, 0, sizeof(resolved_));
      rdns_named_ = 0;
      if (!udp_.open(nif_, 0, 0, 1, 8, 512)) return false;
      sweep_.reset(cfg::kRdnsWindow, cfg::kRdnsTimeoutMs);
      return true;
    }
    case Stage::Mdns: {
      mdns_ = new (std::nothrow) MdnsScratch;
      if (mdns_ == nullptr) return false;
      mdns_->type_count = 0;
      for (uint8_t i = 0; i < kMdnsTypeCount && mdns_->type_count < cfg::kMdnsMaxTypes; i++) {
        auto& t = mdns_->types[mdns_->type_count++];
        strncpy(t.name, kMdnsTypes[i], sizeof(t.name) - 1);
        t.name[sizeof(t.name) - 1] = 0;
        t.hash = fnv1aStr(t.name);
        t.queried = false;
      }
      // Порт 5353 + группа: получаем и unicast-, и multicast-ответы. Если порт
      // занят, работаем «legacy unicast» с эфемерного порта.
      if (!udp_.open(nif_, kMdnsPort, kMdnsGroup, 255, 6) && !udp_.open(nif_, 0, 0, 255, 6)) return false;
      sendMdnsQueries(true);
      sweep_.reset(cfg::kMdnsUnicastWindow, cfg::kMdnsUnicastTimeoutMs);
      return true;
    }
    case Stage::Netbios:
      if (!udp_.open(nif_, 0, 0, 1, 8, 512)) return false;
      sweep_.reset(cfg::kNbWindow, cfg::kNbTimeoutMs);
      return true;
    case Stage::Ssdp: {
      ssdp_ = new (std::nothrow) SsdpScratch;
      if (ssdp_ == nullptr) return false;
      ssdp_->count = 0;
      if (!udp_.open(nif_, 0, 0, 4, 6, 768)) return false;  // ответы SSDP — только заголовки
      size_t n = netcore::ssdp::buildMSearch(ssdp_->msg, sizeof(ssdp_->msg), "ssdp:all", 2);
      udp_.sendTo(kSsdpGroup, kSsdpPort, reinterpret_cast<const uint8_t*>(ssdp_->msg), n);
      return true;
    }
    case Stage::Upnp:
      return ssdp_ != nullptr;  // пустая таблица — этап сразу завершится
    case Stage::Wsd: {
      wsd_ = new (std::nothrow) WsdScratch;
      if (wsd_ == nullptr) return false;
      wsd_->count = 0;
      if (!udp_.open(nif_, 0, 0, 4)) return false;
      uuid(wsd_->message_id);
      int n = snprintf(
          wsd_->msg, sizeof(wsd_->msg),
          "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
          "<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\" "
          "xmlns:wsa=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" "
          "xmlns:wsd=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\">"
          "<soap:Header><wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>"
          "<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</wsa:Action>"
          "<wsa:MessageID>urn:uuid:%s</wsa:MessageID></soap:Header>"
          "<soap:Body><wsd:Probe/></soap:Body></soap:Envelope>",
          wsd_->message_id);
      if (n <= 0 || size_t(n) >= sizeof(wsd_->msg)) return false;
      udp_.sendTo(kSsdpGroup, kWsdPort, reinterpret_cast<const uint8_t*>(wsd_->msg), size_t(n));
      return true;
    }
    case Stage::WsdGet:
      return wsd_ != nullptr;
    case Stage::Done:
      return false;
  }
  return false;
}

bool Enricher::stepStage(Output& out, uint32_t now) {
  switch (stage_) {
    case Stage::Rdns:
      return stepRdns(out, now);
    case Stage::Mdns:
      return stepMdns(out, now);
    case Stage::Netbios:
      return stepNetbios(out, now);
    case Stage::Ssdp:
      return stepSsdp(out, now);
    case Stage::Upnp:
      return stepUpnp(out, now);
    case Stage::Wsd:
      return stepWsd(out, now);
    case Stage::WsdGet:
      return stepWsdGet(out, now);
    case Stage::Done:
      return true;
  }
  return true;
}

// ---- rDNS ----------------------------------------------------------------------------

bool Enricher::stepRdns(Output& out, uint32_t now) {
  while (const UdpProbe::Packet* p = udp_.peek()) {
    if (!canEmit(out)) break;
    netcore::dns::Reader r;
    rdns_rx_++;
    if (p->ip == dns_server_ && p->port == kDnsPort && r.begin(p->data, p->len) && r.response()) {
      uint16_t host = uint16_t(r.id() - id_base_);
      if (r.rcode() != 0) rdns_fail_++;
      if (host < sc_->hostCount() && sweep_.complete(host) && r.rcode() == 0) {
        netcore::dns::Record rec;
        while (r.next(&rec)) {
          if (rec.type != netcore::dns::kTypePtr || rec.target.text[0] == 0) continue;
          uint32_t ip = sc_->hostAt(host).ip;
          resolvedSet(host);
          if (!sent_.insert(fnv1aStr(rec.target.text, hashIp(ip, "dns")))) break;
          JsonDocument d;
          JsonObject f = beginInfo(d, ip, "dns");
          addField(f, "hostname", rec.target.text);
          rdns_names_++;
          if (!sendInfo(out, d)) return true;
          break;
        }
      }
    }
    udp_.pop();
  }
  pumpSweep(now, [&](uint16_t h) {
    uint8_t buf[96];
    char name[32];
    netcore::dns::reverseName(sc_->hostAt(h).ip, name, sizeof(name));
    netcore::dns::QueryBuilder q(buf, sizeof(buf), uint16_t(id_base_ + h), true);
    q.add(name, netcore::dns::kTypePtr, false);
    if (flag_ == 1 && resolvedTest(h)) return -1;  // второй проход — только по неназванным
    return (q.length() > 0 && udp_.sendTo(dns_server_, kDnsPort, buf, q.length())) ? 1 : 0;
  });
  progress(out, sweep_.done, sc_->hostCount(), false);
  if (!sweep_.finished(sc_->hostCount())) return false;
  // Первый DNS-сервер может не знать локальных имён (например, DNS на NAS отвечает
  // NXDOMAIN): неназванные узлы спрашиваем у второго сервера или у шлюза.
  if (flag_ == 0 && dns_fallback_ != 0 && rdns_named_ < sc_->hostCount()) {
    flag_ = 1;
    dns_server_ = dns_fallback_;
    id_base_ = uint16_t(id_base_ + 0x4000);
    sweep_.reset(cfg::kRdnsWindow, cfg::kRdnsTimeoutMs);
    return false;
  }
  return true;
}

// ---- mDNS / DNS-SD ---------------------------------------------------------------------

void Enricher::sendMdnsQueries(bool first) {
  // Вопросы пакуются по несколько в пакет; QU-бит просит ответить unicast.
  uint8_t i = 0;
  while (i < mdns_->type_count) {
    netcore::dns::QueryBuilder q(mdns_->query, sizeof(mdns_->query), 0, false);
    uint8_t added = 0;
    for (; i < mdns_->type_count && added < 10; i++) {
      auto& t = mdns_->types[i];
      if (t.queried) continue;
      if (!q.add(t.name, netcore::dns::kTypePtr, first)) break;
      t.queried = true;
      added++;
    }
    if (added == 0) break;
    if (q.length() > 0) udp_.sendTo(kMdnsGroup, kMdnsPort, mdns_->query, q.length());
  }
}

bool Enricher::handleMdns(Output& out, const UdpProbe::Packet& p) {
  using namespace netcore::dns;
  mdns_rx_++;
  if (p.ip == self_ip_ || !sc_->inSubnet(p.ip)) return true;
  Reader r;
  if (!r.begin(p.data, p.len) || !r.response()) return true;  // чужие запросы не интересны
  MdnsScratch& m = *mdns_;
  m.host_count = m.service_count = m.txt_count = 0;
  auto findService = [&](uint32_t inst_hash) -> MdnsScratch::Service* {
    for (uint8_t i = 0; i < m.service_count; i++) {
      if (m.services[i].inst_hash == inst_hash) return &m.services[i];
    }
    return nullptr;
  };
  auto addService = [&](const Name& inst) -> MdnsScratch::Service* {
    uint32_t h = fnv1aStr(inst.text);
    if (MdnsScratch::Service* s = findService(h)) return s;
    if (m.service_count >= sizeof(m.services) / sizeof(m.services[0])) return nullptr;
    const char* type = inst.text + inst.first_label_len;
    if (*type != '.' || strstr(type, "._sub.") != nullptr) return nullptr;
    MdnsScratch::Service& s = m.services[m.service_count++];
    s.inst_hash = h;
    s.target_hash = 0;
    s.port = 0;
    netcore::copyText(s.type, sizeof(s.type), type + 1, strlen(type + 1));
    stripLocal(s.type);
    netcore::copyText(s.name, sizeof(s.name), inst.text, inst.first_label_len);
    return &s;
  };
  auto addHost = [&](uint32_t name_hash, uint32_t ip, const char* hostname) {
    if (!sc_->inSubnet(ip) || ip == self_ip_) return;
    for (uint8_t i = 0; i < m.host_count; i++) {
      if (m.hosts[i].ip == ip && m.hosts[i].name_hash == name_hash) return;
    }
    if (m.host_count >= sizeof(m.hosts) / sizeof(m.hosts[0])) return;
    MdnsScratch::Host& h = m.hosts[m.host_count++];
    h.name_hash = name_hash;
    h.ip = ip;
    netcore::copyText(h.hostname, sizeof(h.hostname), hostname, strlen(hostname));
  };

  Record rec;
  while (r.next(&rec)) {
    switch (rec.type) {
      case kTypeA:
        addHost(fnv1aStr(rec.name.text), rec.a, rec.name.text);
        break;
      case kTypePtr: {
        if (rec.target.text[0] == 0) break;
        if (netcore::equalsIgnoreCase(rec.name.text, "_services._dns-sd._udp.local")) {
          uint32_t h = fnv1aStr(rec.target.text);
          bool known = false;
          for (uint8_t i = 0; i < m.type_count; i++) known = known || m.types[i].hash == h;
          if (!known && m.type_count < cfg::kMdnsMaxTypes && strlen(rec.target.text) < sizeof(m.types[0].name)) {
            auto& t = m.types[m.type_count++];
            strcpy(t.name, rec.target.text);
            t.hash = h;
            t.queried = false;
          }
          break;
        }
        uint32_t rip;
        if (parseReverse(rec.name.text, &rip)) {
          addHost(fnv1aStr(rec.target.text), rip, rec.target.text);
          break;
        }
        addService(rec.target);
        break;
      }
      case kTypeSrv:
        if (MdnsScratch::Service* s = addService(rec.name)) {
          s->port = rec.port;
          s->target_hash = fnv1aStr(rec.target.text);
        }
        break;
      case kTypeTxt: {
        uint32_t h = fnv1aStr(rec.name.text);
        uint16_t pos = 0;
        const char* kv;
        uint8_t n;
        while (txtNext(rec.rdata, rec.rdlen, &pos, &kv, &n) && m.txt_count < sizeof(m.txt) / sizeof(m.txt[0])) {
          const char* eq = static_cast<const char*>(memchr(kv, '=', n));
          if (eq == nullptr) continue;
          char key[16];
          size_t klen = size_t(eq - kv);
          if (klen == 0 || klen >= sizeof(key)) continue;
          memcpy(key, kv, klen);
          key[klen] = 0;
          bool wanted = false;
          for (const char* k : kTxtKeys) wanted = wanted || netcore::equalsIgnoreCase(key, k);
          if (!wanted) continue;
          MdnsScratch::Txt& t = m.txt[m.txt_count];
          size_t vlen = n - klen - 1;
          netcore::copyText(t.value, sizeof(t.value), eq + 1, vlen);
          netcore::trimSpaces(t.value);
          if (t.value[0] == 0) continue;
          strcpy(t.key, key);
          t.inst_hash = h;
          m.txt_count++;
        }
        break;
      }
      default:
        break;
    }
  }
  return emitMdns(out, p.ip);
}

bool Enricher::emitMdns(Output& out, uint32_t src) {
  MdnsScratch& m = *mdns_;
  // IP сервиса: A-запись его SRV-цели в этом же пакете (Bonjour Sleep Proxy
  // отвечает за спящие узлы), иначе — источник пакета.
  auto serviceIp = [&](const MdnsScratch::Service& s) -> uint32_t {
    for (uint8_t i = 0; i < m.host_count; i++) {
      if (s.target_hash != 0 && m.hosts[i].name_hash == s.target_hash) return m.hosts[i].ip;
    }
    return src;
  };
  auto txtIp = [&](uint32_t inst_hash) -> uint32_t {
    for (uint8_t i = 0; i < m.service_count; i++) {
      if (m.services[i].inst_hash == inst_hash) return serviceIp(m.services[i]);
    }
    return src;
  };
  uint32_t ips[4];
  uint8_t ip_count = 0;
  auto addIp = [&](uint32_t ip) {
    for (uint8_t i = 0; i < ip_count; i++) {
      if (ips[i] == ip) return;
    }
    if (ip_count < 4) ips[ip_count++] = ip;
  };
  addIp(src);
  for (uint8_t i = 0; i < m.host_count; i++) addIp(m.hosts[i].ip);
  for (uint8_t i = 0; i < m.service_count; i++) addIp(serviceIp(m.services[i]));

  for (uint8_t k = 0; k < ip_count; k++) {
    uint32_t ip = ips[k];
    uint8_t svc = 0;
    bool first_event = true;
    while (true) {
      JsonDocument d;
      JsonObject f = beginInfo(d, ip, "mdns");
      bool any = false;
      if (first_event) {
        for (uint8_t i = 0; i < m.host_count; i++) {
          if (m.hosts[i].ip != ip) continue;
          if (sent_.insert(fnv1aStr(m.hosts[i].hostname, hashIp(ip, "mh")))) {
            addField(f, "hostname", m.hosts[i].hostname);
            any = true;
          }
          break;
        }
        JsonObject txt;
        for (uint8_t i = 0; i < m.txt_count; i++) {
          if (txtIp(m.txt[i].inst_hash) != ip) continue;
          uint32_t h = fnv1aStr(m.txt[i].value, fnv1aStr(m.txt[i].key, hashIp(ip, "mt")));
          if (!sent_.insert(h)) continue;
          if (txt.isNull()) txt = f["txt"].to<JsonObject>();
          txt[m.txt[i].key] = m.txt[i].value;
          any = true;
        }
      }
      JsonArray arr;
      uint8_t added = 0;
      bool more = false;  // остались сервисы, не поместившиеся в это событие
      for (; svc < m.service_count; svc++) {
        const MdnsScratch::Service& s = m.services[svc];
        if (serviceIp(s) != ip) continue;
        // Порт уточняет SRV: экземпляр без порта и с портом считаются разными наблюдениями.
        uint32_t h = fnv1a(&s.port, sizeof(s.port), fnv1aStr(s.type, fnv1aStr(s.name, hashIp(ip, "ms"))));
        if (sent_.contains(h)) continue;
        if (added >= kMaxServicesPerEvent) {
          more = true;
          break;
        }
        if (arr.isNull()) arr = f["services"].to<JsonArray>();
        JsonObject o = arr.add<JsonObject>();
        o["type"] = s.type;
        o["name"] = s.name;
        if (s.port) o["port"] = s.port;
        if (measureJson(d) > kMaxInfoJson) {
          arr.remove(arr.size() - 1);
          more = true;
          if (!any) {
            sent_.insert(h);  // не помещается даже один — пропускаем, чтобы не зациклиться
            svc++;
          }
          break;
        }
        sent_.insert(h);
        added++;
        any = true;
      }
      first_event = false;
      if (any && !sendInfo(out, d)) return false;
      if (!more) break;
    }
  }
  return true;
}

bool Enricher::stepMdns(Output& out, uint32_t now) {
  while (const UdpProbe::Packet* p = udp_.peek()) {
    if (!canEmit(out)) break;
    uint32_t src = p->ip;
    bool ok = handleMdns(out, *p);
    udp_.pop();
    if (!ok) return true;
    uint16_t host = hostIndexOf(src);
    if (host != 0xFFFF) sweep_.complete(host);
  }
  uint32_t elapsed = now - stage_started_ms_;
  if (flag_ == 0 && elapsed >= cfg::kMdnsSecondQueryMs) {
    flag_ = 1;
    sendMdnsQueries(false);  // типы, найденные через _services, и повтор без QU
  }
  // Обратный запрос PTR каждому узлу на его порт 5353: Apple, Avahi и Windows
  // называют свой .local-хост.
  pumpSweep(now, [&](uint16_t h) {
    char name[32];
    netcore::dns::reverseName(sc_->hostAt(h).ip, name, sizeof(name));
    netcore::dns::QueryBuilder q(mdns_->query, sizeof(mdns_->query), 0, false);
    q.add(name, netcore::dns::kTypePtr, true);
    return (q.length() > 0 && udp_.sendTo(sc_->hostAt(h).ip, kMdnsPort, mdns_->query, q.length())) ? 1 : 0;
  });
  progress(out, 0, 0, false);
  bool window_over = elapsed >= cfg::kMdnsCollectMs;
  return (window_over && sweep_.finished(sc_->hostCount())) || elapsed >= cfg::kMdnsCollectMs + 4000;
}

// ---- NetBIOS -------------------------------------------------------------------------

bool Enricher::stepNetbios(Output& out, uint32_t now) {
  while (const UdpProbe::Packet* p = udp_.peek()) {
    if (!canEmit(out)) break;
    netcore::nbstat::Result res;
    uint16_t host = p->len >= 2 ? uint16_t(((uint16_t(p->data[0]) << 8) | p->data[1]) - id_base_) : 0xFFFF;
    if (p->port == kNbPort && host < sc_->hostCount() && sc_->hostAt(host).ip == p->ip && sweep_.complete(host) &&
        netcore::nbstat::parse(p->data, p->len, &res)) {
      uint32_t h = fnv1aStr(res.workgroup, fnv1aStr(res.name, hashIp(p->ip, "nb")));
      if (sent_.insert(h)) {
        JsonDocument d;
        JsonObject f = beginInfo(d, p->ip, "netbios");
        if (res.name[0]) addField(f, "netbios_name", res.name);
        if (res.workgroup[0]) addField(f, "workgroup", res.workgroup);
        nb_names_++;
        if (!sendInfo(out, d)) return true;
      }
    }
    udp_.pop();
  }
  pumpSweep(now, [&](uint16_t h) {
    uint8_t q[netcore::nbstat::kQueryLen];
    netcore::nbstat::buildQuery(q, sizeof(q), uint16_t(id_base_ + h));
    return udp_.sendTo(sc_->hostAt(h).ip, kNbPort, q, sizeof(q)) ? 1 : 0;
  });
  progress(out, sweep_.done, sc_->hostCount(), false);
  return sweep_.finished(sc_->hostCount());
}

// ---- SSDP / UPnP ---------------------------------------------------------------------

bool Enricher::handleSsdp(Output& out, const UdpProbe::Packet& p) {
  if (p.ip == self_ip_ || !sc_->inSubnet(p.ip)) return true;
  netcore::ssdp::Response r;
  if (!netcore::ssdp::parse(reinterpret_cast<const char*>(p.data), p.len, &r)) return true;
  uint32_t loc_ip;
  uint16_t port;
  const char* path;
  // Описание берём только с того же узла, что ответил: чужие адреса не запрашиваем.
  bool url_ok = netcore::parseHttpUrl(r.location, &loc_ip, &port, &path) && loc_ip == p.ip &&
                strlen(r.location) < sizeof(ssdp_->entries[0].location);
  if (url_ok) {
    bool root = netcore::equalsIgnoreCase(r.st, "upnp:rootdevice");
    SsdpScratch::Entry* e = nullptr;
    for (uint8_t i = 0; i < ssdp_->count; i++) {
      if (ssdp_->entries[i].ip == p.ip) e = &ssdp_->entries[i];
    }
    if (e == nullptr && ssdp_->count < cfg::kSsdpMaxHosts) {
      e = &ssdp_->entries[ssdp_->count++];
      e->ip = p.ip;
      e->root = root;
      strcpy(e->location, r.location);
      ssdp_hosts_++;
    } else if (e != nullptr && root && !e->root) {
      e->root = true;
      strcpy(e->location, r.location);
    }
  }
  if (r.server[0] && sent_.insert(fnv1aStr(r.server, hashIp(p.ip, "ss")))) {
    JsonDocument d;
    JsonObject f = beginInfo(d, p.ip, "ssdp");
    addField(f, "server", r.server);
    return sendInfo(out, d);
  }
  return true;
}

bool Enricher::stepSsdp(Output& out, uint32_t now) {
  while (const UdpProbe::Packet* p = udp_.peek()) {
    if (!canEmit(out)) break;
    bool ok = handleSsdp(out, *p);
    udp_.pop();
    if (!ok) return true;
  }
  uint32_t elapsed = now - stage_started_ms_;
  if (flag_ == 0 && elapsed >= 500) {
    flag_ = 1;  // UDP теряется: M-SEARCH повторяется
    size_t n = netcore::ssdp::buildMSearch(ssdp_->msg, sizeof(ssdp_->msg), "ssdp:all", 2);
    udp_.sendTo(kSsdpGroup, kSsdpPort, reinterpret_cast<const uint8_t*>(ssdp_->msg), n);
  }
  progress(out, 0, 0, false);
  return elapsed >= cfg::kSsdpCollectMs;
}

bool Enricher::stepUpnp(Output& out, uint32_t now) {
  (void)now;
  if (!http_.active()) {
    if (cursor_ >= ssdp_->count) return true;
    if (!canEmit(out)) return false;
    const SsdpScratch::Entry& e = ssdp_->entries[cursor_];
    uint32_t ip;
    uint16_t port;
    const char* path;
    ssdp_->xml.reset(kUpnpTags, sizeof(kUpnpTags) / sizeof(kUpnpTags[0]));
    if (!netcore::parseHttpUrl(e.location, &ip, &port, &path) ||
        !http_.start(ip, port, path, nullptr, nullptr, nullptr, &ssdp_->xml)) {
      cursor_++;
    }
    progress(out, cursor_, ssdp_->count, false);
    return false;
  }
  HttpFetch::Status s = http_.step();
  if (s == HttpFetch::Status::Running) return false;
  const SsdpScratch::Entry& e = ssdp_->entries[cursor_++];
  bool any = false;
  for (uint8_t i = 0; i < sizeof(kUpnpTags) / sizeof(kUpnpTags[0]); i++) any = any || ssdp_->xml.has(i);
  if (any) {
    uint32_t h = hashIp(e.ip, "up");
    for (uint8_t i = 0; i < sizeof(kUpnpTags) / sizeof(kUpnpTags[0]); i++) h = fnv1aStr(ssdp_->xml.value(i), h);
    if (sent_.insert(h)) {
      JsonDocument d;
      JsonObject f = beginInfo(d, e.ip, "upnp");
      for (uint8_t i = 0; i < sizeof(kUpnpTags) / sizeof(kUpnpTags[0]); i++) {
        if (ssdp_->xml.has(i)) addField(f, kUpnpKeys[i], ssdp_->xml.value(i));
      }
      upnp_ok_++;
      if (!sendInfo(out, d)) return true;
    }
  }
  progress(out, cursor_, ssdp_->count, cursor_ >= ssdp_->count);
  return cursor_ >= ssdp_->count;
}

// ---- WS-Discovery ----------------------------------------------------------------------

bool Enricher::handleWsd(Output& out, const UdpProbe::Packet& p) {
  if (p.ip == self_ip_ || !sc_->inSubnet(p.ip)) return true;
  netcore::XmlExtractor& x = wsd_->xml;
  x.reset(kWsdProbeTags, 3);
  x.feed(reinterpret_cast<const char*>(p.data), p.len);
  if (!x.has(0) && !x.has(1)) return true;  // не ProbeMatch
  WsdScratch::Entry* e = nullptr;
  for (uint8_t i = 0; i < wsd_->count; i++) {
    if (wsd_->entries[i].ip == p.ip) e = &wsd_->entries[i];
  }
  if (e == nullptr && wsd_->count < cfg::kWsdMaxHosts) {
    e = &wsd_->entries[wsd_->count++];
    e->ip = p.ip;
    e->xaddr[0] = 0;
    e->epr[0] = 0;
    wsd_hosts_++;
  }
  if (e != nullptr) {
    // XAddrs — список через пробел: берём первый адрес на том же узле.
    if (e->xaddr[0] == 0 && x.has(1)) {
      char list[netcore::XmlExtractor::kMaxValue + 1];
      strcpy(list, x.value(1));
      for (char* tok = strtok(list, " "); tok != nullptr; tok = strtok(nullptr, " ")) {
        uint32_t ip;
        uint16_t port;
        const char* path;
        if (netcore::parseHttpUrl(tok, &ip, &port, &path) && ip == p.ip && strlen(tok) < sizeof(e->xaddr)) {
          strcpy(e->xaddr, tok);
          break;
        }
      }
    }
    if (e->epr[0] == 0 && x.has(2) && strlen(x.value(2)) < sizeof(e->epr)) strcpy(e->epr, x.value(2));
    // XAddrs в ProbeMatch необязателен (или указывает имя/IPv6): Windows и wsdd публикуют
    // метаданные по http://<ip>:5357/<uuid> — используем этот адрес.
    if (e->xaddr[0] == 0 && netcore::startsWithIgnoreCase(e->epr, "urn:uuid:")) {
      snprintf(e->xaddr, sizeof(e->xaddr), "http://%u.%u.%u.%u:5357/%s", unsigned(p.ip >> 24),
               unsigned((p.ip >> 16) & 0xFF), unsigned((p.ip >> 8) & 0xFF), unsigned(p.ip & 0xFF), e->epr + 9);
      wsd_noaddr_++;
    }
  }
  if (x.has(0) && sent_.insert(fnv1aStr(x.value(0), hashIp(p.ip, "wt")))) {
    JsonDocument d;
    JsonObject f = beginInfo(d, p.ip, "wsd");
    JsonArray types = f["types"].to<JsonArray>();
    char list[netcore::XmlExtractor::kMaxValue + 1];
    strcpy(list, x.value(0));
    uint8_t n = 0;
    for (char* tok = strtok(list, " "); tok != nullptr && n < 6; tok = strtok(nullptr, " "), n++) types.add(tok);
    return sendInfo(out, d);
  }
  return true;
}

bool Enricher::stepWsd(Output& out, uint32_t now) {
  while (const UdpProbe::Packet* p = udp_.peek()) {
    if (!canEmit(out)) break;
    bool ok = handleWsd(out, *p);
    udp_.pop();
    if (!ok) return true;
  }
  uint32_t elapsed = now - stage_started_ms_;
  if (flag_ == 0 && elapsed >= 300) {
    flag_ = 1;  // повтор Probe с тем же MessageID (WS-Discovery, повтор UDP)
    udp_.sendTo(kSsdpGroup, kWsdPort, reinterpret_cast<const uint8_t*>(wsd_->msg), strlen(wsd_->msg));
  }
  progress(out, 0, 0, false);
  return elapsed >= cfg::kWsdCollectMs;
}

bool Enricher::stepWsdGet(Output& out, uint32_t now) {
  (void)now;
  if (!http_.active()) {
    while (cursor_ < wsd_->count && wsd_->entries[cursor_].xaddr[0] == 0) cursor_++;
    if (cursor_ >= wsd_->count) return true;
    if (!canEmit(out)) return false;
    const WsdScratch::Entry& e = wsd_->entries[cursor_];
    char id[40];
    uuid(id);
    // WS-Transfer Get: метаданные устройства (имя компьютера у Windows — pub:Computer).
    int n = snprintf(wsd_->msg, sizeof(wsd_->msg),
                     "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                     "<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\" "
                     "xmlns:wsa=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\">"
                     "<soap:Header><wsa:To>%s</wsa:To>"
                     "<wsa:Action>http://schemas.xmlsoap.org/ws/2004/09/transfer/Get</wsa:Action>"
                     "<wsa:MessageID>urn:uuid:%s</wsa:MessageID>"
                     "<wsa:ReplyTo><wsa:Address>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous"
                     "</wsa:Address></wsa:ReplyTo></soap:Header><soap:Body/></soap:Envelope>",
                     e.epr[0] ? e.epr : e.xaddr, id);
    uint32_t ip;
    uint16_t port;
    const char* path;
    wsd_->xml.reset(kWsdGetTags, 4);
    if (n <= 0 || size_t(n) >= sizeof(wsd_->msg) || !netcore::parseHttpUrl(e.xaddr, &ip, &port, &path) ||
        !http_.start(ip, port, path, wsd_->msg, "application/soap+xml", nullptr, &wsd_->xml)) {
      cursor_++;
    }
    progress(out, cursor_, wsd_->count, false);
    return false;
  }
  HttpFetch::Status s = http_.step();
  if (s == HttpFetch::Status::Running) return false;
  const WsdScratch::Entry& e = wsd_->entries[cursor_++];
  bool any = false;
  for (uint8_t i = 0; i < 4; i++) any = any || wsd_->xml.has(i);
  if (any) {
    uint32_t h = hashIp(e.ip, "wg");
    for (uint8_t i = 0; i < 4; i++) h = fnv1aStr(wsd_->xml.value(i), h);
    if (sent_.insert(h)) {
      JsonDocument d;
      JsonObject f = beginInfo(d, e.ip, "wsd");
      for (uint8_t i = 0; i < 4; i++) {
        if (wsd_->xml.has(i)) addField(f, kWsdGetKeys[i], wsd_->xml.value(i));
      }
      wsd_ok_++;
      if (!sendInfo(out, d)) return true;
    }
  }
  return cursor_ >= wsd_->count;
}

void Enricher::fillStats(JsonObject o) const {
  o["enrich_ms"] = millis() - started_ms_;
  o["rdns_names"] = rdns_names_;
  o["rdns_rx"] = rdns_rx_;
  o["rdns_err"] = rdns_fail_;
  if (full_) {
    o["mdns_rx"] = mdns_rx_;
    o["nb_names"] = nb_names_;
    o["ssdp_hosts"] = ssdp_hosts_;
    o["upnp_ok"] = upnp_ok_;
    o["wsd_hosts"] = wsd_hosts_;
    o["wsd_ok"] = wsd_ok_;
  }
  if (full_) o["wsd_guess_addr"] = wsd_noaddr_;
  o["udp_drops"] = udp_drops_ + udp_.dropped();
  if (skipped_) {
    JsonArray a = o["skipped"].to<JsonArray>();
    for (uint8_t i = 0; i < uint8_t(Stage::Done); i++) {
      if (skipped_ & (1u << i)) a.add(kStageNames[i]);
    }
  }
}
