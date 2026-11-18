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
