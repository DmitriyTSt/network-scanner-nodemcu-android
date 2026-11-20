#pragma once

#include <stddef.h>

namespace netcore {

// Потребитель потока байтов ответа (HTTP-тело, TLS-записи): данные подаются
// кусками любого размера, память фиксирована. complete() — дальше читать не нужно.
class StreamSink {
 public:
  virtual ~StreamSink() = default;
  virtual void feed(const char* data, size_t len) = 0;
  virtual bool complete() const = 0;
};

}  // namespace netcore
