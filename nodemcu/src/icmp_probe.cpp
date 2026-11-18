#include "icmp_probe.h"

#include <Arduino.h>
#include <string.h>

extern "C" {
#include <lwip/def.h>
#include <lwip/inet_chksum.h>
#include <lwip/ip_addr.h>
#include <lwip/pbuf.h>
#include <lwip/prot/icmp.h>
#include <lwip/prot/ip4.h>
#include <lwip/raw.h>
}

#include "config.h"

namespace icmp {
namespace {

constexpr uint8_t kRingSize = 16;
constexpr size_t kPayload = 16;
Reply ring[kRingSize];
volatile uint8_t head = 0;
volatile uint8_t tail = 0;
raw_pcb* pcb = nullptr;

u8_t onRecv(void*, raw_pcb*, pbuf* p, const ip_addr_t* addr) {
  uint8_t buf[20 + 8];
  if (pbuf_copy_partial(p, buf, 20, 0) != 20) return 0;
  size_t hl = size_t(buf[0] & 0x0F) * 4;
  if (hl < 20 || hl > 60) return 0;
  uint8_t icmp_hdr[8];
  if (pbuf_copy_partial(p, icmp_hdr, 8, hl) != 8) return 0;
  uint16_t id = (uint16_t(icmp_hdr[4]) << 8) | icmp_hdr[5];
  if (icmp_hdr[0] != ICMP_ER || id != cfg::kIcmpId) return 0;  // не наш ответ — пусть обработает lwIP
  uint8_t next = uint8_t((head + 1) % kRingSize);
  if (next != tail) {
    Reply& r = ring[head];
    r.ip = lwip_ntohl(ip_2_ip4(addr)->addr);
    r.seq = (uint16_t(icmp_hdr[6]) << 8) | icmp_hdr[7];
    r.at_us = micros();
    head = next;
  }
  pbuf_free(p);
  return 1;
}

}  // namespace

bool begin() {
  if (pcb) return true;
  pcb = raw_new(IP_PROTO_ICMP);
  if (!pcb) return false;
  raw_recv(pcb, onRecv, nullptr);
  raw_bind(pcb, IP_ADDR_ANY);
  head = tail = 0;
  return true;
}

void end() {
  if (pcb) {
    raw_remove(pcb);
    pcb = nullptr;
  }
  head = tail = 0;
}

bool send(uint32_t ip, uint16_t seq) {
  if (!pcb) return false;
  const size_t len = sizeof(icmp_echo_hdr) + kPayload;
  pbuf* p = pbuf_alloc(PBUF_IP, len, PBUF_RAM);
  if (!p) return false;
  auto* h = static_cast<icmp_echo_hdr*>(p->payload);
  ICMPH_TYPE_SET(h, ICMP_ECHO);
  ICMPH_CODE_SET(h, 0);
  h->id = lwip_htons(cfg::kIcmpId);
  h->seqno = lwip_htons(seq);
  h->chksum = 0;
  uint8_t* payload = reinterpret_cast<uint8_t*>(h) + sizeof(icmp_echo_hdr);
  for (size_t i = 0; i < kPayload; i++) payload[i] = uint8_t('a' + i);
  h->chksum = inet_chksum(h, len);
  ip_addr_t dst;
  ip_addr_set_ip4_u32(&dst, lwip_htonl(ip));
  err_t err = raw_sendto(pcb, p, &dst);
  pbuf_free(p);
  return err == ERR_OK;
}

bool pop(Reply* out) {
  if (tail == head) return false;
  *out = ring[tail];
  tail = uint8_t((tail + 1) % kRingSize);
  return true;
}

}  // namespace icmp
