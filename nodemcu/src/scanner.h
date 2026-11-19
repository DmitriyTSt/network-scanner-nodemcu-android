#pragma once

#include <stdint.h>

#include "config.h"
#include "enricher.h"
#include "output.h"
#include "subnet.h"
#include "text.h"

struct netif;

// Сканирование подсети. Быстрый режим: активный ARP по всей подсети, повтор по
// ненайденным, ICMP echo к найденным (RTT) и reverse DNS. Полный режим: больше
// повторных проходов с паузами, «пробуждение» известных устройств (hints) и все
// этапы обогащения (Enricher). Каждый новый узел сразу уходит событием
// device_found. Кооперативная state machine.
class Scanner {
 public:
  enum class Status { Running, Done, Failed };

  struct Tracked {
    uint32_t ip;
    uint8_t mac[6];
  };
  struct Hint {
    uint32_t ip;
    uint8_t mac[6];
    bool has_mac;
  };

  // ip/mask — в порядке байт хоста. hints — только для полного режима, IP из подсети.
  bool start(const char* id, struct netif* nif, uint32_t self_ip, uint32_t mask, bool full, const Hint* hints,
             uint8_t hint_count, const char** code, const char** message);
  Status step(Output& out, const char** code, const char** message);
  void stop();

  bool active() const { return state_ != State::Idle; }
  uint32_t checked() const { return arp_index_; }
  uint32_t devices() const { return found_.count(); }
  void fillStats(JsonObject o, size_t queue_high_water) const;

  // Для Enricher: найденные узлы (до kMaxTrackedDevices) и их MAC.
  uint16_t hostCount() const { return tracked_count_; }
  const Tracked& hostAt(uint16_t i) const { return tracked_[i]; }
  const uint8_t* macFor(uint32_t ip) const;
  bool inSubnet(uint32_t ip) const { return subnet_.contains(ip); }
  // Узел ответил на multicast, но ARP его не нашёл: запросить ARP (однократно).
  void noteUnknown(uint32_t ip);

 private:
  enum class State { Idle, ArpPass, ArpWait, RetryPause, RetryPass, RetryWait, Wake, WakeWait, Icmp, Enrich };

  struct Pending {
    bool active;
    uint16_t slot;  // индекс в tracked_
    uint16_t seq;
    uint32_t sent_us;
    uint32_t sent_ms;
  };

  bool drainArp(Output& out);
  bool drainIcmp(Output& out);
  void progress(Output& out, const char* stage, uint32_t completed, uint32_t total, bool force);
  bool nextUnfound(uint32_t* index);
  bool isFound(uint32_t ip) const { return subnet_.contains(ip) && found_.test(subnet_.indexOf(ip)); }

  State state_ = State::Idle;
  char id_[cfg::kMaxIdLength + 1] = {};
  struct netif* nif_ = nullptr;
  uint32_t self_ip_ = 0;
  bool full_ = false;
  netcore::Subnet subnet_ = {};
  netcore::HostBitmap found_;

  uint32_t arp_index_ = 0;    // первый проход: обработано адресов
  uint32_t retry_index_ = 0;  // повтор: позиция курсора
  uint32_t retry_total_ = 0;
  uint32_t retry_done_ = 0;
  uint8_t retry_pass_ = 0;
  uint8_t retry_passes_ = 0;
  uint32_t last_send_ms_ = 0;
  uint32_t wait_started_ms_ = 0;

  Hint hints_[cfg::kMaxHints] = {};
  uint8_t hint_count_ = 0;
  uint8_t wake_round_ = 0;
  uint16_t wake_found_ = 0;

  Tracked tracked_[cfg::kMaxTrackedDevices];
  uint16_t tracked_count_ = 0;
  uint16_t icmp_next_ = 0;
  uint16_t icmp_done_ = 0;
  uint16_t icmp_seq_ = 0;
  uint16_t icmp_replies_ = 0;
  Pending pending_[cfg::kIcmpWindow] = {};

  netcore::HashSet noted_;  // IP, которым уже отправлен ARP из-за multicast-ответа
  Enricher enricher_;

  uint32_t last_progress_ms_ = 0;
  const char* last_stage_ = nullptr;
  uint32_t started_ms_ = 0;
  uint32_t passive_found_ = 0;
  uint16_t late_found_ = 0;  // найдены после ARP-проходов (wake, multicast)
};
