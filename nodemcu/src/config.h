#pragma once

#include <stddef.h>
#include <stdint.h>

#ifndef FIRMWARE_VERSION
#define FIRMWARE_VERSION "0.0.0-dev"
#endif

namespace cfg {

constexpr int kProtocolVersion = 1;
constexpr uint32_t kSerialBaud = 115200;
constexpr size_t kSerialRxBuffer = 1024;
constexpr size_t kMaxIdLength = 32;

// Heartbeat длительной операции при отсутствии других событий.
constexpr uint32_t kHeartbeatMs = 2000;
// Минимальный интервал между событиями progress.
constexpr uint32_t kProgressIntervalMs = 300;

// Wi-Fi.
constexpr uint32_t kWifiConnectTimeoutMs = 25000;
// Сколько одинаковых причин отказа подряд считаем окончательными.
constexpr uint8_t kWifiFailRepeats = 2;

// Быстрое сканирование: ARP.
constexpr uint32_t kMaxScanHosts = 4096;
constexpr uint8_t kArpBurst = 2;            // запросов за один шаг
constexpr uint32_t kArpIntervalMs = 10;     // пауза между шагами
constexpr uint32_t kArpWaitMs = 1200;       // ожидание ответов после прохода
constexpr uint8_t kArpRetryPasses = 1;      // повторы по ненайденным адресам

// ICMP RTT для найденных узлов.
constexpr uint8_t kIcmpWindow = 4;
constexpr uint32_t kIcmpTimeoutMs = 1000;
constexpr uint16_t kIcmpId = 0x4E53;  // 'NS'
constexpr uint16_t kMaxTrackedDevices = 256;

// ping_start: допустимые параметры.
constexpr uint8_t kPingMaxCount = 20;
constexpr uint32_t kPingMinMs = 200;   // interval_ms и timeout_ms
constexpr uint32_t kPingMaxMs = 5000;

}  // namespace cfg
