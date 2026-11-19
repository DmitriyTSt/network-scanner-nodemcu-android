#include "dns_msg.h"

#include <stdio.h>
#include <string.h>

#include "text.h"

namespace netcore {
namespace dns {

namespace {

uint16_t rd16(const uint8_t* p) { return uint16_t((uint16_t(p[0]) << 8) | p[1]); }
uint32_t rd32(const uint8_t* p) {
  return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}
void wr16(uint8_t* p, uint16_t v) {
  p[0] = uint8_t(v >> 8);
  p[1] = uint8_t(v);
}

constexpr uint16_t kMaxRecords = 64;
constexpr int kMaxJumps = 16;

}  // namespace

size_t reverseName(uint32_t ip, char* out, size_t cap) {
  int n = snprintf(out, cap, "%u.%u.%u.%u.in-addr.arpa", unsigned(ip & 0xFF), unsigned((ip >> 8) & 0xFF),
                   unsigned((ip >> 16) & 0xFF), unsigned((ip >> 24) & 0xFF));
  if (n < 0 || size_t(n) >= cap) {
    if (cap > 0) out[0] = 0;
    return 0;
  }
  return size_t(n);
}

QueryBuilder::QueryBuilder(uint8_t* buf, size_t cap, uint16_t id, bool recursion_desired)
    : buf_(buf), cap_(cap), len_(12) {
  if (cap < 12) {
    failed_ = true;
    return;
  }
  memset(buf, 0, 12);
  wr16(buf, id);
  wr16(buf + 2, recursion_desired ? 0x0100 : 0x0000);
}

bool QueryBuilder::add(const char* name, uint16_t type, bool unicast_response) {
  if (failed_) return false;
  size_t p = len_;
  const char* s = name;
  size_t total = 0;
  while (*s) {
    const char* dot = strchr(s, '.');
    size_t l = dot ? size_t(dot - s) : strlen(s);
    if (l == 0 || l > 63 || p + 1 + l >= cap_) {
      failed_ = true;
      return false;
    }
    buf_[p++] = uint8_t(l);
    memcpy(buf_ + p, s, l);
    p += l;
    total += l + 1;
    s += l;
    if (*s == '.') s++;
  }
  if (total + 1 > 255 || p + 5 > cap_) {
    failed_ = true;
    return false;
  }
  buf_[p++] = 0;
  wr16(buf_ + p, type);
  wr16(buf_ + p + 2, uint16_t(unicast_response ? 0x8001 : 0x0001));
  p += 4;
  len_ = p;
  count_++;
  wr16(buf_ + 4, count_);
  return true;
}

size_t readName(const uint8_t* msg, size_t len, size_t pos, Name* out) {
  size_t n = 0;
  size_t end = 0;
  int jumps = 0;
  bool first = true;
  out->truncated = false;
  out->first_label_len = 0;
  out->text[0] = 0;
  size_t p = pos;
  while (true) {
    if (p >= len) return 0;
    uint8_t l = msg[p];
    if ((l & 0xC0) == 0xC0) {
      if (p + 1 >= len) return 0;
      size_t target = (size_t(l & 0x3F) << 8) | msg[p + 1];
      if (end == 0) end = p + 2;
      if (target >= p || ++jumps > kMaxJumps) return 0;  // только назад: без циклов
      p = target;
      continue;
    }
    if ((l & 0xC0) != 0) return 0;  // зарезервированные типы меток
    if (l == 0) {
      if (end == 0) end = p + 1;
      break;
    }
    if (p + 1 + l > len) return 0;
    if (!first) {
      if (n + 1 < kMaxName) {
        out->text[n++] = '.';
      } else {
        out->truncated = true;
      }
    }
    for (uint8_t i = 0; i < l; i++) {
      if (n + 1 >= kMaxName) {
        out->truncated = true;
        break;
      }
      uint8_t c = msg[p + 1 + i];
      out->text[n++] = (c < 0x20 || c == 0x7F) ? ' ' : char(c);
    }
    if (first) {
      out->first_label_len = uint16_t(n);
      first = false;
    }
    p += 1 + l;
  }
  out->text[n] = 0;
  if (out->truncated) {
    utf8DropIncomplete(out->text);
    if (out->first_label_len > strlen(out->text)) out->first_label_len = uint16_t(strlen(out->text));
  }
  return end;
}

bool Reader::begin(const uint8_t* msg, size_t len) {
  msg_ = msg;
  len_ = len;
  remaining_ = 0;
  if (len < 12) return false;
  id_ = rd16(msg);
  flags_ = rd16(msg + 2);
  uint16_t qd = rd16(msg + 4);
  uint32_t total = uint32_t(rd16(msg + 6)) + rd16(msg + 8) + rd16(msg + 10);
  pos_ = 12;
  Name skip;
  for (uint16_t i = 0; i < qd; i++) {
    size_t after = readName(msg, len, pos_, &skip);
    if (after == 0 || after + 4 > len) return false;
    pos_ = after + 4;
  }
  remaining_ = uint16_t(total > kMaxRecords ? kMaxRecords : total);
  return true;
}

bool Reader::next(Record* r) {
  if (remaining_ == 0) return false;
  remaining_--;
  size_t after = readName(msg_, len_, pos_, &r->name);
  if (after == 0 || after + 10 > len_) {
    remaining_ = 0;
    return false;
  }
  const uint8_t* h = msg_ + after;
  r->type = rd16(h);
  r->ttl = rd32(h + 4);
  r->rdlen = rd16(h + 8);
  size_t rd = after + 10;
  if (rd + r->rdlen > len_) {
    remaining_ = 0;
    return false;
  }
  r->rdata = msg_ + rd;
  r->a = 0;
  r->port = 0;
  r->target.text[0] = 0;
  r->target.first_label_len = 0;
  r->target.truncated = false;
  pos_ = rd + r->rdlen;
  switch (r->type) {
    case kTypeA:
      if (r->rdlen == 4) r->a = rd32(r->rdata);
      break;
    case kTypePtr:
      if (readName(msg_, len_, rd, &r->target) == 0) r->target.text[0] = 0;
      break;
    case kTypeSrv:
      if (r->rdlen >= 7) {
        r->port = rd16(r->rdata + 4);
        if (readName(msg_, len_, rd + 6, &r->target) == 0) r->target.text[0] = 0;
      }
      break;
    default:
      break;
  }
  return true;
}

bool txtNext(const uint8_t* rdata, uint16_t rdlen, uint16_t* pos, const char** s, uint8_t* n) {
  while (*pos < rdlen) {
    uint8_t l = rdata[*pos];
    if (*pos + 1 + l > rdlen) {
      *pos = rdlen;
      return false;
    }
    *s = reinterpret_cast<const char*>(rdata + *pos + 1);
    *n = l;
    *pos = uint16_t(*pos + 1 + l);
    if (l > 0) return true;
  }
  return false;
}

}  // namespace dns
}  // namespace netcore
