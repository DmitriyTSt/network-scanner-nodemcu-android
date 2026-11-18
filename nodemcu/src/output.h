#pragma once

#include <ArduinoJson.h>

#include "event_queue.h"

// Сериализация событий протокола в ограниченную очередь и неблокирующая
// выдача в UART. Ничего, кроме JSON Lines, в Serial не пишется.
class Output {
 public:
  // data может быть null — тогда отправляется пустой объект.
  bool event(const char* name, const char* id, JsonVariantConst data, bool critical);
  bool error(const char* id, const char* code, const char* message, bool retryable);

  void pump();
  void clear() { queue_.clear(); }
  size_t highWater() const { return queue_.highWater(); }
  uint32_t lastPushMs() const { return last_push_ms_; }
  // Свободное место для обычных (некритичных) событий.
  size_t freeSpace() const { return queue_.freeSpace(false); }

 private:
  netcore::EventQueue queue_;
  char buf_[1024];
  uint32_t last_push_ms_ = 0;
};
