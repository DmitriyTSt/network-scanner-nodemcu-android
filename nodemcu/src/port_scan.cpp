#include "port_scan.h"

#include <Arduino.h>
#include <new>
#include <string.h>

extern "C" {
#include <lwip/ip_addr.h>
#include <lwip/tcp.h>
}

#include "arp_probe.h"

namespace {

using Slot = PortScan::Slot;
using SlotState = PortScan::SlotState;

// Колбэки lwIP выполняются в том же кооперативном контексте, что и loop():
// блокировок не нужно. После ошибки pcb уже освобождён lwIP.
void onError(void* arg, err_t err) {
  Slot* s = static_cast<Slot*>(arg);
  if (!s || s->state != SlotState::Connecting) return;
  s->pcb = nullptr;
  s->state = (err == ERR_RST) ? SlotState::Closed : SlotState::Error;
}

err_t onConnected(void* arg, struct tcp_pcb* pcb, err_t err) {
  Slot* s = static_cast<Slot*>(arg);
  tcp_arg(pcb, nullptr);
  tcp_err(pcb, nullptr);
  if (s && s->state == SlotState::Connecting) {
    s->pcb = nullptr;
    s->state = err == ERR_OK ? SlotState::Open : SlotState::Error;
  }
  // Сразу RST: соединение не используется, TIME_WAIT не остаётся.
  tcp_abort(pcb);
  return ERR_ABRT;
}

void abortSlot(Slot& s) {
  if (s.pcb) {
    tcp_arg(s.pcb, nullptr);
    tcp_err(s.pcb, nullptr);
    tcp_abort(s.pcb);
    s.pcb = nullptr;
  }
}

const char* profileName(PortScan::Profile p) {
  switch (p) {
    case PortScan::Profile::Popular:
      return "popular";
    case PortScan::Profile::Range:
      return "range";
    case PortScan::Profile::All:
      return "all";
  }
  return "range";
}

}  // namespace

void PortScan::start(const char* id, struct netif* nif, uint32_t ip, const uint8_t* mac, Profile profile,
                     uint16_t from, uint16_t to) {
  stop();
  strncpy(id_, id, cfg::kMaxIdLength);
  id_[cfg::kMaxIdLength] = 0;
  nif_ = nif;
  ip_ = ip;
  has_mac_ = mac != nullptr;
  if (mac) memcpy(mac_, mac, 6);
  profile_ = profile;
  if (profile == Profile::Popular) {
    iter_.popular();
  } else {
    iter_.range(from, to);
  }
  memset(slots_, 0, sizeof(slots_));
  open_ = closed_ = timeouts_ = errors_ = 0;
  retry_count_ = retry_index_ = retry_recovered_ = 0;
  retry_overflow_ = retrying_ = false;
  pcb_wait_since_ = queue_wait_since_ = 0;
  cand_count_ = probe_index_ = probes_ok_ = probes_skipped_ = 0;
  probe_running_ = probe_pending_ = false;
  arp_attempts_ = 0;
  arp_sent_ms_ = 0;
  started_ms_ = millis();
  last_progress_ms_ = 0;
  last_stage_ = nullptr;
  arp::setCapture(true);
  state_ = State::Arp;
}

void PortScan::stop() {
  for (Slot& s : slots_) {
    abortSlot(s);
    s.state = SlotState::Free;
  }
  fetch_.stop();
  endProbe();
  if (state_ == State::Arp) arp::setCapture(false);
  state_ = State::Idle;
}

PortScan::Status PortScan::step(Output& out, const char** code, const char** message) {
  switch (state_) {
    case State::Idle:
      return Status::Done;
    case State::Arp:
      return stepArp(code, message);
    case State::Scan:
      return stepScan(out, code, message);
    case State::Probe:
      return stepProbe(out, code, message);
  }
  return Status::Running;
}

PortScan::Status PortScan::stepArp(const char** code, const char** message) {
  arp::Observation o;
  while (arp::pop(&o)) {
    if (o.ip != ip_) continue;
    arp::setCapture(false);
    state_ = State::Scan;
    return Status::Running;
  }
  uint32_t now = millis();
  if (arp_attempts_ > 0 && now - arp_sent_ms_ < cfg::kPortArpWaitMs) return Status::Running;
  if (arp_attempts_ >= cfg::kPortArpAttempts) {
    arp::setCapture(false);
    *code = "HOST_UNREACHABLE";
    *message = "Device did not answer ARP; it may be offline or asleep";
    return Status::Failed;
  }
  // Спящий клиент лучше просыпается от адресного кадра (см. scanning.md §4.3).
  if (has_mac_) arp::sendUnicastRequest(nif_, ip_, mac_);
  arp::sendRequest(nif_, ip_);
  arp_attempts_++;
  arp_sent_ms_ = now;
  return Status::Running;
}

bool PortScan::stalled(uint32_t now) {
  if (queue_wait_since_ == 0) queue_wait_since_ = now ? now : 1;
  return now - queue_wait_since_ >= cfg::kQueueStallMs;
}

bool PortScan::peekPort(uint16_t* port) const {
  if (!retrying_) return iter_.peek(port);
  if (retry_index_ >= retry_count_) return false;
  *port = retry_[retry_index_];
  return true;
}

void PortScan::advancePort() {
  if (retrying_) {
    if (retry_index_ < retry_count_) retry_index_++;
  } else {
    iter_.advance();
  }
}

bool PortScan::portsDone() const { return retrying_ ? retry_index_ >= retry_count_ : iter_.done(); }

bool PortScan::finishSlot(Output& out, Slot& s) {
  // Повтор: таймаут уже посчитан; ответ переводит порт из timeouts в свой счётчик.
  if (retrying_ && s.state == SlotState::Timeout) {
    s.state = SlotState::Free;
    return true;
  }
  if (s.state == SlotState::Open || s.state == SlotState::Error) {
    JsonDocument d;
    d["port"] = s.port;
    d["state"] = s.state == SlotState::Open ? "open" : "error";
    netcore::PortEntry e;
    bool known = netcore::findPort(s.port, &e);
    if (known) d["service_guess"] = e.guess;
    if (!out.event("port_result", id_, d.as<JsonVariantConst>(), false)) return false;
    if (retrying_) {
      timeouts_--;
      retry_recovered_++;
    }
    if (s.state == SlotState::Open) {
      open_++;
      if (known && e.probe != netcore::kProbeNone && cand_count_ < cfg::kMaxServiceProbes) {
        candidates_[cand_count_++] = {s.port, e.probe};
      }
    } else {
      errors_++;
    }
  } else if (s.state == SlotState::Closed) {
    if (retrying_) {
      timeouts_--;
      retry_recovered_++;
    }
    closed_++;
  } else if (s.state == SlotState::Timeout) {
    timeouts_++;
    if (retry_count_ < cfg::kPortRetryMax) {
      retry_[retry_count_++] = s.port;
    } else {
      retry_overflow_ = true;
    }
  }
  s.state = SlotState::Free;
  return true;
}

void PortScan::launch(Output& out, uint32_t now, const char** code, const char** message, bool* failed) {
  for (Slot& s : slots_) {
    if (s.state != SlotState::Free) continue;
    uint16_t port;
    if (!peekPort(&port)) return;
    if (out.freeSpace() < cfg::kPortEventReserve) return;  // сначала пусть UART разгрузит очередь
    struct tcp_pcb* pcb = tcp_new();
    if (!pcb) {
      if (pcb_wait_since_ == 0) pcb_wait_since_ = now ? now : 1;
      if (now - pcb_wait_since_ >= cfg::kPortPcbStallMs) {
        *code = "OUT_OF_MEMORY";
        *message = "No free TCP control blocks";
        *failed = true;
      }
      return;
    }
    pcb_wait_since_ = 0;
    s.pcb = pcb;
    s.port = port;
    s.started_ms = now;
    s.state = SlotState::Connecting;
    tcp_arg(pcb, &s);
    tcp_err(pcb, onError);
    ip_addr_t addr;
    IP_ADDR4(&addr, uint8_t(ip_ >> 24), uint8_t(ip_ >> 16), uint8_t(ip_ >> 8), uint8_t(ip_));
    err_t e = tcp_connect(pcb, &addr, port, onConnected);
    if (e == ERR_OK) {
      advancePort();
      continue;
    }
    if (s.state == SlotState::Connecting) abortSlot(s);
    s.pcb = nullptr;
    if (e == ERR_MEM || e == ERR_BUF) {
      // Нет буферов lwIP: тот же порт на следующем шаге.
      s.state = SlotState::Free;
      if (pcb_wait_since_ == 0) pcb_wait_since_ = now ? now : 1;
      return;
    }
    s.state = SlotState::Error;
    advancePort();
  }
}

PortScan::Status PortScan::stepScan(Output& out, const char** code, const char** message) {
  uint32_t now = millis();
  bool blocked = false;
  for (Slot& s : slots_) {
    if (s.state == SlotState::Connecting && now - s.started_ms >= cfg::kPortTimeoutMs) {
      abortSlot(s);
      s.state = SlotState::Timeout;
    }
    if (s.state != SlotState::Free && s.state != SlotState::Connecting && !finishSlot(out, s)) blocked = true;
  }
  if (blocked) {
    if (stalled(now)) {
      *code = "QUEUE_OVERFLOW";
      *message = "Outgoing queue is full; port scan stopped to avoid losing results";
      return Status::Failed;
    }
    return Status::Running;
  }
  queue_wait_since_ = 0;

  bool failed = false;
  launch(out, now, code, message, &failed);
  if (failed) return Status::Failed;

  progress(out, "ports", checked(), iter_.total(), false);
  if (!portsDone()) return Status::Running;
  for (const Slot& s : slots_) {
    if (s.state != SlotState::Free) return Status::Running;
  }
  if (!retrying_ && retry_count_ > 0 && !retry_overflow_) {
    retrying_ = true;
    retry_index_ = 0;
    return Status::Running;
  }
  progress(out, "ports", checked(), iter_.total(), true);
  if (cand_count_ == 0) return Status::Done;
  state_ = State::Probe;
  return Status::Running;
}

void PortScan::endProbe() {
  delete[] cert_buf_;
  cert_buf_ = nullptr;
  probe_running_ = false;
  probe_pending_ = false;
}

PortScan::Status PortScan::stepProbe(Output& out, const char** code, const char** message) {
  uint32_t now = millis();
  if (probe_pending_) {
    if (!emitProbe(out)) {
      if (stalled(now)) {
        *code = "QUEUE_OVERFLOW";
        *message = "Outgoing queue is full; service probe stopped";
        return Status::Failed;
      }
      return Status::Running;
    }
    queue_wait_since_ = 0;
    endProbe();
    probe_index_++;
  }

  if (!probe_running_) {
    if (probe_index_ >= cand_count_) {
      progress(out, "service_probe", probe_index_, cand_count_, true);
      return Status::Done;
    }
    progress(out, "service_probe", probe_index_, cand_count_, probe_index_ == 0);
    const Candidate& c = candidates_[probe_index_];
    bool attempted = false;
    bool started = false;
    if (ESP.getFreeHeap() >= cfg::kMinHeapForProbe) {
      if (c.probe == netcore::kProbeHttp) {
        attempted = true;
        head_.reset();
        started = fetch_.start(ip_, c.port, "/", nullptr, nullptr, nullptr, &head_);
      } else {
        cert_buf_ = new (std::nothrow) uint8_t[cfg::kTlsCertBuffer];
        if (cert_buf_) {
          attempted = true;
          uint8_t random[32];
          uint8_t hello[netcore::kClientHelloMax];
          ESP.random(random, sizeof(random));
          size_t n = netcore::buildClientHello(hello, sizeof(hello), random);
          tls_.reset(cert_buf_, cfg::kTlsCertBuffer);
          started = n > 0 && fetch_.startRaw(ip_, c.port, hello, n, &tls_);
        }
      }
    }
    if (!started) {
      // Мало памяти — проба пропущена (stats.probes_skipped); порт перестал
      // отвечать между сканом и пробой — просто нет наблюдения.
      if (!attempted) probes_skipped_++;
      endProbe();
      probe_index_++;
      return Status::Running;
    }
    probe_running_ = true;
    return Status::Running;
  }

  if (fetch_.step() == HttpFetch::Status::Running) return Status::Running;
  // Ответ получен (или закончился): поля разбираются один раз, событие может ждать места.
  const Candidate& c = candidates_[probe_index_];
  bool have = false;
  if (c.probe == netcore::kProbeHttp) {
    head_.finish();
    have = head_.isHttp();
  } else {
    have = tls_.parse(&cert_);
  }
  if (!have) {
    endProbe();
    probe_index_++;
    return Status::Running;
  }
  probes_ok_++;
  probe_pending_ = true;
  delete[] cert_buf_;  // поля уже в cert_
  cert_buf_ = nullptr;
  return Status::Running;
}

bool PortScan::emitProbe(Output& out) {
  const Candidate& c = candidates_[probe_index_];
  JsonDocument d;
  d["port"] = c.port;
  JsonObject f = d["fields"].to<JsonObject>();
  if (c.probe == netcore::kProbeHttp) {
    d["source"] = "http";
    f["status"] = head_.status();
    if (head_.server()[0]) f["server"] = head_.server();
    if (head_.title()[0]) f["title"] = head_.title();
    if (head_.location()[0]) f["location"] = head_.location();
    if (head_.realm()[0]) f["realm"] = head_.realm();
  } else {
    d["source"] = "tls";
    if (cert_.subject_cn[0]) f["subject_cn"] = cert_.subject_cn;
    if (cert_.subject_o[0]) f["subject_o"] = cert_.subject_o;
    if (cert_.issuer_cn[0]) f["issuer_cn"] = cert_.issuer_cn;
    if (cert_.not_after[0]) f["not_after"] = cert_.not_after;
    if (cert_.san_count > 0) {
      JsonArray san = f["san"].to<JsonArray>();
      for (uint8_t i = 0; i < cert_.san_count; i++) san.add(cert_.san[i]);
    }
    f["self_signed"] = cert_.self_signed;
  }
  if (out.freeSpace() < cfg::kInfoReserve) return false;
  return out.event("port_info", id_, d.as<JsonVariantConst>(), false);
}

void PortScan::progress(Output& out, const char* stage, uint32_t completed, uint32_t total, bool force) {
  uint32_t now = millis();
  if (!force && last_stage_ == stage && now - last_progress_ms_ < cfg::kProgressIntervalMs) return;
  JsonDocument d;
  d["stage"] = stage;
  d["completed"] = completed;
  d["total"] = total;
  if (out.event("progress", id_, d.as<JsonVariantConst>(), false)) {
    last_progress_ms_ = now;
    last_stage_ = stage;
  }
}

void PortScan::fillCounters(JsonObject o) const {
  o["checked"] = checked();
  o["open"] = open_;
  o["closed"] = closed_;
  o["timeouts"] = timeouts_;
  o["errors"] = errors_;
}

void PortScan::fillDone(JsonObject o, size_t queue_high_water) const {
  fillCounters(o);
  o["profile"] = profileName(profile_);
  if (profile_ == Profile::Popular) o["popular_version"] = netcore::kPopularPortsVersion;
  JsonObject st = o["stats"].to<JsonObject>();
  st["elapsed_ms"] = millis() - started_ms_;
  st["window"] = cfg::kPortWindow;
  st["timeout_ms"] = cfg::kPortTimeoutMs;
  st["retried"] = retrying_ ? retry_count_ : 0;
  st["retry_recovered"] = retry_recovered_;
  st["probes"] = cand_count_;
  st["probes_ok"] = probes_ok_;
  if (probes_skipped_ > 0) st["probes_skipped"] = probes_skipped_;
  st["queue_high_water"] = queue_high_water;
  st["free_heap"] = ESP.getFreeHeap();
}
