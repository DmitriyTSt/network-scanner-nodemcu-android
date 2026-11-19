#pragma once

#include <ArduinoJson.h>
#include <stdint.h>

#include "config.h"
#include "http_fetch.h"
#include "output.h"
#include "text.h"
#include "udp_probe.h"

class Scanner;
struct netif;

// Этапы сбора имён и метаданных уже найденных узлов (docs/scanning.md §5):
// rDNS, mDNS/DNS-SD, NetBIOS, SSDP + описания UPnP, WS-Discovery + Get.
// Быстрый режим выполняет только rDNS. Кооперативная state machine: каждый
// этап выделяет рабочую память при старте и освобождает её по завершении;
// при нехватке кучи этап пропускается (это видно в stats), а не валит скан.
// Наружу уходят только нормализованные поля, без XML и сырых пакетов.
class Enricher {
 public:
  enum class Status { Running, Done, Failed };

  void begin(Scanner* scanner, const char* id, struct netif* nif, uint32_t self_ip, bool full);
  Status step(Output& out, const char** code, const char** message);
  void stop();
  void fillStats(JsonObject o) const;

 private:
  enum class Stage : uint8_t { Rdns, Mdns, Netbios, Ssdp, Upnp, Wsd, WsdGet, Done };

  // Окно запросов «по одному на узел» с таймаутом ответа.
  struct Sweep {
    struct Slot {
      bool active;
      uint16_t host;
      uint32_t sent_ms;
    };
    Slot slots[8];
    uint8_t window;
    uint32_t timeout_ms;
    uint16_t next;
    uint16_t done;

    void reset(uint8_t w, uint32_t t);
    bool complete(uint16_t host);
    bool finished(uint16_t total) const;
  };

  struct MdnsScratch;
  struct SsdpScratch;
  struct WsdScratch;

  void enterStage(Stage s, Output& out);
  void nextStage(Output& out);
  bool startStage(Output& out);
  void endStage();
  bool stepStage(Output& out, uint32_t now);

  template <typename F>
  void pumpSweep(uint32_t now, F send);
  bool canEmit(Output& out) const;
  JsonObject beginInfo(JsonDocument& d, uint32_t ip, const char* source);
  bool sendInfo(Output& out, JsonDocument& d);
  void progress(Output& out, uint32_t completed, uint32_t total, bool force);
  uint16_t hostIndexOf(uint32_t ip) const;
  void addField(JsonObject f, const char* key, const char* value);

  bool stepRdns(Output& out, uint32_t now);
  bool stepMdns(Output& out, uint32_t now);
  bool stepNetbios(Output& out, uint32_t now);
  bool stepSsdp(Output& out, uint32_t now);
  bool stepUpnp(Output& out, uint32_t now);
  bool stepWsd(Output& out, uint32_t now);
  bool stepWsdGet(Output& out, uint32_t now);

  void sendMdnsQueries(bool first);
  bool handleMdns(Output& out, const UdpProbe::Packet& p);
  bool handleSsdp(Output& out, const UdpProbe::Packet& p);
  bool handleWsd(Output& out, const UdpProbe::Packet& p);
  bool emitMdns(Output& out, uint32_t src);

  Scanner* sc_ = nullptr;
  struct netif* nif_ = nullptr;
  char id_[cfg::kMaxIdLength + 1] = {};
  uint32_t self_ip_ = 0;
  bool full_ = false;
  Stage stage_ = Stage::Done;
  bool overflow_ = false;
  uint32_t stage_started_ms_ = 0;
  uint32_t last_progress_ms_ = 0;
  uint32_t mark_ms_ = 0;  // вспомогательная отметка этапа (повторный запрос)
  uint8_t flag_ = 0;
  uint16_t id_base_ = 0;
  uint16_t cursor_ = 0;  // UPnP/WSD Get: текущая запись таблицы
  uint32_t dns_server_ = 0;
  uint32_t dns_fallback_ = 0;  // второй DNS или шлюз для второго прохода rDNS
  uint8_t resolved_[cfg::kMaxTrackedDevices / 8] = {};
  uint16_t rdns_named_ = 0;
  bool resolvedTest(uint16_t h) const { return (resolved_[h >> 3] >> (h & 7)) & 1; }
  void resolvedSet(uint16_t h) {
    if (!resolvedTest(h)) rdns_named_++;
    resolved_[h >> 3] |= uint8_t(1u << (h & 7));
  }

  Sweep sweep_ = {};
  UdpProbe udp_;
  HttpFetch http_;
  netcore::HashSet sent_;  // уже отправленные наблюдения (ip+источник+значение)

  MdnsScratch* mdns_ = nullptr;
  SsdpScratch* ssdp_ = nullptr;
  WsdScratch* wsd_ = nullptr;

  // Статистика для done.stats.
  uint16_t rdns_names_ = 0;
  uint16_t rdns_rx_ = 0;
  uint16_t rdns_fail_ = 0;  // ответы с ошибкой (обычно NXDOMAIN: у сервера нет PTR)
  uint32_t mdns_rx_ = 0;
  uint32_t udp_drops_ = 0;
  uint16_t nb_names_ = 0;
  uint16_t ssdp_hosts_ = 0;
  uint16_t upnp_ok_ = 0;
  uint16_t wsd_hosts_ = 0;
  uint16_t wsd_ok_ = 0;
  uint16_t wsd_noaddr_ = 0;  // ProbeMatch без пригодного http-адреса на том же узле
  uint8_t skipped_ = 0;  // битовая маска Stage
  uint32_t started_ms_ = 0;
};
