#include "url.h"

#include <string.h>

#include "subnet.h"
#include "text.h"

namespace netcore {

bool parseHttpUrl(const char* url, uint32_t* ip, uint16_t* port, const char** path) {
  if (url == nullptr || !startsWithIgnoreCase(url, "http://")) return false;
  const char* host = url + 7;
  size_t n = 0;
  while (host[n] && host[n] != ':' && host[n] != '/') n++;
  if (n == 0 || n > 15) return false;
  char buf[16];
  memcpy(buf, host, n);
  buf[n] = 0;
  if (!parseIpv4(buf, ip)) return false;
  const char* p = host + n;
  *port = 80;
  if (*p == ':') {
    p++;
    uint32_t v = 0;
    int digits = 0;
    while (*p >= '0' && *p <= '9') {
      v = v * 10 + uint32_t(*p - '0');
      if (++digits > 5) return false;
      p++;
    }
    if (digits == 0 || v == 0 || v > 65535) return false;
    *port = uint16_t(v);
  }
  if (*p == 0) {
    *path = "/";
  } else if (*p == '/') {
    *path = p;
  } else {
    return false;
  }
  return true;
}

}  // namespace netcore
