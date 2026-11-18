#include "ping_stats.h"

#include <stdio.h>

namespace netcore {

void PingStats::reset() {
  sent_ = received_ = 0;
  min_us_ = max_us_ = 0;
  sum_us_ = 0;
}

void PingStats::addReply(uint32_t rtt_us) {
  if (received_ == 0 || rtt_us < min_us_) min_us_ = rtt_us;
  if (received_ == 0 || rtt_us > max_us_) max_us_ = rtt_us;
  sum_us_ += rtt_us;
  received_++;
}

uint8_t PingStats::lossPercent() const {
  if (sent_ == 0 || received_ >= sent_) return 0;
  uint32_t lost = uint32_t(sent_ - received_);
  return uint8_t((lost * 200u + sent_) / (2u * sent_));
}

uint32_t PingStats::minTenths() const { return received_ ? usToTenthsMs(min_us_) : 0; }

uint32_t PingStats::maxTenths() const { return received_ ? usToTenthsMs(max_us_) : 0; }

uint32_t PingStats::avgTenths() const {
  if (!received_) return 0;
  // Среднее в микросекундах с округлением, затем в десятые доли миллисекунды.
  uint64_t avg = (sum_us_ + received_ / 2) / received_;
  return usToTenthsMs(uint32_t(avg));
}

uint32_t usToTenthsMs(uint32_t us) { return uint32_t((uint64_t(us) + 50) / 100); }

size_t formatTenths(uint32_t tenths, char* buf, size_t size) {
  int n = snprintf(buf, size, "%lu.%lu", static_cast<unsigned long>(tenths / 10),
                   static_cast<unsigned long>(tenths % 10));
  if (n <= 0 || size_t(n) >= size) {
    if (size) buf[0] = 0;
    return 0;
  }
  return size_t(n);
}

}  // namespace netcore
