#pragma once

#include <stddef.h>

namespace netcore {

// Накопление JSON Lines из UART: строки до kMaxLine байт, разделитель '\n',
// '\r' перед разделителем игнорируется, пустые строки пропускаются.
// Переполненная строка отбрасывается до следующего '\n', после чего
// возвращается Overflow (один раз на строку).
class LineReader {
 public:
  static constexpr size_t kMaxLine = 4096;

  enum class Result { None, Line, Overflow };

  LineReader();

  Result feed(char c);

  // Валидно после Result::Line до следующего feed()/clear().
  // Буфер изменяемый: парсер может использовать его на месте.
  char* line() { return buf_; }
  size_t length() const { return len_; }

  // Затирает содержимое буфера (в строке мог быть пароль).
  void clear();

 private:
  char buf_[kMaxLine + 1];
  size_t len_;
  bool discarding_;
  bool ready_;
};

}  // namespace netcore
