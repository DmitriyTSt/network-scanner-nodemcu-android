#pragma once

#include <stddef.h>
#include <stdint.h>

#include "stream_sink.h"

namespace netcore {

// Публичные поля сертификата TLS-сервера без криптографии: плата отправляет
// ClientHello TLS 1.2 (без SNI) и читает открытые записи Handshake до первого
// сертификата из Certificate. Сервер, поддерживающий только TLS 1.3, отвечает
// alert — тогда полей нет (в TLS 1.3 сертификат передаётся зашифрованным).

constexpr size_t kClientHelloMax = 256;

// random — 32 байта. Возвращает длину записи или 0, если не хватает cap.
size_t buildClientHello(uint8_t* out, size_t cap, const uint8_t random[32]);

struct TlsCertInfo {
  static constexpr size_t kMaxField = 64;
  static constexpr uint8_t kMaxSan = 4;

  char subject_cn[kMaxField + 1];
  char subject_o[kMaxField + 1];
  char issuer_cn[kMaxField + 1];
  char not_after[11];  // YYYY-MM-DD
  char san[kMaxSan][kMaxField + 1];
  uint8_t san_count;
  bool self_signed;

  bool empty() const { return !subject_cn[0] && !subject_o[0] && !issuer_cn[0] && san_count == 0; }
};

// Разбор DER X.509 (в том числе обрезанного буфером: берутся поля, что успели).
bool parseCertificate(const uint8_t* der, size_t len, TlsCertInfo* out);

class TlsCertReader : public StreamSink {
 public:
  // buf — буфер под первый сертификат (вызывающий выделяет на время пробы).
  void reset(uint8_t* buf, size_t cap);
  void feed(const char* data, size_t len) override;
  bool complete() const override { return done_; }

  bool alert() const { return alert_; }
  bool sawServerHello() const { return server_hello_; }
  size_t certLength() const { return cert_have_; }
  bool parse(TlsCertInfo* out) const { return cert_have_ > 0 && parseCertificate(buf_, cert_have_, out); }

 private:
  enum class Rec : uint8_t { Header, Body };
  enum class Hs : uint8_t { Header, Skip, CertListLen, CertLen, CertBody };

  void handshakeByte(uint8_t b);

  uint8_t* buf_ = nullptr;
  size_t cap_ = 0;
  bool done_ = false;
  bool alert_ = false;
  bool server_hello_ = false;

  Rec rec_ = Rec::Header;
  uint8_t rec_hdr_[5];
  uint8_t rec_hdr_len_ = 0;
  uint8_t rec_type_ = 0;
  uint32_t rec_left_ = 0;

  Hs hs_ = Hs::Header;
  uint8_t hs_hdr_[4];
  uint8_t hs_hdr_len_ = 0;
  uint32_t hs_left_ = 0;
  uint32_t len_acc_ = 0;
  uint8_t len_bytes_ = 0;
  uint32_t cert_len_ = 0;
  size_t cert_have_ = 0;
};

}  // namespace netcore
