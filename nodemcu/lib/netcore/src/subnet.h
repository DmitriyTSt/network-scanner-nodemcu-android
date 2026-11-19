#pragma once

#include <stdint.h>

namespace netcore {

// IPv4 в порядке байт хоста: 192.168.1.10 == 0xC0A8010A.
struct Subnet {
  uint32_t network;
  uint32_t broadcast;
  uint32_t host_count;  // адреса узлов без network/broadcast

  // Возвращает false для масок без адресов узлов (/31, /32) и некорректных масок.
  static bool fromIpMask(uint32_t ip, uint32_t mask, Subnet* out);

  uint32_t hostAt(uint32_t index) const { return network + 1 + index; }
  bool contains(uint32_t ip) const { return ip > network && ip < broadcast; }
  uint32_t indexOf(uint32_t ip) const { return ip - network - 1; }
};

// Сетевой порядок байт (как в lwIP ip4_addr_t.addr на little-endian) <-> хостовый.
uint32_t ipFromBytes(const uint8_t b[4]);

// Строгий разбор "a.b.c.d": четыре десятичных октета 0-255, без пробелов,
// знаков и ведущих нулей ("010" отклоняется). Результат — порядок байт хоста.
bool parseIpv4(const char* s, uint32_t* out);

// "aa:bb:cc:dd:ee:ff" (регистр не важен, только двоеточия).
bool parseMac(const char* s, uint8_t out[6]);

// Битовая карта найденных узлов фиксированного размера.
class HostBitmap {
 public:
  static constexpr uint32_t kMaxHosts = 4096;

  void reset(uint32_t count);
  bool test(uint32_t i) const;
  // true, если бит ранее не был установлен.
  bool set(uint32_t i);
  uint32_t count() const { return set_count_; }

 private:
  uint8_t bits_[kMaxHosts / 8];
  uint32_t size_ = 0;
  uint32_t set_count_ = 0;
};

}  // namespace netcore
