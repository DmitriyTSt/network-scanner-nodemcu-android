#include "http_fetch.h"

#include "config.h"

bool HttpFetch::connect(uint32_t ip, uint16_t port, netcore::StreamSink* sink) {
  stop();
  sink_ = sink;
  bytes_ = 0;
  started_ms_ = millis();
  client_.setTimeout(cfg::kHttpConnectMs);
  IPAddress addr(uint8_t(ip >> 24), uint8_t(ip >> 16), uint8_t(ip >> 8), uint8_t(ip));
  if (!client_.connect(addr, port)) {
    client_.stop();
    return false;
  }
  client_.setNoDelay(true);
  return true;
}

bool HttpFetch::startRaw(uint32_t ip, uint16_t port, const uint8_t* data, size_t len, netcore::StreamSink* sink) {
  if (!connect(ip, port, sink)) return false;
  client_.write(data, len);
  active_ = true;
  return true;
}

bool HttpFetch::start(uint32_t ip, uint16_t port, const char* path, const char* body, const char* content_type,
                      const char* extra_header, netcore::StreamSink* sink) {
  if (!connect(ip, port, sink)) return false;
  char host[24];
  snprintf(host, sizeof(host), "%u.%u.%u.%u:%u", unsigned(ip >> 24), unsigned((ip >> 16) & 0xFF),
           unsigned((ip >> 8) & 0xFF), unsigned(ip & 0xFF), unsigned(port));
  // HTTP/1.0: без chunked-кодирования, соединение закрывается сервером.
  client_.print(body ? F("POST ") : F("GET "));
  client_.print(path);
  client_.print(F(" HTTP/1.0\r\nHost: "));
  client_.print(host);
  client_.print(F("\r\nUser-Agent: nodemcu-netscanner\r\nAccept: */*\r\nConnection: close\r\n"));
  if (extra_header) client_.print(extra_header);
  if (body) {
    client_.print(F("Content-Type: "));
    client_.print(content_type);
    client_.print(F("\r\nContent-Length: "));
    client_.print(unsigned(strlen(body)));
    client_.print(F("\r\n\r\n"));
    client_.print(body);
  } else {
    client_.print(F("\r\n"));
  }
  active_ = true;
  return true;
}

HttpFetch::Status HttpFetch::step() {
  if (!active_) return Status::Failed;
  char buf[256];
  int budget = 8;  // не больше 2 КБ за шаг loop()
  while (budget-- > 0) {
    int avail = client_.available();
    if (avail <= 0) break;
    int n = client_.read(reinterpret_cast<uint8_t*>(buf), avail < int(sizeof(buf)) ? avail : int(sizeof(buf)));
    if (n <= 0) break;
    bytes_ += size_t(n);
    sink_->feed(buf, size_t(n));
    if (sink_->complete() || bytes_ >= cfg::kHttpMaxBytes) {
      stop();
      return Status::Done;
    }
  }
  if (!client_.connected() && client_.available() <= 0) {
    stop();
    return bytes_ > 0 ? Status::Done : Status::Failed;
  }
  if (millis() - started_ms_ > cfg::kHttpTotalMs) {
    stop();
    return bytes_ > 0 ? Status::Done : Status::Failed;
  }
  return Status::Running;
}

void HttpFetch::stop() {
  if (active_) client_.stop();
  active_ = false;
}
