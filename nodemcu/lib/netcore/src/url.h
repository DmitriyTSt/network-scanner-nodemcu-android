#pragma once

#include <stdint.h>

namespace netcore {

// "http://a.b.c.d[:port][/path]" — только IPv4-литерал. path указывает внутрь url
// (или на "/"). ip — в порядке байт хоста.
bool parseHttpUrl(const char* url, uint32_t* ip, uint16_t* port, const char** path);

}  // namespace netcore
