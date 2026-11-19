#include "arp_probe.h"

#include <string.h>

extern "C" {
#include <lwip/def.h>
#include <lwip/etharp.h>
#include <lwip/netif.h>
#include <lwip/pbuf.h>
#include <lwip/prot/etharp.h>
#include <lwip/prot/ethernet.h>
#include <netif/ethernet.h>
}

#include "subnet.h"

namespace arp {
namespace {

constexpr uint8_t kRingSize = 64;
Observation ring[kRingSize];
volatile uint8_t ring_head = 0;  // запись (lwIP)
volatile uint8_t ring_tail = 0;  // чтение (loop)
volatile bool capture = false;
Stats st = {};

void record(const uint8_t* frame) {
  // frame — ARP-заголовок (28 байт): htype(2) ptype(2) hlen(1) plen(1) op(2)
  // sha(6) spa(4) tha(6) tpa(4)
  uint16_t htype = (uint16_t(frame[0]) << 8) | frame[1];
  uint16_t ptype = (uint16_t(frame[2]) << 8) | frame[3];
  uint16_t op = (uint16_t(frame[6]) << 8) | frame[7];
  if (htype != 1 || ptype != 0x0800 || frame[4] != 6 || frame[5] != 4) return;
  if (op != 1 && op != 2) return;
  uint32_t sip = netcore::ipFromBytes(frame + 14);
  if (sip == 0) return;  // ARP probe (RFC 5227)
  uint8_t next = uint8_t((ring_head + 1) % kRingSize);
  if (next == ring_tail) {
    st.ring_drops++;
    return;
  }
  Observation& o = ring[ring_head];
  o.ip = sip;
  memcpy(o.mac, frame + 8, 6);
  o.reply = (op == 2);
  ring_head = next;
}

}  // namespace

void setCapture(bool enabled) {
  capture = enabled;
  if (!enabled) ring_tail = ring_head;
}

bool pop(Observation* out) {
  if (ring_tail == ring_head) return false;
  *out = ring[ring_tail];
  ring_tail = uint8_t((ring_tail + 1) % kRingSize);
  return true;
}

void resetStats() { st = Stats{}; }
const Stats& stats() { return st; }

bool sendRequest(struct netif* nif, uint32_t ip) {
  ip4_addr_t addr;
  addr.addr = lwip_htonl(ip);
  err_t err = etharp_request(nif, &addr);
  if (err == ERR_OK) {
    st.sent++;
    return true;
  }
  st.send_errors++;
  return false;
}

bool sendUnicastRequest(struct netif* nif, uint32_t ip, const uint8_t mac[6]) {
  pbuf* p = pbuf_alloc(PBUF_LINK, SIZEOF_ETHARP_HDR, PBUF_RAM);
  if (p == nullptr) {
    st.send_errors++;
    return false;
  }
  uint8_t* h = static_cast<uint8_t*>(p->payload);
  h[0] = 0x00;
  h[1] = 0x01;  // Ethernet
  h[2] = 0x08;
  h[3] = 0x00;  // IPv4
  h[4] = 6;
  h[5] = 4;
  h[6] = 0x00;
  h[7] = 0x01;  // request
  memcpy(h + 8, nif->hwaddr, 6);
  uint32_t self = lwip_ntohl(ip4_addr_get_u32(netif_ip4_addr(nif)));
  for (int i = 0; i < 4; i++) h[14 + i] = uint8_t(self >> (24 - 8 * i));
  memset(h + 18, 0, 6);
  for (int i = 0; i < 4; i++) h[24 + i] = uint8_t(ip >> (24 - 8 * i));
  eth_addr dst;
  memcpy(dst.addr, mac, 6);
  err_t err = ethernet_output(nif, p, reinterpret_cast<const eth_addr*>(nif->hwaddr), &dst, ETHTYPE_ARP);
  pbuf_free(p);
  if (err == ERR_OK) {
    st.sent++;
    return true;
  }
  st.send_errors++;
  return false;
}

}  // namespace arp

extern "C" {

void __real_etharp_input(struct pbuf* p, struct netif* netif);

void __wrap_etharp_input(struct pbuf* p, struct netif* netif) {
  if (arp::capture && p != nullptr) {
    uint8_t hdr[28];
    if (pbuf_copy_partial(p, hdr, sizeof(hdr), 0) == sizeof(hdr)) {
      arp::st.rx_frames++;
      arp::record(hdr);
    }
  }
  __real_etharp_input(p, netif);
}

}  // extern "C"
