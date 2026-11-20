#include "tls_cert.h"

#include <stdio.h>
#include <string.h>

#include "text.h"

namespace netcore {
namespace {

// TLS 1.2 ECDHE/RSA с AES-GCM, ChaCha20 и CBC — чтобы ответил и старый, и новый сервер.
const uint16_t kSuites[] = {0xC02F, 0xC030, 0xC02B, 0xC02C, 0xCCA8, 0xCCA9, 0xC013, 0xC014,
                            0xC009, 0xC00A, 0x009C, 0x009D, 0x002F, 0x0035, 0x000A};
const uint16_t kGroups[] = {0x001D, 0x0017, 0x0018};  // x25519, secp256r1, secp384r1
const uint16_t kSigAlgs[] = {0x0403, 0x0503, 0x0603, 0x0804, 0x0805, 0x0806,
                             0x0401, 0x0501, 0x0601, 0x0203, 0x0201};

struct Writer {
  uint8_t* p;
  size_t cap;
  size_t n = 0;
  bool ok = true;
  void u8(uint8_t v) {
    if (n < cap) p[n] = v; else ok = false;
    n++;
  }
  void u16(uint16_t v) {
    u8(uint8_t(v >> 8));
    u8(uint8_t(v));
  }
  void u24(uint32_t v) {
    u8(uint8_t(v >> 16));
    u16(uint16_t(v));
  }
  void put16(size_t at, size_t v) {
    if (at + 1 < cap) {
      p[at] = uint8_t(v >> 8);
      p[at + 1] = uint8_t(v);
    }
  }
  void put24(size_t at, size_t v) {
    if (at + 2 < cap) {
      p[at] = uint8_t(v >> 16);
      put16(at + 1, v);
    }
  }
};

// ---- DER ----------------------------------------------------------------------

struct Der {
  const uint8_t* p;
  size_t n;
};

// Читает TLV из in; значение может быть обрезано концом буфера — тогда
// возвращается доступная часть (и *truncated = true), а in становится пустым.
bool readTlv(Der& in, uint8_t* tag, Der* val, bool* truncated = nullptr) {
  if (truncated) *truncated = false;
  if (in.n < 2) return false;
  *tag = in.p[0];
  size_t len = in.p[1];
  size_t hdr = 2;
  if (len & 0x80) {
    size_t k = len & 0x7F;
    if (k == 0 || k > 3 || in.n < 2 + k) return false;
    len = 0;
    for (size_t i = 0; i < k; i++) len = (len << 8) | in.p[2 + i];
    hdr = 2 + k;
  }
  val->p = in.p + hdr;
  if (in.n - hdr < len) {
    if (!truncated) return false;
    *truncated = true;
    val->n = in.n - hdr;
    in.p += in.n;
    in.n = 0;
    return true;
  }
  val->n = len;
  in.p += hdr + len;
  in.n -= hdr + len;
  return true;
}

bool oidIs(const Der& oid, const uint8_t* bytes, size_t len) { return oid.n == len && memcmp(oid.p, bytes, len) == 0; }

const uint8_t kOidCn[] = {0x55, 0x04, 0x03};
const uint8_t kOidO[] = {0x55, 0x04, 0x0A};
const uint8_t kOidSan[] = {0x55, 0x1D, 0x11};

void setText(char* dst, const uint8_t* src, size_t len) {
  char tmp[TlsCertInfo::kMaxField * 2 + 1];
  copyText(tmp, sizeof(tmp), reinterpret_cast<const char*>(src), len);
  utf8Sanitize(tmp);
  trimSpaces(tmp);
  utf8Truncate(tmp, TlsCertInfo::kMaxField);
  strcpy(dst, tmp);
}

// Строковое значение атрибута имени: UTF8String, PrintableString, IA5String,
// T61String; BMPString (UCS-2) — только ASCII-символы.
void setNameValue(char* dst, uint8_t tag, const Der& v) {
  if (tag == 0x1E) {
    char ascii[TlsCertInfo::kMaxField + 1];
    size_t n = 0;
    for (size_t i = 0; i + 1 < v.n && n < TlsCertInfo::kMaxField; i += 2) {
      ascii[n++] = (v.p[i] == 0 && v.p[i + 1] >= 0x20 && v.p[i + 1] < 0x7F) ? char(v.p[i + 1]) : '?';
    }
    ascii[n] = 0;
    setText(dst, reinterpret_cast<const uint8_t*>(ascii), n);
    return;
  }
  if (tag == 0x0C || tag == 0x13 || tag == 0x16 || tag == 0x14) setText(dst, v.p, v.n);
}

// Name ::= SEQUENCE OF SET OF AttributeTypeAndValue: первые CN и O.
void parseName(Der name, char* cn, char* o) {
  uint8_t tag;
  Der set;
  while (readTlv(name, &tag, &set)) {
    if (tag != 0x31) continue;
    Der atv;
    while (readTlv(set, &tag, &atv)) {
      if (tag != 0x30) continue;
      Der oid, val;
      uint8_t vtag;
      if (!readTlv(atv, &tag, &oid) || tag != 0x06 || !readTlv(atv, &vtag, &val)) continue;
      if (cn && !cn[0] && oidIs(oid, kOidCn, sizeof(kOidCn))) setNameValue(cn, vtag, val);
      if (o && !o[0] && oidIs(oid, kOidO, sizeof(kOidO))) setNameValue(o, vtag, val);
    }
  }
}

bool digits(const uint8_t* p, size_t n) {
  for (size_t i = 0; i < n; i++) {
    if (p[i] < '0' || p[i] > '9') return false;
  }
  return true;
}

// UTCTime "YYMMDDhhmmssZ" или GeneralizedTime "YYYYMMDDhhmmssZ" → "YYYY-MM-DD".
void parseTime(uint8_t tag, const Der& t, char* out) {
  const uint8_t* p = t.p;
  char year[5];
  if (tag == 0x17 && t.n >= 6 && digits(p, 6)) {
    int yy = (p[0] - '0') * 10 + (p[1] - '0');
    snprintf(year, sizeof(year), "%04d", yy < 50 ? 2000 + yy : 1900 + yy);
    p += 2;
  } else if (tag == 0x18 && t.n >= 8 && digits(p, 8)) {
    memcpy(year, p, 4);
    year[4] = 0;
    p += 4;
  } else {
    return;
  }
  snprintf(out, 11, "%s-%c%c-%c%c", year, p[0], p[1], p[2], p[3]);
}

void parseSan(Der value, TlsCertInfo* out) {
  uint8_t tag;
  Der seq;
  if (!readTlv(value, &tag, &seq) || tag != 0x30) return;
  Der gn;
  while (out->san_count < TlsCertInfo::kMaxSan && readTlv(seq, &tag, &gn)) {
    char* dst = out->san[out->san_count];
    if (tag == 0x82) {  // dNSName
      setText(dst, gn.p, gn.n);
    } else if (tag == 0x87 && gn.n == 4) {  // iPAddress v4
      snprintf(dst, TlsCertInfo::kMaxField + 1, "%u.%u.%u.%u", gn.p[0], gn.p[1], gn.p[2], gn.p[3]);
    } else {
      continue;
    }
    if (dst[0]) out->san_count++;
  }
}

void parseExtensions(Der exts, TlsCertInfo* out) {
  uint8_t tag;
  Der seq;
  if (!readTlv(exts, &tag, &seq) || tag != 0x30) return;
  Der ext;
  while (readTlv(seq, &tag, &ext)) {
    if (tag != 0x30) continue;
    Der oid, v;
    if (!readTlv(ext, &tag, &oid) || tag != 0x06) continue;
    if (!readTlv(ext, &tag, &v)) continue;
    if (tag == 0x01 && !readTlv(ext, &tag, &v)) continue;  // critical
    if (tag == 0x04 && oidIs(oid, kOidSan, sizeof(kOidSan))) parseSan(v, out);
  }
}

}  // namespace

size_t buildClientHello(uint8_t* out, size_t cap, const uint8_t random[32]) {
  Writer w{out, cap};
  w.u8(0x16);  // handshake
  w.u16(0x0301);
  size_t rec_len = w.n;
  w.u16(0);
  w.u8(0x01);  // ClientHello
  size_t hs_len = w.n;
  w.u24(0);
  w.u16(0x0303);  // TLS 1.2
  for (int i = 0; i < 32; i++) w.u8(random[i]);
  w.u8(0);  // session id
  w.u16(uint16_t(sizeof(kSuites)));
  for (uint16_t s : kSuites) w.u16(s);
  w.u8(1);  // compression: null
  w.u8(0);
  size_t ext_len = w.n;
  w.u16(0);
  // supported_groups
  w.u16(0x000A);
  w.u16(uint16_t(2 + sizeof(kGroups)));
  w.u16(uint16_t(sizeof(kGroups)));
  for (uint16_t g : kGroups) w.u16(g);
  // ec_point_formats: uncompressed
  w.u16(0x000B);
  w.u16(2);
  w.u8(1);
  w.u8(0);
  // signature_algorithms
  w.u16(0x000D);
  w.u16(uint16_t(2 + sizeof(kSigAlgs)));
  w.u16(uint16_t(sizeof(kSigAlgs)));
  for (uint16_t a : kSigAlgs) w.u16(a);
  // renegotiation_info (пустой)
  w.u16(0xFF01);
  w.u16(1);
  w.u8(0);
  if (!w.ok) return 0;
  w.put16(ext_len, w.n - ext_len - 2);
  w.put24(hs_len, w.n - hs_len - 3);
  w.put16(rec_len, w.n - rec_len - 2);
  return w.n;
}

bool parseCertificate(const uint8_t* der, size_t len, TlsCertInfo* out) {
  memset(out, 0, sizeof(*out));
  Der in{der, len};
  uint8_t tag;
  Der cert, tbs;
  bool trunc = false;
  if (!readTlv(in, &tag, &cert, &trunc) || tag != 0x30) return false;
  if (!readTlv(cert, &tag, &tbs, &trunc) || tag != 0x30) return false;
  Der f;
  // [0] version (необязательно), serialNumber, signature
  if (!readTlv(tbs, &tag, &f)) return false;
  if (tag == 0xA0 && !readTlv(tbs, &tag, &f)) return false;  // теперь serial
  if (tag != 0x02) return false;
  if (!readTlv(tbs, &tag, &f) || tag != 0x30) return false;
  Der issuer, validity, subject;
  if (!readTlv(tbs, &tag, &issuer) || tag != 0x30) return false;
  parseName(issuer, out->issuer_cn, nullptr);
  if (readTlv(tbs, &tag, &validity) && tag == 0x30) {
    Der t;
    uint8_t ttag;
    if (readTlv(validity, &ttag, &t) && readTlv(validity, &ttag, &t)) parseTime(ttag, t, out->not_after);
  }
  if (readTlv(tbs, &tag, &subject) && tag == 0x30) {
    parseName(subject, out->subject_cn, out->subject_o);
    out->self_signed = issuer.n == subject.n && memcmp(issuer.p, subject.p, issuer.n) == 0;
    Der skip;
    if (readTlv(tbs, &tag, &skip)) {  // subjectPublicKeyInfo
      while (tbs.n > 0) {
        Der ext;
        bool t2 = false;
        if (!readTlv(tbs, &tag, &ext, &t2)) break;
        if (tag == 0xA3) {
          parseExtensions(ext, out);
          break;
        }
      }
    }
  }
  return !out->empty();
}

void TlsCertReader::reset(uint8_t* buf, size_t cap) {
  buf_ = buf;
  cap_ = cap;
  done_ = alert_ = server_hello_ = false;
  rec_ = Rec::Header;
  rec_hdr_len_ = 0;
  rec_type_ = 0;
  rec_left_ = 0;
  hs_ = Hs::Header;
  hs_hdr_len_ = 0;
  hs_left_ = 0;
  len_acc_ = 0;
  len_bytes_ = 0;
  cert_len_ = 0;
  cert_have_ = 0;
}

void TlsCertReader::feed(const char* data, size_t len) {
  for (size_t i = 0; i < len && !done_; i++) {
    uint8_t b = uint8_t(data[i]);
    if (rec_ == Rec::Header) {
      rec_hdr_[rec_hdr_len_++] = b;
      if (rec_hdr_len_ < sizeof(rec_hdr_)) continue;
      rec_hdr_len_ = 0;
      rec_type_ = rec_hdr_[0];
      rec_left_ = (uint32_t(rec_hdr_[3]) << 8) | rec_hdr_[4];
      if (rec_hdr_[1] != 3) {
        done_ = true;  // не TLS (например, HTTP-ответ на порту)
      } else if (rec_type_ == 21) {
        alert_ = true;
        done_ = true;
      } else if (rec_type_ != 22) {
        done_ = true;
      } else if (rec_left_ > 0) {
        rec_ = Rec::Body;
      }
      continue;
    }
    handshakeByte(b);
    if (--rec_left_ == 0) rec_ = Rec::Header;
  }
}

void TlsCertReader::handshakeByte(uint8_t b) {
  switch (hs_) {
    case Hs::Header: {
      hs_hdr_[hs_hdr_len_++] = b;
      if (hs_hdr_len_ < sizeof(hs_hdr_)) return;
      hs_hdr_len_ = 0;
      uint8_t type = hs_hdr_[0];
      hs_left_ = (uint32_t(hs_hdr_[1]) << 16) | (uint32_t(hs_hdr_[2]) << 8) | hs_hdr_[3];
      if (type == 2) server_hello_ = true;
      if (type == 14) {  // ServerHelloDone без сертификата
        done_ = true;
      } else if (type == 11) {
        len_acc_ = 0;
        len_bytes_ = 0;
        hs_ = Hs::CertListLen;
      } else if (hs_left_ > 0) {
        hs_ = Hs::Skip;
      }
      return;
    }
    case Hs::Skip:
      if (--hs_left_ == 0) hs_ = Hs::Header;
      return;
    case Hs::CertListLen:
    case Hs::CertLen:
      len_acc_ = (len_acc_ << 8) | b;
      if (++len_bytes_ < 3) return;
      len_bytes_ = 0;
      if (hs_ == Hs::CertListLen) {
        len_acc_ = 0;
        hs_ = Hs::CertLen;
        return;
      }
      cert_len_ = len_acc_;
      if (cert_len_ == 0) {
        done_ = true;
        return;
      }
      hs_ = Hs::CertBody;
      return;
    case Hs::CertBody:
      if (cert_have_ < cap_) buf_[cert_have_++] = b;
      if (cert_have_ >= cert_len_ || cert_have_ >= cap_) done_ = true;
      return;
  }
}

}  // namespace netcore
