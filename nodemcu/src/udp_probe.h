#pragma once

#include <stddef.h>
#include <stdint.h>

struct netif;

// UDP-сокет этапа обогащения поверх lwIP udp_pcb: отправка unicast/multicast
// и кольцо принятых пакетов. Пакеты копируются в кольцо в контексте lwIP и
// разбираются из loop(). Буферы выделяются в open() и освобождаются в close(),
// чтобы не держать память между этапами. Открыт не больше одного сокета.
class UdpProbe {
 public:
  static constexpr size_t kMaxPacket = 1472;
  static constexpr uint8_t kMaxSlots = 8;

  struct Packet {
    uint32_t ip;  // источник, порядок байт хоста
    uint16_t port;
    uint16_t len;
    bool truncated;  // пакет длиннее slot_size — разбирается начало
    uint8_t* data;
  };

  // port = 0 — эфемерный порт. group != 0 — подписка IGMP на группу.
  // slots × slot_size — кольцо приёма (в кольце помещается slots-1 пакетов).
  bool open(struct netif* nif, uint16_t port, uint32_t group, uint8_t multicast_ttl, uint8_t slots = 4,
            uint16_t slot_size = kMaxPacket);
  void close();
  bool isOpen() const { return pcb_ != nullptr; }

  bool sendTo(uint32_t ip, uint16_t port, const uint8_t* data, size_t len);

  // Самый старый принятый пакет или nullptr; после разбора — pop().
  const Packet* peek() const;
  void pop();

  uint32_t received() const { return received_; }
  uint32_t dropped() const { return dropped_; }

  // Вызывается из callback lwIP.
  void onPacket(const void* p, uint32_t ip, uint16_t port);

 private:
  struct udp_pcb* pcb_ = nullptr;
  struct netif* nif_ = nullptr;
  uint32_t group_ = 0;
  Packet slots_[kMaxSlots] = {};
  uint8_t* pool_ = nullptr;
  uint8_t slot_count_ = 0;
  uint16_t slot_size_ = 0;
  volatile uint8_t head_ = 0;
  volatile uint8_t tail_ = 0;
  uint32_t received_ = 0;
  uint32_t dropped_ = 0;
};
