#include "wifi_ctl.h"

#include <string.h>

extern "C" {
#include <lwip/netif.h>
#include <user_interface.h>
}

#include "config.h"

namespace {

bool isAuthReason(uint8_t r) {
  return r == WIFI_DISCONNECT_REASON_AUTH_FAIL || r == WIFI_DISCONNECT_REASON_4WAY_HANDSHAKE_TIMEOUT ||
         r == WIFI_DISCONNECT_REASON_HANDSHAKE_TIMEOUT || r == WIFI_DISCONNECT_REASON_AUTH_EXPIRE ||
         r == WIFI_DISCONNECT_REASON_802_1X_AUTH_FAILED || r == WIFI_DISCONNECT_REASON_MIC_FAILURE;
}

}  // namespace

void WifiCtl::begin() {
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  // Стираем учётные данные, которые могли быть сохранены во flash ранее.
  station_config stored;
  memset(&stored, 0, sizeof(stored));
  if (wifi_station_get_config_default(&stored) && (stored.ssid[0] != 0 || stored.password[0] != 0)) {
    memset(&stored, 0, sizeof(stored));
    wifi_station_set_config(&stored);
  }
  if (wifi_station_get_auto_connect()) wifi_station_set_auto_connect(false);
  WiFi.setAutoReconnect(true);
  WiFi.setSleepMode(WIFI_NONE_SLEEP);
  WiFi.hostname("nodemcu-scanner");

  h_disc_ = WiFi.onStationModeDisconnected([this](const WiFiEventStationModeDisconnected& e) { onDisconnected(e); });
  h_ip_ = WiFi.onStationModeGotIP([this](const WiFiEventStationModeGotIP& e) { onGotIp(e); });
  h_conn_ = WiFi.onStationModeConnected([this](const WiFiEventStationModeConnected& e) { onConnected(e); });
}

void WifiCtl::onDisconnected(const WiFiEventStationModeDisconnected& e) {
  associated_ = false;
  got_ip_ = false;
  if (connecting_) {
    uint8_t r = uint8_t(e.reason);
    if (r == last_reason_ || (isAuthReason(r) && isAuthReason(last_reason_))) {
      reason_repeats_++;
    } else {
      reason_repeats_ = 1;
    }
    last_reason_ = r;
  } else if (was_connected_) {
    was_connected_ = false;
    lost_ = true;
  }
}

void WifiCtl::onConnected(const WiFiEventStationModeConnected&) { associated_ = true; }

void WifiCtl::onGotIp(const WiFiEventStationModeGotIP&) {
  got_ip_ = true;
  if (!connecting_) was_connected_ = true;  // автопереподключение SDK
}

void WifiCtl::startConnect(const char* ssid, const char* password) {
  if (WiFi.isConnected() || WiFi.status() != WL_IDLE_STATUS) {
    connecting_ = true;  // подавляем событие потери для намеренного отключения
    WiFi.disconnect(false);
  }
  was_connected_ = false;
  lost_ = false;
  associated_ = false;
  got_ip_ = false;
  last_reason_ = 0;
  reason_repeats_ = 0;
  connecting_ = true;
  started_ms_ = millis();
  WiFi.mode(WIFI_STA);
  WiFi.begin(ssid, password);
}

WifiCtl::Poll WifiCtl::poll(const char** code, const char** message) {
  if (!connecting_) return Poll::Pending;
  if (WiFi.status() == WL_CONNECTED && WiFi.localIP().isSet()) {
    connecting_ = false;
    was_connected_ = true;
    return Poll::Connected;
  }
  uint8_t reason = last_reason_;
  bool decisive = reason_repeats_ >= cfg::kWifiFailRepeats;
  bool timed_out = millis() - started_ms_ > cfg::kWifiConnectTimeoutMs;
  wl_status_t st = WiFi.status();

  if (st == WL_WRONG_PASSWORD || (decisive && isAuthReason(reason))) {
    *code = "WIFI_AUTH_FAILED";
    *message = "Wi-Fi authentication failed: check the password";
  } else if (st == WL_NO_SSID_AVAIL && decisive) {
    *code = "WIFI_NOT_FOUND";
    *message = "Wi-Fi network not found (ESP8266 supports 2.4 GHz only)";
  } else if (decisive && reason == WIFI_DISCONNECT_REASON_NO_AP_FOUND) {
    *code = "WIFI_NOT_FOUND";
    *message = "Wi-Fi network not found (ESP8266 supports 2.4 GHz only)";
  } else if (timed_out) {
    if (associated_ && !got_ip_) {
      *code = "WIFI_DHCP_TIMEOUT";
      *message = "Connected to Wi-Fi but DHCP did not provide an address";
    } else if (reason == WIFI_DISCONNECT_REASON_NO_AP_FOUND) {
      *code = "WIFI_NOT_FOUND";
      *message = "Wi-Fi network not found (ESP8266 supports 2.4 GHz only)";
    } else if (isAuthReason(reason)) {
      *code = "WIFI_AUTH_FAILED";
      *message = "Wi-Fi authentication failed: check the password";
    } else {
      *code = "WIFI_ERROR";
      *message = "Wi-Fi connection timed out";
    }
  } else {
    return Poll::Pending;
  }
  cancel();
  return Poll::Failed;
}

void WifiCtl::cancel() {
  connecting_ = true;  // disconnect() не должен порождать wifi_lost
  // disconnect() обнуляет текущую конфигурацию станции в RAM (включая пароль);
  // при persistent(false) во flash ничего не пишется.
  WiFi.disconnect(false);
  connecting_ = false;
  was_connected_ = false;
  lost_ = false;
}

bool WifiCtl::connected() const { return WiFi.status() == WL_CONNECTED && WiFi.localIP().isSet(); }

void WifiCtl::fillStatus(JsonObject out) const {
  bool c = connected();
  out["connected"] = c;
  out["mac"] = WiFi.macAddress();
  if (!c) return;
  out["ssid"] = WiFi.SSID();
  out["bssid"] = WiFi.BSSIDstr();
  out["ip"] = WiFi.localIP().toString();
  out["mask"] = WiFi.subnetMask().toString();
  out["gateway"] = WiFi.gatewayIP().toString();
  JsonArray dns = out["dns"].to<JsonArray>();
  for (int i = 0; i < 2; i++) {
    IPAddress d = WiFi.dnsIP(i);
    if (d.isSet() && uint32_t(d) != 0) dns.add(d.toString());
  }
  out["rssi"] = WiFi.RSSI();
  out["channel"] = WiFi.channel();
}

bool WifiCtl::takeLost() {
  if (!lost_) return false;
  lost_ = false;
  return true;
}

struct netif* WifiCtl::staNetif() const {
  uint32_t local = uint32_t(WiFi.localIP());
  for (struct netif* n = netif_list; n != nullptr; n = n->next) {
    if (ip4_addr_get_u32(netif_ip4_addr(n)) == local && local != 0) return n;
  }
  return netif_default;
}
