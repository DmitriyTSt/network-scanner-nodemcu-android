#pragma once

#include <stddef.h>
#include <stdint.h>

// NetBIOS Name Service: запрос состояния узла (NBSTAT, RFC 1002 4.2.17/4.2.18)
// на UDP 137 и разбор таблицы имён ответа.
namespace netcore {
namespace nbstat {

constexpr size_t kQueryLen = 50;

size_t buildQuery(uint8_t* buf, size_t cap, uint16_t id);

struct Result {
  char name[16];       // уникальное имя с суффиксом 0x00 (имя компьютера)
  char workgroup[16];  // групповое имя с суффиксом 0x00 (рабочая группа/домен)
};

// true — ответ разобран и содержит хотя бы одно из имён.
bool parse(const uint8_t* msg, size_t len, Result* out);

}  // namespace nbstat
}  // namespace netcore
