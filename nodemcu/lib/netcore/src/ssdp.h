#pragma once

#include <stddef.h>

// SSDP (UPnP Device Architecture 1.1): запрос M-SEARCH и разбор заголовков
// ответа / анонса NOTIFY. Тело и прочие заголовки игнорируются.
namespace netcore {
namespace ssdp {

size_t buildMSearch(char* buf, size_t cap, const char* st, unsigned mx);

struct Response {
  char location[128];
  char server[64];
  char st[64];  // ST ответа или NT анонса
  bool notify;
};

// true — это ответ 200 OK или NOTIFY с непустым LOCATION.
bool parse(const char* data, size_t len, Response* out);

}  // namespace ssdp
}  // namespace netcore
