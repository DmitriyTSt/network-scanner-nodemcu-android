#pragma once

#include <stddef.h>
#include <stdint.h>

namespace netcore {

// Копирует не больше cap-1 байт текста в dst с завершающим нулём: управляющие
// символы заменяются пробелом, обрезка не рвёт многобайтовый символ UTF-8.
// Возвращает длину результата.
size_t copyText(char* dst, size_t cap, const char* src, size_t len);

// Укорачивает строку до max байт по границе символа UTF-8.
void utf8Truncate(char* s, size_t max);

// Убирает оборванный последний символ UTF-8 (после обрезки буфером).
void utf8DropIncomplete(char* s);

// Заменяет на '?' байты, не образующие корректных последовательностей UTF-8
// (например, заголовок страницы в cp1251): JSON-строка остаётся валидным UTF-8.
void utf8Sanitize(char* s);

// Схлопывает подряд идущие пробелы в один (на месте).
void collapseSpaces(char* s);

// Убирает пробелы по краям на месте.
void trimSpaces(char* s);

// Регистронезависимое сравнение ASCII-строк.
bool equalsIgnoreCase(const char* a, const char* b);
bool startsWithIgnoreCase(const char* s, const char* prefix);

// FNV-1a; seed позволяет продолжать хэш по нескольким фрагментам.
uint32_t fnv1a(const void* data, size_t len, uint32_t seed = 2166136261u);
uint32_t fnv1aStr(const char* s, uint32_t seed = 2166136261u);

// Ограниченное множество 32-битных хэшей для подавления повторных наблюдений.
class HashSet {
 public:
  static constexpr uint16_t kCapacity = 192;

  void clear() { count_ = 0; }
  // true — значение новое (или множество переполнено: повтор лучше, чем потеря).
  bool insert(uint32_t h);
  bool contains(uint32_t h) const;
  uint16_t size() const { return count_; }

 private:
  uint32_t items_[kCapacity];
  uint16_t count_ = 0;
};

}  // namespace netcore
