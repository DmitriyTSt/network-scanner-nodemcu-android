#pragma once

#include <stddef.h>
#include <stdint.h>

namespace netcore {

// Итог ping: счётчики и RTT в микросекундах. RTT наружу отдаётся в десятых
// долях миллисекунды (rtt_ms с точностью 0.1), округление к ближайшему.
class PingStats {
 public:
  void reset();
  void addSent() { sent_++; }
  void addReply(uint32_t rtt_us);

  uint16_t sent() const { return sent_; }
  uint16_t received() const { return received_; }
  // Целый процент потерь, округление к ближайшему; 0, если ничего не отправлено.
  uint8_t lossPercent() const;

  // RTT-статистика есть только при хотя бы одном ответе.
  bool hasRtt() const { return received_ > 0; }
  uint32_t minTenths() const;
  uint32_t avgTenths() const;
  uint32_t maxTenths() const;

 private:
  uint16_t sent_ = 0;
  uint16_t received_ = 0;
  uint32_t min_us_ = 0;
  uint32_t max_us_ = 0;
  uint64_t sum_us_ = 0;
};

// Микросекунды -> десятые доли миллисекунды с округлением к ближайшему.
uint32_t usToTenthsMs(uint32_t us);

// "8.4" из 84. Возвращает длину строки (без нуля) или 0, если буфер мал.
size_t formatTenths(uint32_t tenths, char* buf, size_t size);

}  // namespace netcore
