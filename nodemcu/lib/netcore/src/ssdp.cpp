#include "ssdp.h"

#include <stdio.h>
#include <string.h>

#include "text.h"

namespace netcore {
namespace ssdp {

size_t buildMSearch(char* buf, size_t cap, const char* st, unsigned mx) {
  int n = snprintf(buf, cap,
                   "M-SEARCH * HTTP/1.1\r\n"
                   "HOST: 239.255.255.250:1900\r\n"
                   "MAN: \"ssdp:discover\"\r\n"
                   "MX: %u\r\n"
                   "ST: %s\r\n"
                   "\r\n",
                   mx, st);
  if (n < 0 || size_t(n) >= cap) return 0;
  return size_t(n);
}

namespace {

// Значение заголовка name (без двоеточия) в строке line длины n, иначе false.
bool header(const char* line, size_t n, const char* name, char* out, size_t cap) {
  size_t k = strlen(name);
  if (n <= k || line[k] != ':') return false;
  for (size_t i = 0; i < k; i++) {
    char a = line[i];
    char b = name[i];
    if (a >= 'a' && a <= 'z') a = char(a - 'a' + 'A');
    if (a != b) return false;
  }
  copyText(out, cap, line + k + 1, n - k - 1);
  trimSpaces(out);
  return true;
}

}  // namespace

bool parse(const char* data, size_t len, Response* out) {
  out->location[0] = 0;
  out->server[0] = 0;
  out->st[0] = 0;
  out->notify = false;
  size_t pos = 0;
  bool first = true;
  while (pos < len) {
    const char* line = data + pos;
    size_t n = 0;
    while (pos + n < len && line[n] != '\n') n++;
    size_t next = pos + n + 1;
    if (n > 0 && line[n - 1] == '\r') n--;
    if (first) {
      first = false;
      if (n >= 12 && strncmp(line, "HTTP/1.", 7) == 0 && strncmp(line + 8, " 200", 4) == 0) {
        // ответ на M-SEARCH
      } else if (n >= 6 && strncmp(line, "NOTIFY", 6) == 0) {
        out->notify = true;
      } else {
        return false;
      }
    } else if (n == 0) {
      break;  // конец заголовков
    } else {
      if (!header(line, n, "LOCATION", out->location, sizeof(out->location)) &&
          !header(line, n, "SERVER", out->server, sizeof(out->server)) &&
          !header(line, n, "ST", out->st, sizeof(out->st))) {
        header(line, n, "NT", out->st, sizeof(out->st));
      }
    }
    pos = next;
  }
  return out->location[0] != 0;
}

}  // namespace ssdp
}  // namespace netcore
