#include "line_reader.h"

#include <string.h>

namespace netcore {

LineReader::LineReader() : len_(0), discarding_(false), ready_(false) { buf_[0] = 0; }

void LineReader::clear() {
  memset(buf_, 0, sizeof(buf_));
  len_ = 0;
  ready_ = false;
}

LineReader::Result LineReader::feed(char c) {
  if (ready_) {
    // Предыдущая строка уже отдана — затираем её перед приёмом новой.
    clear();
  }
  if (c == '\n') {
    if (discarding_) {
      discarding_ = false;
      len_ = 0;
      return Result::Overflow;
    }
    if (len_ > 0 && buf_[len_ - 1] == '\r') {
      len_--;
    }
    if (len_ == 0) {
      return Result::None;
    }
    buf_[len_] = 0;
    ready_ = true;
    return Result::Line;
  }
  if (discarding_) {
    return Result::None;
  }
  if (len_ >= kMaxLine) {
    discarding_ = true;
    memset(buf_, 0, sizeof(buf_));
    len_ = 0;
    return Result::None;
  }
  buf_[len_++] = c;
  return Result::None;
}

}  // namespace netcore
