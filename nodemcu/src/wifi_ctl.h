#pragma once

#include <ArduinoJson.h>
#include <ESP8266WiFi.h>

// Подключение к Wi-Fi. Параметры сети живут только в RAM: persistent(false),
// автоподключение SDK отключено, сохранённая во flash конфигурация стирается
// при старте (могла остаться от прежней прошивки).
class WifiCtl {
 public:
  enum class Poll { Pending, Connected, Failed };

  void begin();
  void startConnect(const char* ssid, const char* password);
  // При Failed заполняет код и сообщение ошибки протокола.
  Poll poll(const char** code, const char** message);
  void cancel();

  bool connected() const;
  bool connecting() const { return connecting_; }
  void fillStatus(JsonObject out) const;

  // true один раз после потери ранее установленного соединения.
  bool takeLost();

  struct netif* staNetif() const;

 private:
  void onDisconnected(const WiFiEventStationModeDisconnected& e);
  void onGotIp(const WiFiEventStationModeGotIP& e);
  void onConnected(const WiFiEventStationModeConnected& e);

  WiFiEventHandler h_disc_, h_ip_, h_conn_;
  volatile bool connecting_ = false;
  volatile bool associated_ = false;
  volatile bool got_ip_ = false;
  volatile bool was_connected_ = false;
  volatile bool lost_ = false;
  volatile uint8_t last_reason_ = 0;
  volatile uint8_t reason_repeats_ = 0;
  uint32_t started_ms_ = 0;
};
