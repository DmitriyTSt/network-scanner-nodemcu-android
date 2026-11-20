#pragma once

#include <stddef.h>
#include <stdint.h>

namespace netcore {

// Набор «популярные порты» и предположения о сервисе по номеру порта.
// Таблица лежит во flash (PROGMEM на ESP8266), отсортирована по номеру порта.
// Android держит зеркало набора (data/PopularPorts.kt) и сверяет его с этим
// файлом unit-тестом: менять список нужно в обоих местах, увеличивая версию.
constexpr uint8_t kPopularPortsVersion = 1;

// Какую безопасную пробу сервиса делать на открытом порту.
enum PortProbe : uint8_t { kProbeNone = 0, kProbeHttp = 1, kProbeTls = 2 };

struct PortEntry {
  uint16_t port;
  uint8_t probe;      // PortProbe
  char guess[19];     // service_guess, ASCII
};

uint16_t popularPortCount();
// i < popularPortCount(); копия записи из flash.
PortEntry popularPortAt(uint16_t i);
// Поиск по номеру порта; false — порта нет в таблице.
bool findPort(uint16_t port, PortEntry* out);

// Последовательность портов операции без хранения списка в RAM.
class PortIter {
 public:
  void popular();
  void range(uint16_t from, uint16_t to);

  uint32_t total() const { return total_; }
  uint32_t issued() const { return issued_; }
  bool done() const { return issued_ >= total_; }
  // Текущий порт (не продвигает курсор); false — порты закончились.
  bool peek(uint16_t* port) const;
  void advance();

 private:
  bool popular_ = false;
  uint16_t from_ = 0;
  uint32_t total_ = 0;
  uint32_t issued_ = 0;
};

}  // namespace netcore
