#include "nbstat.h"

#include <string.h>

namespace netcore {
namespace nbstat {

namespace {

uint16_t rd16(const uint8_t* p) { return uint16_t((uint16_t(p[0]) << 8) | p[1]); }

// Имя NetBIOS: 15 байт с пробелами в конце. Не-ASCII (кодовая страница OEM) → '?'.
void copyName(char* dst, const uint8_t* src) {
  size_t n = 15;
  while (n > 0 && (src[n - 1] == ' ' || src[n - 1] == 0)) n--;
  for (size_t i = 0; i < n; i++) {
    uint8_t c = src[i];
    dst[i] = (c >= 0x20 && c < 0x7F) ? char(c) : '?';
  }
  dst[n] = 0;
}

}  // namespace

size_t buildQuery(uint8_t* buf, size_t cap, uint16_t id) {
  if (cap < kQueryLen) return 0;
  memset(buf, 0, kQueryLen);
  buf[0] = uint8_t(id >> 8);
  buf[1] = uint8_t(id);
  buf[5] = 1;  // QDCOUNT
  buf[12] = 32;
  // Имя "*" + 15 нулевых байт в first-level encoding: каждый полубайт + 'A'.
  buf[13] = 'C';
  buf[14] = 'K';
  for (size_t i = 15; i < 45; i++) buf[i] = 'A';
  buf[45] = 0;
  buf[47] = 0x21;  // NBSTAT
  buf[49] = 0x01;  // IN
  return kQueryLen;
}

bool parse(const uint8_t* msg, size_t len, Result* out) {
  out->name[0] = 0;
  out->workgroup[0] = 0;
  if (len < 12) return false;
  uint16_t flags = rd16(msg + 2);
  if ((flags & 0x8000) == 0 || rd16(msg + 6) == 0) return false;  // не ответ или нет записей
  size_t p = 12;
  // Имя записи: последовательность меток либо указатель сжатия.
  while (true) {
    if (p >= len) return false;
    uint8_t l = msg[p];
    if ((l & 0xC0) == 0xC0) {
      p += 2;
      break;
    }
    if (l == 0) {
      p += 1;
      break;
    }
    p += 1 + l;
  }
  if (p + 10 > len) return false;
  if (rd16(msg + p) != 0x21) return false;
  uint16_t rdlen = rd16(msg + p + 8);
  p += 10;
  if (rdlen < 1 || p + rdlen > len) return false;
  uint8_t count = msg[p++];
  for (uint8_t i = 0; i < count; i++) {
    if (p + 18 > len) break;
    const uint8_t* e = msg + p;
    uint8_t suffix = e[15];
    bool group = (rd16(e + 16) & 0x8000) != 0;
    if (suffix == 0x00) {
      if (!group && out->name[0] == 0) copyName(out->name, e);
      if (group && out->workgroup[0] == 0) copyName(out->workgroup, e);
    }
    p += 18;
  }
  return out->name[0] != 0 || out->workgroup[0] != 0;
}

}  // namespace nbstat
}  // namespace netcore
