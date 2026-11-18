#pragma once

#include <stdint.h>

#include "config.h"
#include "output.h"
#include "ping_stats.h"

// Ping одного IPv4-узла: count пакетов ICMP echo раз в interval_ms, на каждый
// пакет — событие ping_sample (reply с RTT или timeout через timeout_ms).
// Кооперативная state machine поверх icmp_probe, шаг выполняется из loop().
class Ping {
 public:
  enum class Status { Running, Done };

  // ip — в порядке байт хоста. Параметры уже проверены вызывающим.
  bool start(const char* id, uint32_t ip, uint8_t count, uint32_t interval_ms, uint32_t timeout_ms);
  // overflow = true — очередь событий не приняла ping_sample, операцию надо завершить ошибкой.
  Status step(Output& out, bool* overflow);
  void stop();

  const netcore::PingStats& stats() const { return stats_; }

 private:
  enum class SlotState : uint8_t { Unsent, InFlight, Reply, Timeout, Emitted };
  struct Slot {
    SlotState state;
    uint32_t sent_us;
    uint32_t sent_ms;
    uint32_t rtt_us;
  };

  bool emit(Output& out, uint8_t index);

  bool active_ = false;
  char id_[cfg::kMaxIdLength + 1] = {};
  uint32_t ip_ = 0;
  uint8_t count_ = 0;
  uint32_t interval_ms_ = 0;
  uint32_t timeout_ms_ = 0;
  uint8_t next_ = 0;  // индекс следующего пакета к отправке
  uint32_t started_ms_ = 0;
  uint16_t seq_base_ = 0;  // seq на проводе = seq_base_ + номер пакета
  Slot slots_[cfg::kPingMaxCount] = {};
  netcore::PingStats stats_;
};
