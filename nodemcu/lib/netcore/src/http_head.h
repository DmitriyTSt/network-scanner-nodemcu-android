#pragma once

#include <stddef.h>
#include <stdint.h>

#include "stream_sink.h"

namespace netcore {

// Потоковый разбор ответа на `GET / HTTP/1.0`: код статуса, заголовки Server,
// Location, realm из WWW-Authenticate и <title> из начала тела. Ответ не
// хранится; строки нормализуются (UTF-8, без управляющих символов, ≤ 64 байт).
class HttpHead : public StreamSink {
 public:
  static constexpr size_t kMaxField = 64;
  static constexpr size_t kMaxBodyScan = 6144;  // сколько тела просматривать в поисках <title>

  void reset();
  void feed(const char* data, size_t len) override;
  bool complete() const override { return state_ == State::Done; }
  // Ответ оборвался: дописать то, что успели собрать.
  void finish();

  bool isHttp() const { return status_ > 0; }
  int status() const { return status_; }
  const char* server() const { return server_; }
  const char* location() const { return location_; }
  const char* realm() const { return realm_; }
  const char* title() const { return title_; }

 private:
  enum class State : uint8_t { StatusLine, Headers, Body, TitleTag, Title, Done };

  void putLine(char c);
  void endLine();
  void header(const char* name, const char* value);
  void bodyByte(char c);
  void endTitle();

  State state_ = State::StatusLine;
  char line_[192];
  size_t line_len_ = 0;
  int status_ = 0;
  char server_[kMaxField + 1];
  char location_[kMaxField + 1];
  char realm_[kMaxField + 1];
  char title_[kMaxField + 1];
  char raw_title_[160];
  size_t raw_len_ = 0;
  size_t body_bytes_ = 0;
  uint8_t match_ = 0;  // совпавшая часть "<title"
};

// Раскрывает базовые HTML-сущности на месте: &amp; &lt; &gt; &quot; &apos; &#39; &#N; &#xN; (только ASCII).
void decodeHtmlEntities(char* s);

}  // namespace netcore
