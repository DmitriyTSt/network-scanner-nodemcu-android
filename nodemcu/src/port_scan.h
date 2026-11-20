#pragma once

#include <ArduinoJson.h>
#include <stdint.h>

#include "config.h"
#include "http_fetch.h"
#include "http_head.h"
#include "output.h"
#include "port_table.h"
#include "tls_cert.h"

struct netif;
struct tcp_pcb;

// TCP connect scan одного узла (docs/protocol.md §9). Кооперативная state machine:
//  1. ARP-проверка цели: без ARP-ответа lwIP не отправит ни одного SYN;
//  2. окно неблокирующих connect через raw API lwIP: SYN → SYN/ACK = open
//     (соединение сразу сбрасывается RST), RST = closed, нет ответа за
//     kPortTimeoutMs = timeout (это не доказывает фильтрацию);
//  3. безопасные пробы HTTP (GET /) и TLS (ClientHello, публичный сертификат)
//     на открытых портах из таблицы с пометкой пробы.
// Открытые порты не теряются: новый connect начинается, только когда в очереди
// событий есть место; если UART стоит дольше kQueueStallMs — QUEUE_OVERFLOW.
class PortScan {
 public:
  enum class Status { Running, Done, Failed };
  enum class Profile : uint8_t { Popular, Range, All };

  enum class SlotState : uint8_t { Free, Connecting, Open, Closed, Timeout, Error };
  struct Slot {
    SlotState state;
    struct tcp_pcb* pcb;
    uint16_t port;
    uint32_t started_ms;
  };

  // ip — порядок байт хоста; mac (может быть null) — для адресного ARP спящему узлу.
  void start(const char* id, struct netif* nif, uint32_t ip, const uint8_t* mac, Profile profile, uint16_t from,
             uint16_t to);
  Status step(Output& out, const char** code, const char** message);
  void stop();

  // checked/open/closed/timeouts/errors — для done и cancelled.
  void fillCounters(JsonObject o) const;
  void fillDone(JsonObject o, size_t queue_high_water) const;

 private:
  enum class State { Idle, Arp, Scan, Probe };
  struct Candidate {
    uint16_t port;
    uint8_t probe;  // netcore::PortProbe
  };

  Status stepArp(const char** code, const char** message);
  Status stepScan(Output& out, const char** code, const char** message);
  Status stepProbe(Output& out, const char** code, const char** message);
  bool finishSlot(Output& out, Slot& s);
  bool peekPort(uint16_t* port) const;
  void advancePort();
  bool portsDone() const;
  void launch(Output& out, uint32_t now, const char** code, const char** message, bool* failed);
  bool emitProbe(Output& out);
  void endProbe();
  void progress(Output& out, const char* stage, uint32_t completed, uint32_t total, bool force);
  // Очередь не принимает события: true — ждать дольше нельзя.
  bool stalled(uint32_t now);
  uint32_t checked() const { return open_ + closed_ + timeouts_ + errors_; }

  State state_ = State::Idle;
  char id_[cfg::kMaxIdLength + 1] = {};
  struct netif* nif_ = nullptr;
  uint32_t ip_ = 0;
  uint8_t mac_[6] = {};
  bool has_mac_ = false;
  Profile profile_ = Profile::Popular;
  netcore::PortIter iter_;

  uint8_t arp_attempts_ = 0;
  uint32_t arp_sent_ms_ = 0;

  Slot slots_[cfg::kPortWindow] = {};
  uint32_t open_ = 0, closed_ = 0, timeouts_ = 0, errors_ = 0;
  // Порты с таймаутом для одного повтора; при переполнении повтор не делается.
  uint16_t retry_[cfg::kPortRetryMax] = {};
  uint8_t retry_count_ = 0;
  bool retry_overflow_ = false;
  bool retrying_ = false;
  uint8_t retry_index_ = 0;
  uint8_t retry_recovered_ = 0;
  uint32_t pcb_wait_since_ = 0;   // 0 — pcb есть
  uint32_t queue_wait_since_ = 0;  // 0 — очередь принимает

  Candidate candidates_[cfg::kMaxServiceProbes] = {};
  uint8_t cand_count_ = 0;
  uint8_t probe_index_ = 0;
  uint8_t probes_ok_ = 0;
  uint8_t probes_skipped_ = 0;
  bool probe_running_ = false;
  bool probe_pending_ = false;  // результат пробы ждёт места в очереди
  HttpFetch fetch_;
  netcore::HttpHead head_;
  netcore::TlsCertReader tls_;
  netcore::TlsCertInfo cert_;
  uint8_t* cert_buf_ = nullptr;

  uint32_t started_ms_ = 0;
  uint32_t last_progress_ms_ = 0;
  const char* last_stage_ = nullptr;
};
