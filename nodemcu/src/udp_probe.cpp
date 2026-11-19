#include "udp_probe.h"

#include <new>
#include <string.h>

extern "C" {
#include <lwip/igmp.h>
#include <lwip/ip_addr.h>
#include <lwip/netif.h>
#include <lwip/pbuf.h>
#include <lwip/udp.h>
}

namespace {

void onRecv(void* arg, udp_pcb*, pbuf* p, const ip_addr_t* addr, u16_t port) {
  if (p == nullptr) return;
  auto* self = static_cast<UdpProbe*>(arg);
  self->onPacket(p, lwip_ntohl(ip_2_ip4(addr)->addr), port);
  pbuf_free(p);
}

ip4_addr_t toLwip(uint32_t ip) {
  ip4_addr_t a;
  a.addr = lwip_htonl(ip);
  return a;
}

}  // namespace

bool UdpProbe::open(struct netif* nif, uint16_t port, uint32_t group, uint8_t multicast_ttl, uint8_t slots,
                    uint16_t slot_size) {
  close();
  slot_count_ = slots < 2 ? 2 : (slots > kMaxSlots ? kMaxSlots : slots);
  slot_size_ = slot_size > kMaxPacket ? uint16_t(kMaxPacket) : slot_size;
  pool_ = new (std::nothrow) uint8_t[size_t(slot_count_) * slot_size_];
  if (pool_ == nullptr) return false;
  for (uint8_t i = 0; i < slot_count_; i++) slots_[i].data = pool_ + size_t(i) * slot_size_;
  pcb_ = udp_new();
  if (pcb_ == nullptr) {
    close();
    return false;
  }
  if (udp_bind(pcb_, IP_ADDR_ANY, port) != ERR_OK) {
    close();
    return false;
  }
  udp_set_multicast_ttl(pcb_, multicast_ttl);
  if (nif != nullptr) udp_set_multicast_netif_addr(pcb_, netif_ip4_addr(nif));
  nif_ = nif;
  if (group != 0 && nif != nullptr) {
    ip4_addr_t g = toLwip(group);
    if (igmp_joingroup_netif(nif, &g) == ERR_OK) group_ = group;
  }
  head_ = tail_ = 0;
  received_ = dropped_ = 0;
  udp_recv(pcb_, onRecv, this);
  return true;
}

void UdpProbe::close() {
  if (pcb_ != nullptr) {
    udp_remove(pcb_);
    pcb_ = nullptr;
  }
  if (group_ != 0 && nif_ != nullptr) {
    ip4_addr_t g = toLwip(group_);
    igmp_leavegroup_netif(nif_, &g);
  }
  group_ = 0;
  nif_ = nullptr;
  delete[] pool_;
  pool_ = nullptr;
  slot_count_ = 0;
  head_ = tail_ = 0;
}

bool UdpProbe::sendTo(uint32_t ip, uint16_t port, const uint8_t* data, size_t len) {
  if (pcb_ == nullptr || len > kMaxPacket) return false;  // отправка не зависит от размера слотов
  pbuf* p = pbuf_alloc(PBUF_TRANSPORT, uint16_t(len), PBUF_RAM);
  if (p == nullptr) return false;
  memcpy(p->payload, data, len);
  ip_addr_t dst;
  ip_addr_set_ip4_u32(&dst, lwip_htonl(ip));
  err_t err = udp_sendto(pcb_, p, &dst, port);
  pbuf_free(p);
  return err == ERR_OK;
}

void UdpProbe::onPacket(const void* pv, uint32_t ip, uint16_t port) {
  const pbuf* p = static_cast<const pbuf*>(pv);
  received_++;
  if (pool_ == nullptr) {
    dropped_++;
    return;
  }
  uint8_t next = uint8_t((head_ + 1) % slot_count_);
  if (next == tail_) {
    dropped_++;
    return;
  }
  Packet& s = slots_[head_];
  uint16_t total = p->tot_len;
  s.truncated = total > slot_size_;
  s.len = pbuf_copy_partial(p, s.data, s.truncated ? slot_size_ : total, 0);
  s.ip = ip;
  s.port = port;
  head_ = next;
}

const UdpProbe::Packet* UdpProbe::peek() const {
  if (pool_ == nullptr || tail_ == head_) return nullptr;
  return &slots_[tail_];
}

void UdpProbe::pop() {
  if (tail_ != head_) tail_ = uint8_t((tail_ + 1) % slot_count_);
}
