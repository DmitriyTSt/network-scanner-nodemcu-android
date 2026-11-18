#pragma once

#include <stdint.h>

#include "output.h"

// Поиск Wi-Fi сетей, которые видит ESP8266 (только 2.4 ГГц).
// Асинхронный скан SDK, затем постепенная выдача событий wifi_network
// (сильнейшие сети первыми, не более kMaxNetworks), без переполнения очереди.
class WifiScan {
 public:
  enum class Status { Running, Done, Failed };
  static constexpr uint8_t kMaxNetworks = 40;

  bool start();
  Status step(Output& out, const char* id, const char** code, const char** message);
  void stop();
  uint8_t emitted() const { return next_; }

 private:
  enum class State { Idle, Scanning, Emitting };

  void prepareOrder(int16_t found);

  State state_ = State::Idle;
  uint32_t started_ms_ = 0;
  uint8_t order_[kMaxNetworks] = {};
  uint8_t ordered_ = 0;
  uint8_t next_ = 0;
};
