#include "ping.h"

#include <Arduino.h>
#include <string.h>

#include "icmp_probe.h"

namespace {
// Каждая операция ping использует свой диапазон seq на проводе, чтобы запоздавший
// ответ на пакет прошлой (например, отменённой) операции не засчитался новой.
uint16_t g_seq_epoch = 0;
}  // namespace

bool Ping::start(const char* id, uint32_t ip, uint8_t count, uint32_t interval_ms, uint32_t timeout_ms) {
  if (!icmp::begin()) return false;
  strncpy(id_, id, cfg::kMaxIdLength);
  id_[cfg::kMaxIdLength] = 0;
  ip_ = ip;
  count_ = count > cfg::kPingMaxCount ? cfg::kPingMaxCount : count;
  interval_ms_ = interval_ms;
  timeout_ms_ = timeout_ms;
  next_ = 0;
  memset(slots_, 0, sizeof(slots_));
  stats_.reset();
  g_seq_epoch = uint16_t(g_seq_epoch + 1);
  seq_base_ = uint16_t(0x8000u | ((g_seq_epoch & 0x3FFu) << 5));  // 32 seq на операцию
  started_ms_ = millis();
  active_ = true;
  return true;
}

void Ping::stop() {
  if (active_) icmp::end();
  active_ = false;
}

bool Ping::emit(Output& out, uint8_t index) {
  Slot& s = slots_[index];
  JsonDocument d;
  d["seq"] = index + 1;
  if (s.state == SlotState::Reply) {
    char rtt[16];
    netcore::formatTenths(netcore::usToTenthsMs(s.rtt_us), rtt, sizeof(rtt));
    d["status"] = "reply";
    d["rtt_ms"] = serialized(rtt);
  } else {
    d["status"] = "timeout";
  }
  if (!out.event("ping_sample", id_, d.as<JsonVariantConst>(), false)) return false;
  s.state = SlotState::Emitted;
  return true;
}

Ping::Status Ping::step(Output& out, bool* overflow) {
  *overflow = false;
  if (!active_) return Status::Done;

  icmp::Reply r;
  while (icmp::pop(&r)) {
    if (r.ip != ip_) continue;
    uint16_t n = uint16_t(r.seq - seq_base_ - 1);
    if (n >= next_) continue;  // чужой или не отправленный seq
    Slot& s = slots_[n];
    if (s.state != SlotState::InFlight) continue;  // уже таймаут или дубликат
    s.rtt_us = r.at_us - s.sent_us;
    s.state = SlotState::Reply;
    stats_.addReply(s.rtt_us);
  }

  uint32_t now = millis();
  for (uint8_t i = 0; i < next_; i++) {
    Slot& s = slots_[i];
    if (s.state == SlotState::InFlight && now - s.sent_ms >= timeout_ms_) s.state = SlotState::Timeout;
  }

  if (next_ < count_ && now - started_ms_ >= uint32_t(next_) * interval_ms_) {
    Slot& s = slots_[next_];
    s.sent_ms = now;
    s.sent_us = micros();
    stats_.addSent();
    // Пакет, который не удалось отправить (нет буферов lwIP), считается потерянным.
    s.state = icmp::send(ip_, uint16_t(seq_base_ + next_ + 1)) ? SlotState::InFlight : SlotState::Timeout;
    next_++;
  }

  bool all_emitted = next_ >= count_;
  for (uint8_t i = 0; i < next_; i++) {
    Slot& s = slots_[i];
    if (s.state == SlotState::Reply || s.state == SlotState::Timeout) {
      // Не больше 20 коротких выборок: если очередь не принимает даже их,
      // UART стоит — как и сканер, завершаем операцию QUEUE_OVERFLOW.
      if (!emit(out, i)) {
        *overflow = true;
        return Status::Running;
      }
    }
    if (s.state != SlotState::Emitted) all_emitted = false;
  }
  return all_emitted ? Status::Done : Status::Running;
}
