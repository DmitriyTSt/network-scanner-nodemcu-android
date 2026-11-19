#include "scanner.h"

#include <Arduino.h>
#include <string.h>

#include "arp_probe.h"
#include "icmp_probe.h"

namespace {

void formatIp(uint32_t ip, char* out) {
  snprintf(out, 16, "%u.%u.%u.%u", unsigned((ip >> 24) & 0xFF), unsigned((ip >> 16) & 0xFF),
           unsigned((ip >> 8) & 0xFF), unsigned(ip & 0xFF));
}

void formatMac(const uint8_t* m, char* out) {
  snprintf(out, 18, "%02x:%02x:%02x:%02x:%02x:%02x", m[0], m[1], m[2], m[3], m[4], m[5]);
}

}  // namespace

bool Scanner::start(const char* id, struct netif* nif, uint32_t self_ip, uint32_t mask, bool full,
                    const Hint* hints, uint8_t hint_count, const char** code, const char** message) {
  netcore::Subnet s;
  if (!netcore::Subnet::fromIpMask(self_ip, mask, &s)) {
    *code = "SUBNET_UNSUPPORTED";
    *message = "Subnet has no host addresses to scan";
    return false;
  }
  if (s.host_count > cfg::kMaxScanHosts) {
    *code = "SUBNET_TOO_LARGE";
    *message = "Subnet is larger than the supported scan limit";
    return false;
  }
  if (hint_count > cfg::kMaxHints) {
    *code = "INVALID_ARGUMENT";
    *message = "Too many hints";
    return false;
  }
  for (uint8_t i = 0; i < hint_count; i++) {
    if (!s.contains(hints[i].ip)) {
      *code = "INVALID_ARGUMENT";
      *message = "Hint address is outside the subnet";
      return false;
    }
  }
  if (nif == nullptr) {
    *code = "NOT_READY";
    *message = "Wi-Fi interface is not available";
    return false;
  }
  if (!icmp::begin()) {
    *code = "OUT_OF_MEMORY";
    *message = "Cannot allocate ICMP socket";
    return false;
  }
  strncpy(id_, id, cfg::kMaxIdLength);
  id_[cfg::kMaxIdLength] = 0;
  nif_ = nif;
  self_ip_ = self_ip;
  subnet_ = s;
  found_.reset(s.host_count);
  full_ = full;
  arp_index_ = retry_index_ = retry_total_ = retry_done_ = 0;
  retry_pass_ = 0;
  retry_passes_ = full ? cfg::kFullRetryPasses : cfg::kArpRetryPasses;
  hint_count_ = full ? hint_count : 0;
  for (uint8_t i = 0; i < hint_count_; i++) hints_[i] = hints[i];
  wake_round_ = 0;
  wake_found_ = 0;
  late_found_ = 0;
  noted_.clear();
  tracked_count_ = icmp_next_ = icmp_done_ = icmp_replies_ = 0;
  memset(pending_, 0, sizeof(pending_));
  last_progress_ms_ = 0;
  last_stage_ = nullptr;
  passive_found_ = 0;
  started_ms_ = last_send_ms_ = millis();
  arp::resetStats();
  arp::setCapture(true);
  state_ = State::ArpPass;
  return true;
}

void Scanner::stop() {
  enricher_.stop();
  arp::setCapture(false);
  icmp::end();
  state_ = State::Idle;
}

const uint8_t* Scanner::macFor(uint32_t ip) const {
  for (uint16_t i = 0; i < tracked_count_; i++) {
    if (tracked_[i].ip == ip) return tracked_[i].mac;
  }
  return nullptr;
}

void Scanner::noteUnknown(uint32_t ip) {
  if (!subnet_.contains(ip) || ip == self_ip_ || isFound(ip)) return;
  if (noted_.insert(ip)) arp::sendRequest(nif_, ip);
}

bool Scanner::nextUnfound(uint32_t* index) {
  while (retry_index_ < subnet_.host_count) {
    uint32_t i = retry_index_++;
    if (subnet_.hostAt(i) == self_ip_ || found_.test(i)) continue;
    *index = i;
    return true;
  }
  return false;
}

void Scanner::progress(Output& out, const char* stage, uint32_t completed, uint32_t total, bool force) {
  uint32_t now = millis();
  if (!force && stage == last_stage_ && now - last_progress_ms_ < cfg::kProgressIntervalMs) return;
  JsonDocument d;
  d["stage"] = stage;
  d["completed"] = completed;
  d["total"] = total;
  if (stage != nullptr && strcmp(stage, "discovery_retry") == 0) {
    d["pass"] = retry_pass_ + 1;
    d["passes"] = retry_passes_;
  }
  // progress можно пропустить при нехватке места — устройства важнее.
  if (out.event("progress", id_, d.as<JsonVariantConst>(), false)) {
    last_progress_ms_ = now;
    last_stage_ = stage;
  }
}

bool Scanner::drainArp(Output& out) {
  arp::Observation o;
  while (arp::pop(&o)) {
    if (!subnet_.contains(o.ip) || o.ip == self_ip_) continue;
    uint32_t idx = subnet_.indexOf(o.ip);
    if (!found_.set(idx)) continue;
    if (!o.reply) passive_found_++;
    if (state_ == State::Wake || state_ == State::WakeWait) wake_found_++;
    if (state_ == State::Icmp || state_ == State::Enrich || state_ == State::Wake || state_ == State::WakeWait) {
      late_found_++;
    }
    if (tracked_count_ < cfg::kMaxTrackedDevices) {
      Tracked& t = tracked_[tracked_count_++];
      t.ip = o.ip;
      memcpy(t.mac, o.mac, 6);
    }
    char ip[16], mac[18];
    formatIp(o.ip, ip);
    formatMac(o.mac, mac);
    JsonDocument d;
    d["mac"] = mac;
    d["ip"] = ip;
    d["source"] = "arp";
    if (!out.event("device_found", id_, d.as<JsonVariantConst>(), false)) return false;
  }
  return true;
}

bool Scanner::drainIcmp(Output& out) {
  icmp::Reply r;
  while (icmp::pop(&r)) {
    for (auto& p : pending_) {
      if (!p.active || p.seq != r.seq || tracked_[p.slot].ip != r.ip) continue;
      p.active = false;
      icmp_done_++;
      icmp_replies_++;
      float rtt = float(r.at_us - p.sent_us) / 1000.0f;
      char ip[16], mac[18];
      formatIp(r.ip, ip);
      formatMac(tracked_[p.slot].mac, mac);
      JsonDocument d;
      d["mac"] = mac;
      d["ip"] = ip;
      d["source"] = "icmp";
      d["fields"]["rtt_ms"] = serialized(String(rtt, 1));
      if (!out.event("device_info", id_, d.as<JsonVariantConst>(), false)) return false;
      break;
    }
  }
  return true;
}

Scanner::Status Scanner::step(Output& out, const char** code, const char** message) {
  if (state_ == State::Idle) return Status::Done;
  if (!drainArp(out)) {
    *code = "QUEUE_OVERFLOW";
    *message = "Outgoing queue is full; scan stopped to avoid losing devices";
    return Status::Failed;
  }
  uint32_t now = millis();
  const uint32_t total = subnet_.host_count;

  switch (state_) {
    case State::ArpPass: {
      if (now - last_send_ms_ < cfg::kArpIntervalMs) break;
      last_send_ms_ = now;
      for (uint8_t b = 0; b < cfg::kArpBurst && arp_index_ < total;) {
        uint32_t ip = subnet_.hostAt(arp_index_);
        if (ip == self_ip_ || found_.test(arp_index_)) {
          arp_index_++;
          continue;
        }
        if (!arp::sendRequest(nif_, ip)) break;  // нет буферов — повторим на следующем шаге
        arp_index_++;
        b++;
      }
      progress(out, "discovery", arp_index_, total, false);
      if (arp_index_ >= total) {
        progress(out, "discovery", arp_index_, total, true);
        state_ = State::ArpWait;
        wait_started_ms_ = now;
      }
      break;
    }
    case State::ArpWait:
    case State::RetryWait: {
      if (now - wait_started_ms_ < cfg::kArpWaitMs) break;
      if (state_ == State::RetryWait) retry_pass_++;
      uint32_t self_in = subnet_.contains(self_ip_) ? 1 : 0;
      uint32_t missing = total - found_.count() - self_in;
      if (retry_pass_ < retry_passes_ && missing > 0) {
        // Полный режим даёт спящим устройствам время проснуться между проходами.
        state_ = full_ ? State::RetryPause : State::RetryPass;
        wait_started_ms_ = now;
        retry_index_ = 0;
        retry_done_ = 0;
        retry_total_ = missing;
        last_send_ms_ = 0;
      } else if (hint_count_ > 0) {
        state_ = State::Wake;
        wake_round_ = 0;
        last_send_ms_ = 0;
        progress(out, "wake", 0, cfg::kWakeRounds, true);
      } else {
        state_ = State::Icmp;
        progress(out, "rtt", 0, tracked_count_, true);
      }
      break;
    }
    case State::RetryPause:
      if (now - wait_started_ms_ >= cfg::kFullRetryPauseMs) state_ = State::RetryPass;
      break;
    case State::Wake: {
      if (now - last_send_ms_ < cfg::kWakeIntervalMs) break;
      last_send_ms_ = now;
      // Известные по истории узлы, не ответившие на проходы: unicast ARP на их
      // прежний MAC (доходит до спящего клиента через буфер точки доступа) и broadcast.
      for (uint8_t i = 0; i < hint_count_; i++) {
        const Hint& h = hints_[i];
        if (h.ip == self_ip_ || isFound(h.ip)) continue;
        if (h.has_mac) arp::sendUnicastRequest(nif_, h.ip, h.mac);
        arp::sendRequest(nif_, h.ip);
      }
      wake_round_++;
      progress(out, "wake", wake_round_, cfg::kWakeRounds, false);
      if (wake_round_ >= cfg::kWakeRounds) {
        state_ = State::WakeWait;
        wait_started_ms_ = now;
      }
      break;
    }
    case State::WakeWait:
      if (now - wait_started_ms_ < cfg::kWakeWaitMs) break;
      progress(out, "wake", cfg::kWakeRounds, cfg::kWakeRounds, true);
      state_ = State::Icmp;
      progress(out, "rtt", 0, tracked_count_, true);
      break;
    case State::RetryPass: {
      if (now - last_send_ms_ < cfg::kArpIntervalMs) break;
      last_send_ms_ = now;
      bool exhausted = false;
      for (uint8_t b = 0; b < cfg::kArpBurst; b++) {
        uint32_t saved = retry_index_;
        uint32_t i;
        if (!nextUnfound(&i)) {
          exhausted = true;
          break;
        }
        if (!arp::sendRequest(nif_, subnet_.hostAt(i))) {
          retry_index_ = saved;  // повторить этот адрес позже
          break;
        }
        retry_done_++;
      }
      progress(out, "discovery_retry", retry_done_, retry_total_, false);
      if (exhausted) {
        progress(out, "discovery_retry", retry_done_, retry_total_, true);
        state_ = State::RetryWait;
        wait_started_ms_ = now;
      }
      break;
    }
    case State::Icmp: {
      if (!drainIcmp(out)) {
        *code = "QUEUE_OVERFLOW";
        *message = "Outgoing queue is full; scan stopped to avoid losing devices";
        return Status::Failed;
      }
      bool any_pending = false;
      for (auto& p : pending_) {
        if (p.active && now - p.sent_ms > cfg::kIcmpTimeoutMs) {
          p.active = false;
          icmp_done_++;
        }
        if (!p.active && icmp_next_ < tracked_count_) {
          p.slot = icmp_next_++;
          p.seq = ++icmp_seq_;
          p.sent_us = micros();
          p.sent_ms = now;
          if (icmp::send(tracked_[p.slot].ip, p.seq)) {
            p.active = true;
          } else {
            icmp_done_++;
          }
        }
        any_pending = any_pending || p.active;
      }
      progress(out, "rtt", icmp_done_, tracked_count_, false);
      if (!any_pending && icmp_next_ >= tracked_count_) {
        progress(out, "rtt", icmp_done_, tracked_count_, true);
        state_ = State::Enrich;
        enricher_.begin(this, id_, nif_, self_ip_, full_);
      }
      break;
    }
    case State::Enrich: {
      Enricher::Status s = enricher_.step(out, code, message);
      if (s == Enricher::Status::Failed) return Status::Failed;
      if (s == Enricher::Status::Done) return Status::Done;
      break;
    }
    case State::Idle:
      break;
  }
  return Status::Running;
}

void Scanner::fillStats(JsonObject o, size_t queue_high_water) const {
  const arp::Stats& s = arp::stats();
  o["hosts"] = subnet_.host_count;
  o["elapsed_ms"] = millis() - started_ms_;
  o["arp_sent"] = s.sent;
  o["arp_send_errors"] = s.send_errors;
  o["arp_rx"] = s.rx_frames;
  o["arp_ring_drops"] = s.ring_drops;
  o["passive"] = passive_found_;
  o["icmp_replies"] = icmp_replies_;
  o["queue_high_water"] = queue_high_water;
  o["free_heap"] = ESP.getFreeHeap();
  o["mode"] = full_ ? "full" : "quick";
  if (full_) {
    o["retry_passes"] = retry_passes_;
    o["hints"] = hint_count_;
    o["wake_found"] = wake_found_;
  }
  o["late_found"] = late_found_;
  enricher_.fillStats(o);
}
