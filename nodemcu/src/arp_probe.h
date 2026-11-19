#pragma once

#include <stdint.h>

struct netif;

// Активная отправка ARP request и перехват всех входящих ARP-кадров.
//
// Приём: линкер оборачивает etharp_input (-Wl,--wrap=etharp_input), поэтому
// каждый ARP-кадр сначала попадает в __wrap_etharp_input, где из него
// извлекается пара sender IP/MAC, а затем передаётся штатному lwIP.
// Это не зависит от размера ARP-таблицы lwIP (10 записей).
//
// lwIP и loop() на ESP8266 выполняются кооперативно, без вытеснения,
// поэтому кольцо не требует блокировок.
namespace arp {

struct Observation {
  uint32_t ip;  // порядок байт хоста
  uint8_t mac[6];
  bool reply;  // true — ARP reply, false — чужой ARP request
};

struct Stats {
  uint32_t sent;
  uint32_t send_errors;
  uint32_t rx_frames;
  uint32_t ring_drops;
};

void setCapture(bool enabled);
bool pop(Observation* out);
void resetStats();
const Stats& stats();

// ip — в порядке байт хоста. Возвращает false при ошибке отправки (ERR_MEM и т.п.).
bool sendRequest(struct netif* nif, uint32_t ip);

// ARP request адресно на известный MAC (unicast-кадр): точка доступа буферизует
// его для спящего клиента и будит его через TIM, в отличие от broadcast.
bool sendUnicastRequest(struct netif* nif, uint32_t ip, const uint8_t mac[6]);

}  // namespace arp
