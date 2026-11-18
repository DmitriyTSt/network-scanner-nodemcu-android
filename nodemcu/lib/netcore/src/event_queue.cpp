#include "event_queue.h"

#include <string.h>

namespace netcore {

EventQueue::EventQueue() : head_(0), size_(0), high_water_(0) {}

void EventQueue::clear() {
  head_ = 0;
  size_ = 0;
}

size_t EventQueue::freeSpace(bool critical) const {
  size_t free_total = kCapacity - size_;
  if (critical) return free_total;
  return free_total > kReserve ? free_total - kReserve : 0;
}

bool EventQueue::push(const char* data, size_t len, bool critical) {
  size_t need = len + 1;
  if (need > freeSpace(critical)) return false;
  size_t tail = (head_ + size_) % kCapacity;
  for (size_t i = 0; i < need; i++) {
    buf_[tail] = (i < len) ? static_cast<uint8_t>(data[i]) : static_cast<uint8_t>('\n');
    tail = (tail + 1) % kCapacity;
  }
  size_ += need;
  if (size_ > high_water_) high_water_ = size_;
  return true;
}

size_t EventQueue::peek(const char** data) const {
  if (size_ == 0) return 0;
  *data = reinterpret_cast<const char*>(buf_ + head_);
  size_t contiguous = kCapacity - head_;
  return contiguous < size_ ? contiguous : size_;
}

void EventQueue::consume(size_t n) {
  if (n > size_) n = size_;
  head_ = (head_ + n) % kCapacity;
  size_ -= n;
  if (size_ == 0) head_ = 0;
}

}  // namespace netcore
