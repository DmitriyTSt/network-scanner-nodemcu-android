#pragma once

#include <stdint.h>

// Неблокирующий ICMP echo через raw pcb lwIP.
namespace icmp {

struct Reply {
  uint32_t ip;  // порядок байт хоста
  uint16_t seq;
  uint32_t at_us;  // micros() момента приёма
};

bool begin();  // создаёт raw pcb (идемпотентно)
void end();
bool send(uint32_t ip, uint16_t seq);
bool pop(Reply* out);

}  // namespace icmp
