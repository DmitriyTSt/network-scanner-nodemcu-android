#include "wifi_scan.h"

#include <ESP8266WiFi.h>

namespace {

constexpr uint32_t kScanTimeoutMs = 10000;
constexpr size_t kMinFreeForEvent = 512;

const char* authName(uint8_t enc) {
  switch (enc) {
    case ENC_TYPE_NONE:
      return "open";
    case ENC_TYPE_WEP:
      return "wep";
    case ENC_TYPE_TKIP:
      return "wpa";
    case ENC_TYPE_CCMP:
      return "wpa2";
    case ENC_TYPE_AUTO:
      return "wpa_wpa2";
    default:
      return "unknown";
  }
}

}  // namespace

bool WifiScan::start() {
  WiFi.scanDelete();
  ordered_ = next_ = 0;
  int16_t r = WiFi.scanNetworks(/*async=*/true, /*show_hidden=*/false);
  if (r == WIFI_SCAN_FAILED) return false;
  state_ = State::Scanning;
  started_ms_ = millis();
  return true;
}

void WifiScan::stop() {
  if (WiFi.scanComplete() >= 0) WiFi.scanDelete();
  state_ = State::Idle;
  ordered_ = next_ = 0;
}

void WifiScan::prepareOrder(int16_t found) {
  ordered_ = 0;
  for (int16_t i = 0; i < found && i < 255; i++) {
    if (WiFi.SSID(i).length() == 0) continue;
    int32_t rssi = WiFi.RSSI(i);
    // Вставка в отсортированный по RSSI (убывание) массив ограниченного размера.
    uint8_t pos = ordered_;
    while (pos > 0 && WiFi.RSSI(order_[pos - 1]) < rssi) pos--;
    if (pos >= kMaxNetworks) continue;
    uint8_t last = ordered_ < kMaxNetworks ? ordered_ : kMaxNetworks - 1;
    for (uint8_t j = last; j > pos; j--) order_[j] = order_[j - 1];
    order_[pos] = uint8_t(i);
    if (ordered_ < kMaxNetworks) ordered_++;
  }
  next_ = 0;
}

WifiScan::Status WifiScan::step(Output& out, const char* id, const char** code, const char** message) {
  switch (state_) {
    case State::Idle:
      return Status::Done;
    case State::Scanning: {
      int16_t r = WiFi.scanComplete();
      if (r == WIFI_SCAN_RUNNING) {
        if (millis() - started_ms_ > kScanTimeoutMs) {
          *code = "WIFI_ERROR";
          *message = "Wi-Fi scan timed out";
          return Status::Failed;
        }
        return Status::Running;
      }
      if (r < 0) {
        *code = "WIFI_ERROR";
        *message = "Wi-Fi scan failed";
        return Status::Failed;
      }
      prepareOrder(r);
      state_ = State::Emitting;
      return Status::Running;
    }
    case State::Emitting: {
      while (next_ < ordered_ && out.freeSpace() >= kMinFreeForEvent) {
        uint8_t i = order_[next_];
        JsonDocument d;
        d["ssid"] = WiFi.SSID(i);
        d["bssid"] = WiFi.BSSIDstr(i);
        d["rssi"] = WiFi.RSSI(i);
        d["channel"] = WiFi.channel(i);
        d["auth"] = authName(WiFi.encryptionType(i));
        if (!out.event("wifi_network", id, d.as<JsonVariantConst>(), false)) break;
        next_++;
      }
      if (next_ < ordered_) return Status::Running;
      WiFi.scanDelete();
      state_ = State::Idle;
      return Status::Done;
    }
  }
  return Status::Running;
}
