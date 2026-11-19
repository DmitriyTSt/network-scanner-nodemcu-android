#pragma once

#include <stddef.h>
#include <stdint.h>

// Сборка запросов и разбор ответов DNS / mDNS (RFC 1035, RFC 6762/6763) без
// выделения памяти: имена с поддержкой сжатия, записи A, PTR, SRV, TXT.
// Любой выход за границы или цикл указателей прекращает разбор пакета.
namespace netcore {
namespace dns {

constexpr uint16_t kTypeA = 1;
constexpr uint16_t kTypePtr = 12;
constexpr uint16_t kTypeTxt = 16;
constexpr uint16_t kTypeSrv = 33;
constexpr uint16_t kTypeAny = 255;
constexpr size_t kMaxName = 128;

// "4.3.2.1.in-addr.arpa" для 1.2.3.4 (ip в порядке байт хоста).
size_t reverseName(uint32_t ip, char* out, size_t cap);

class QueryBuilder {
 public:
  QueryBuilder(uint8_t* buf, size_t cap, uint16_t id, bool recursion_desired);
  // unicast_response — бит QU (mDNS): просим ответить на адрес отправителя.
  bool add(const char* name, uint16_t type, bool unicast_response);
  // 0, если какой-то вопрос не поместился.
  size_t length() const { return failed_ ? 0 : len_; }

 private:
  uint8_t* buf_;
  size_t cap_;
  size_t len_;
  uint16_t count_ = 0;
  bool failed_ = false;
};

// Имя в виде "a.b.c" (обрезается до kMaxName-1 байт). first_label_len — длина
// первой метки в text: имя экземпляра сервиса может само содержать точки.
struct Name {
  char text[kMaxName];
  uint16_t first_label_len;
  bool truncated;
};

struct Record {
  Name name;
  uint16_t type;
  uint32_t ttl;
  uint32_t a;     // kTypeA, порядок байт хоста
  Name target;    // kTypePtr / kTypeSrv
  uint16_t port;  // kTypeSrv
  const uint8_t* rdata;
  uint16_t rdlen;
};

class Reader {
 public:
  // false — заголовок или вопросы не разбираются.
  bool begin(const uint8_t* msg, size_t len);
  uint16_t id() const { return id_; }
  bool response() const { return (flags_ & 0x8000) != 0; }
  uint8_t rcode() const { return uint8_t(flags_ & 0x000F); }
  // Записи answer + authority + additional по порядку; false — конец или ошибка.
  bool next(Record* r);

 private:
  const uint8_t* msg_ = nullptr;
  size_t len_ = 0;
  size_t pos_ = 0;
  uint16_t id_ = 0;
  uint16_t flags_ = 0;
  uint16_t remaining_ = 0;
};

// Читает имя начиная с pos; возвращает позицию сразу после имени в исходном
// потоке или 0 при ошибке.
size_t readName(const uint8_t* msg, size_t len, size_t pos, Name* out);

// Следующая строка TXT ("key=value"); pos — курсор, начиная с 0.
bool txtNext(const uint8_t* rdata, uint16_t rdlen, uint16_t* pos, const char** s, uint8_t* n);

}  // namespace dns
}  // namespace netcore
