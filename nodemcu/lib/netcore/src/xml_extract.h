#pragma once

#include <stddef.h>
#include <stdint.h>

#include "stream_sink.h"

namespace netcore {

// Потоковое извлечение текста заданных элементов XML без построения дерева:
// документ подаётся кусками любого размера (UDP-пакет, порции HTTP-ответа),
// память фиксирована. Имена сравниваются без namespace-префикса и без учёта
// регистра; берётся первое непустое вхождение каждого элемента; пробелы
// схлопываются, базовые сущности (&amp; &lt; &gt; &quot; &apos; &#N; &#xN;)
// раскрываются. Комментарии, CDATA и инструкции пропускаются.
class XmlExtractor : public StreamSink {
 public:
  static constexpr uint8_t kMaxTags = 8;
  static constexpr size_t kMaxValue = 192;  // XAddrs может содержать IPv6 и IPv4 адреса

  // tags должны жить, пока используется экстрактор.
  void reset(const char* const* tags, uint8_t count);
  void feed(const char* data, size_t len) override;

  bool has(uint8_t i) const { return i < count_ && found_[i]; }
  const char* value(uint8_t i) const { return has(i) ? values_[i] : ""; }
  bool complete() const override;

 private:
  enum class State : uint8_t { Text, Lt, Name, Attrs, Skip, Capture };

  void put(char c);
  void tagEnd(bool self_closing);
  void finishCapture();
  void flushEntity();

  const char* const* tags_ = nullptr;
  uint8_t count_ = 0;
  State state_ = State::Text;
  char name_[32];
  uint8_t name_len_ = 0;
  bool closing_ = false;
  char quote_ = 0;
  char prev_ = 0;
  int8_t capture_ = -1;
  bool space_pending_ = false;
  char entity_[10];
  uint8_t entity_len_ = 0;
  bool in_entity_ = false;
  char values_[kMaxTags][kMaxValue + 1];
  uint16_t lens_[kMaxTags];
  bool found_[kMaxTags];
};

}  // namespace netcore
