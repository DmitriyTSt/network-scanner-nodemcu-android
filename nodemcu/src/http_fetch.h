#pragma once

#include <ESP8266WiFi.h>
#include <stddef.h>
#include <stdint.h>

#include "stream_sink.h"

// Один ограниченный HTTP/1.0-запрос (или произвольные байты, например TLS
// ClientHello) к узлу локальной сети: ответ не хранится, а сразу подаётся в sink. Подключение блокирующее, но с коротким
// таймаутом; чтение — порциями на каждом шаге loop(). Пределы: время, байты.
class HttpFetch {
 public:
  enum class Status { Running, Done, Failed };

  // body = nullptr — GET, иначе POST с указанным content_type.
  bool start(uint32_t ip, uint16_t port, const char* path, const char* body, const char* content_type,
             const char* extra_header, netcore::StreamSink* sink);
  // Отправляет data как есть и читает ответ в sink.
  bool startRaw(uint32_t ip, uint16_t port, const uint8_t* data, size_t len, netcore::StreamSink* sink);
  Status step();
  void stop();
  size_t bytes() const { return bytes_; }
  bool active() const { return active_; }

 private:
  bool connect(uint32_t ip, uint16_t port, netcore::StreamSink* sink);

  WiFiClient client_;
  netcore::StreamSink* sink_ = nullptr;
  uint32_t started_ms_ = 0;
  size_t bytes_ = 0;
  bool active_ = false;
};
