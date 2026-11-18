#pragma once

#include <stddef.h>
#include <stdint.h>

namespace netcore {

// Ограниченная очередь исходящих строк (байтовое кольцо).
// Обычные события могут занимать ёмкость за вычетом резерва; критичные
// (ошибки и терминальные события) могут использовать и резерв.
class EventQueue {
 public:
  static constexpr size_t kCapacity = 6144;
  static constexpr size_t kReserve = 1024;

  EventQueue();

  // Кладёт строку целиком (вместе с '\n', который добавляется здесь).
  // Возвращает false, если строка не помещается — частичной записи нет.
  bool push(const char* data, size_t len, bool critical);

  // Непрерывный участок для отправки; 0 — очередь пуста.
  size_t peek(const char** data) const;
  void consume(size_t n);

  size_t size() const { return size_; }
  size_t freeSpace(bool critical) const;
  size_t highWater() const { return high_water_; }
  void clear();

 private:
  uint8_t buf_[kCapacity];
  size_t head_;  // позиция чтения
  size_t size_;
  size_t high_water_;
};

}  // namespace netcore
