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

// Полный режим: дополнительные проходы для спящих устройств.
constexpr uint8_t kFullRetryPasses = 3;
constexpr uint32_t kFullRetryPauseMs = 2000;  // пауза перед каждым повтором
// «Пробуждение» известных устройств (hints): раунды ARP, в том числе unicast на известный MAC.
constexpr uint8_t kMaxHints = 32;
constexpr uint8_t kWakeRounds = 5;
constexpr uint32_t kWakeIntervalMs = 500;
constexpr uint32_t kWakeWaitMs = 1200;

// ICMP RTT для найденных узлов.
constexpr uint8_t kIcmpWindow = 4;
constexpr uint32_t kIcmpTimeoutMs = 1000;
constexpr uint16_t kIcmpId = 0x4E53;  // 'NS'
constexpr uint16_t kMaxTrackedDevices = 256;

// Обогащение (имена и метаданные).
constexpr size_t kInfoReserve = 1200;     // свободное место очереди перед разбором ответа
constexpr size_t kMaxStringField = 64;    // строки полей device_info
constexpr uint8_t kRdnsWindow = 4;
constexpr uint32_t kRdnsTimeoutMs = 1000;
constexpr uint32_t kMdnsCollectMs = 3500;    // окно приёма mDNS
constexpr uint32_t kMdnsSecondQueryMs = 1200;
constexpr uint8_t kMdnsUnicastWindow = 4;
constexpr uint32_t kMdnsUnicastTimeoutMs = 700;
constexpr uint8_t kMdnsMaxTypes = 24;
constexpr uint8_t kNbWindow = 8;
constexpr uint32_t kNbTimeoutMs = 1000;
constexpr uint32_t kSsdpCollectMs = 3000;
constexpr uint8_t kSsdpMaxHosts = 24;
constexpr uint32_t kWsdCollectMs = 3000;
constexpr uint8_t kWsdMaxHosts = 8;
constexpr uint32_t kHttpConnectMs = 1500;
constexpr uint32_t kHttpTotalMs = 3000;
constexpr size_t kHttpMaxBytes = 32768;
// Минимум свободной кучи, чтобы начать этап; иначе этап пропускается.
constexpr uint32_t kMinHeapForStage = 9000;

// ping_start: допустимые параметры.
constexpr uint8_t kPingMaxCount = 20;
constexpr uint32_t kPingMinMs = 200;   // interval_ms и timeout_ms
constexpr uint32_t kPingMaxMs = 5000;

// ports_start: TCP connect scan одного узла.
// lwip2 в Arduino core собран с MEMP_NUM_TCP_PCB = 5: окно 4 оставляет один pcb
// про запас. Таймаут меньше начального RTO SYN в lwIP (3 с): повторных SYN нет.
constexpr uint8_t kPortWindow = 4;
constexpr uint32_t kPortTimeoutMs = 600;
constexpr uint8_t kPortArpAttempts = 3;         // ARP-проверка цели перед сканом
constexpr uint32_t kPortArpWaitMs = 500;
constexpr size_t kPortEventReserve = 512;       // свободное место очереди для нового connect
constexpr uint32_t kQueueStallMs = 10000;       // очередь не освобождается — QUEUE_OVERFLOW
constexpr uint32_t kPortPcbStallMs = 5000;      // нет свободного pcb — OUT_OF_MEMORY
// Таймауты повторяются один раз в конце прохода: на Wi-Fi теряются отдельные SYN/SYN-ACK
// (на NAS 41 таймаут из 65535 при остальных RST). Больше kPortRetryMax — узел, скорее
// всего, молча отбрасывает пакеты, повторять бессмысленно.
constexpr uint8_t kPortRetryMax = 64;
// Пробы сервисов (HTTP/TLS) на открытых портах в конце операции.
constexpr uint8_t kMaxServiceProbes = 8;
constexpr size_t kTlsCertBuffer = 4096;
constexpr uint32_t kMinHeapForProbe = 9000;

}  // namespace cfg
