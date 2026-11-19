#pragma once

#include <ESP8266WiFi.h>
#include <stddef.h>
#include <stdint.h>

#include "xml_extract.h"

// Один ограниченный HTTP/1.0-запрос к узлу локальной сети: ответ не хранится,
// а сразу подаётся в XmlExtractor. Подключение блокирующее, но с коротким
// таймаутом; чтение — порциями на каждом шаге loop(). Пределы: время, байты.
class HttpFetch {
 public:
  enum class Status { Running, Done, Failed };

  // body = nullptr — GET, иначе POST с указанным content_type.
  bool start(uint32_t ip, uint16_t port, const char* path, const char* body, const char* content_type,
             const char* extra_header, netcore::XmlExtractor* sink);
  Status step();
  void stop();
  size_t bytes() const { return bytes_; }
  bool active() const { return active_; }

 private:
  WiFiClient client_;
  netcore::XmlExtractor* sink_ = nullptr;
  uint32_t started_ms_ = 0;
  size_t bytes_ = 0;
  bool active_ = false;
};
