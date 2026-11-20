#include "text.h"

#include <string.h>

namespace netcore {

void utf8Truncate(char* s, size_t max) {
  size_t n = strlen(s);
  if (n <= max) return;
  size_t cut = max;
  // Отступаем к началу символа: байты продолжения имеют вид 10xxxxxx.
  while (cut > 0 && (uint8_t(s[cut]) & 0xC0) == 0x80) cut--;
  s[cut] = 0;
}

void utf8DropIncomplete(char* s) {
  size_t n = strlen(s);
  size_t cut = n;
  while (cut > 0 && (uint8_t(s[cut - 1]) & 0xC0) == 0x80) cut--;
  if (cut == 0) {
    s[0] = 0;  // одни байты продолжения
    return;
  }
  uint8_t lead = uint8_t(s[cut - 1]);
  if (lead < 0xC0) {
    if (cut != n) s[cut] = 0;  // продолжения без ведущего байта
    return;
  }
  size_t need = (lead & 0xE0) == 0xC0 ? 2 : (lead & 0xF0) == 0xE0 ? 3 : 4;
  if (n - (cut - 1) < need) s[cut - 1] = 0;
}

size_t copyText(char* dst, size_t cap, const char* src, size_t len) {
  if (cap == 0) return 0;
  size_t n = 0;
  bool truncated = false;
  for (size_t i = 0; i < len; i++) {
    if (n + 1 >= cap) {
      truncated = true;
      break;
    }
    uint8_t c = uint8_t(src[i]);
    dst[n++] = (c < 0x20 || c == 0x7F) ? ' ' : char(c);
  }
  dst[n] = 0;
  if (truncated) {
    utf8DropIncomplete(dst);
    n = strlen(dst);
  }
  return n;
}

void utf8Sanitize(char* s) {
  size_t i = 0;
  while (s[i]) {
    uint8_t c = uint8_t(s[i]);
    size_t need = c < 0x80 ? 0 : (c & 0xE0) == 0xC0 ? 1 : (c & 0xF0) == 0xE0 ? 2 : (c & 0xF8) == 0xF0 ? 3 : 4;
    bool ok = need < 4 && !(c == 0xC0 || c == 0xC1);
    for (size_t k = 1; ok && k <= need; k++) ok = (uint8_t(s[i + k]) & 0xC0) == 0x80;
    if (!ok) {
      s[i++] = '?';
      continue;
    }
    i += need + 1;
  }
}

void collapseSpaces(char* s) {
  size_t w = 0;
  bool space = false;
  for (size_t r = 0; s[r]; r++) {
    char c = s[r];
    if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
      space = true;
      continue;
    }
    if (space && w > 0) s[w++] = ' ';
    space = false;
    s[w++] = c;
  }
  s[w] = 0;
}

void trimSpaces(char* s) {
  size_t n = strlen(s);
  while (n > 0 && (s[n - 1] == ' ' || s[n - 1] == '\t')) s[--n] = 0;
  size_t start = 0;
  while (s[start] == ' ' || s[start] == '\t') start++;
  if (start > 0) memmove(s, s + start, n - start + 1);
}

static char lower(char c) { return (c >= 'A' && c <= 'Z') ? char(c - 'A' + 'a') : c; }

bool equalsIgnoreCase(const char* a, const char* b) {
  while (*a && *b) {
    if (lower(*a) != lower(*b)) return false;
    a++;
    b++;
  }
  return *a == *b;
}

bool startsWithIgnoreCase(const char* s, const char* prefix) {
  while (*prefix) {
    if (lower(*s) != lower(*prefix)) return false;
    s++;
    prefix++;
  }
  return true;
}

uint32_t fnv1a(const void* data, size_t len, uint32_t seed) {
  const uint8_t* p = static_cast<const uint8_t*>(data);
  uint32_t h = seed;
  for (size_t i = 0; i < len; i++) {
    h ^= p[i];
    h *= 16777619u;
  }
  return h;
}

uint32_t fnv1aStr(const char* s, uint32_t seed) { return fnv1a(s, strlen(s), seed); }

bool HashSet::contains(uint32_t h) const {
  for (uint16_t i = 0; i < count_; i++) {
    if (items_[i] == h) return true;
  }
  return false;
}

bool HashSet::insert(uint32_t h) {
  if (contains(h)) return false;
  if (count_ < kCapacity) items_[count_++] = h;
  return true;
}

}  // namespace netcore
