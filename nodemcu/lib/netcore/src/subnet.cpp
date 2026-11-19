#include "subnet.h"

#include <string.h>

namespace netcore {

bool Subnet::fromIpMask(uint32_t ip, uint32_t mask, Subnet* out) {
  // Маска должна быть непрерывной последовательностью единиц.
  uint32_t inverted = ~mask;
  if ((inverted & (inverted + 1)) != 0) return false;
  if (inverted < 3) return false;  // /31 и /32 — нет адресов узлов
  out->network = ip & mask;
  out->broadcast = out->network | inverted;
  out->host_count = inverted - 1;
  return true;
}

uint32_t ipFromBytes(const uint8_t b[4]) {
  return (uint32_t(b[0]) << 24) | (uint32_t(b[1]) << 16) | (uint32_t(b[2]) << 8) | uint32_t(b[3]);
}

bool parseIpv4(const char* s, uint32_t* out) {
  if (s == nullptr) return false;
  uint32_t ip = 0;
  for (int part = 0; part < 4; part++) {
    if (part > 0) {
      if (*s != '.') return false;
      s++;
    }
    if (*s < '0' || *s > '9') return false;
    if (s[0] == '0' && s[1] >= '0' && s[1] <= '9') return false;  // ведущий ноль
    uint32_t v = 0;
    int digits = 0;
    while (*s >= '0' && *s <= '9') {
      if (++digits > 3) return false;
      v = v * 10 + uint32_t(*s - '0');
      s++;
    }
    if (v > 255) return false;
    ip = (ip << 8) | v;
  }
  if (*s != 0) return false;
  *out = ip;
  return true;
}

static int hexDigit(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

bool parseMac(const char* s, uint8_t out[6]) {
  if (s == nullptr) return false;
  for (int i = 0; i < 6; i++) {
    int hi = hexDigit(s[0]);
    int lo = hi < 0 ? -1 : hexDigit(s[1]);
    if (lo < 0) return false;
    out[i] = uint8_t(hi * 16 + lo);
    s += 2;
    if (i < 5) {
      if (*s != ':') return false;
      s++;
    }
  }
  return *s == 0;
}

void HostBitmap::reset(uint32_t count) {
  memset(bits_, 0, sizeof(bits_));
  size_ = count > kMaxHosts ? kMaxHosts : count;
  set_count_ = 0;
}

bool HostBitmap::test(uint32_t i) const {
  if (i >= size_) return false;
  return (bits_[i >> 3] >> (i & 7)) & 1;
}

bool HostBitmap::set(uint32_t i) {
  if (i >= size_ || test(i)) return false;
  bits_[i >> 3] |= uint8_t(1u << (i & 7));
  set_count_++;
  return true;
}

}  // namespace netcore
