#include "output.h"

#include <Arduino.h>

#include "config.h"

bool Output::event(const char* name, const char* id, JsonVariantConst data, bool critical) {
  JsonDocument doc;
  doc["v"] = cfg::kProtocolVersion;
  doc["type"] = "event";
  doc["name"] = name;
  if (id && *id) doc["id"] = id;
  if (data.isNull()) {
    doc["data"].to<JsonObject>();
  } else {
    doc["data"] = data;
  }
  size_t n = serializeJson(doc, buf_, sizeof(buf_));
  if (n == 0 || n >= sizeof(buf_) - 1) return false;
  if (!queue_.push(buf_, n, critical)) return false;
  last_push_ms_ = millis();
  return true;
}

bool Output::error(const char* id, const char* code, const char* message, bool retryable) {
  JsonDocument data;
  data["code"] = code;
  data["message"] = message;
  data["retryable"] = retryable;
  return event("error", id, data.as<JsonVariantConst>(), true);
}

void Output::pump() {
  const char* p;
  size_t n;
  while ((n = queue_.peek(&p)) > 0) {
    int avail = Serial.availableForWrite();
    if (avail <= 0) break;
    size_t chunk = n < size_t(avail) ? n : size_t(avail);
    size_t w = Serial.write(reinterpret_cast<const uint8_t*>(p), chunk);
    if (w == 0) break;
    queue_.consume(w);
  }
}
