#include <string.h>
#include <unity.h>

#include "event_queue.h"
#include "line_reader.h"
#include "subnet.h"

using namespace netcore;

static LineReader reader;

static LineReader::Result feedAll(const char* s, LineReader::Result* last_line = nullptr) {
  LineReader::Result r = LineReader::Result::None;
  for (const char* p = s; *p; p++) {
    r = reader.feed(*p);
    if (last_line && r != LineReader::Result::None) *last_line = r;
  }
  return r;
}

void setUp() { reader.clear(); }
void tearDown() {}

void test_line_basic_and_crlf() {
  TEST_ASSERT_EQUAL(LineReader::Result::None, feedAll("{\"a\":1}\r"));
  TEST_ASSERT_EQUAL(LineReader::Result::Line, reader.feed('\n'));
  TEST_ASSERT_EQUAL_STRING("{\"a\":1}", reader.line());
  TEST_ASSERT_EQUAL(7, reader.length());
}

void test_line_fragments_and_empty_lines() {
  TEST_ASSERT_EQUAL(LineReader::Result::None, reader.feed('\n'));
  TEST_ASSERT_EQUAL(LineReader::Result::None, feedAll("\r"));
  TEST_ASSERT_EQUAL(LineReader::Result::None, reader.feed('\n'));
  feedAll("ab");
  feedAll("cd");
  TEST_ASSERT_EQUAL(LineReader::Result::Line, reader.feed('\n'));
  TEST_ASSERT_EQUAL_STRING("abcd", reader.line());
  // Следующая строка не содержит хвоста предыдущей.
  feedAll("x");
  TEST_ASSERT_EQUAL(LineReader::Result::Line, reader.feed('\n'));
  TEST_ASSERT_EQUAL_STRING("x", reader.line());
}

void test_line_overflow_then_recovers() {
  for (size_t i = 0; i < LineReader::kMaxLine + 10; i++) reader.feed('a');
  TEST_ASSERT_EQUAL(LineReader::Result::Overflow, reader.feed('\n'));
  feedAll("ok");
  TEST_ASSERT_EQUAL(LineReader::Result::Line, reader.feed('\n'));
  TEST_ASSERT_EQUAL_STRING("ok", reader.line());
}

void test_line_exact_max_is_accepted() {
  for (size_t i = 0; i < LineReader::kMaxLine; i++) reader.feed('b');
  TEST_ASSERT_EQUAL(LineReader::Result::Line, reader.feed('\n'));
  TEST_ASSERT_EQUAL(LineReader::kMaxLine, reader.length());
}

void test_queue_push_peek_consume_wrap() {
  static EventQueue q;
  q.clear();
  char line[100];
  memset(line, 'x', sizeof(line));
  // Заполняем почти до резерва, затем вычитываем и пишем снова, чтобы перейти через край.
  size_t pushed = 0;
  while (q.push(line, sizeof(line), false)) pushed++;
  TEST_ASSERT_TRUE(pushed > 0);
  TEST_ASSERT_TRUE(q.size() <= EventQueue::kCapacity - EventQueue::kReserve);
  // Критичное событие помещается в резерв.
  TEST_ASSERT_TRUE(q.push("err", 3, true));
  const char* p;
  size_t total = 0;
  while (size_t n = q.peek(&p)) {
    q.consume(n);
    total += n;
  }
  TEST_ASSERT_EQUAL(pushed * 101 + 4, total);
  TEST_ASSERT_EQUAL(0, q.size());
}

void test_queue_rejects_without_partial_write() {
  static EventQueue q;
  q.clear();
  static char big[EventQueue::kCapacity];
  memset(big, 'y', sizeof(big));
  TEST_ASSERT_FALSE(q.push(big, EventQueue::kCapacity - EventQueue::kReserve, false));
  TEST_ASSERT_EQUAL(0, q.size());
}

void test_queue_preserves_order_across_wrap() {
  static EventQueue q;
  q.clear();
  char line[2000];
  memset(line, 'a', sizeof(line));
  TEST_ASSERT_TRUE(q.push(line, sizeof(line), false));
  TEST_ASSERT_TRUE(q.push(line, sizeof(line), false));
  const char* p;
  q.consume(2001);  // первая строка ушла, head = 2001
  static char tail_line[3000];
  memset(tail_line, 'b', sizeof(tail_line));
  memcpy(tail_line + sizeof(tail_line) - 5, "hello", 5);
  // Запись пересекает конец кольца (2001 + 2001 + 3001 > kCapacity).
  TEST_ASSERT_TRUE(q.push(tail_line, sizeof(tail_line), false));
  TEST_ASSERT_TRUE(q.push("world", 5, false));
  // Собираем всё содержимое и проверяем хвост.
  static char out[EventQueue::kCapacity];
  size_t len = 0;
  while (size_t n = q.peek(&p)) {
    memcpy(out + len, p, n);
    len += n;
    q.consume(n);
  }
  out[len] = 0;
  TEST_ASSERT_EQUAL_STRING("hello\nworld\n", out + len - 12);
}

void test_subnet_24() {
  Subnet s;
  TEST_ASSERT_TRUE(Subnet::fromIpMask(0xC0A80122, 0xFFFFFF00, &s));  // 192.168.1.34/24
  TEST_ASSERT_EQUAL_HEX32(0xC0A80100, s.network);
  TEST_ASSERT_EQUAL_HEX32(0xC0A801FF, s.broadcast);
  TEST_ASSERT_EQUAL(254, s.host_count);
  TEST_ASSERT_EQUAL_HEX32(0xC0A80101, s.hostAt(0));
  TEST_ASSERT_EQUAL_HEX32(0xC0A801FE, s.hostAt(253));
  TEST_ASSERT_TRUE(s.contains(0xC0A80101));
  TEST_ASSERT_FALSE(s.contains(0xC0A80100));
  TEST_ASSERT_FALSE(s.contains(0xC0A801FF));
  TEST_ASSERT_EQUAL(33, s.indexOf(0xC0A80122));
}

void test_subnet_other_masks() {
  Subnet s;
  TEST_ASSERT_TRUE(Subnet::fromIpMask(0x0A000105, 0xFFFFF000, &s));  // 10.0.1.5/20
  TEST_ASSERT_EQUAL_HEX32(0x0A000000, s.network);
  TEST_ASSERT_EQUAL(4094, s.host_count);
  TEST_ASSERT_TRUE(Subnet::fromIpMask(0xC0A80105, 0xFFFFFFFC, &s));  // /30
  TEST_ASSERT_EQUAL(2, s.host_count);
  TEST_ASSERT_FALSE(Subnet::fromIpMask(0xC0A80105, 0xFFFFFFFE, &s));  // /31
  TEST_ASSERT_FALSE(Subnet::fromIpMask(0xC0A80105, 0xFFFFFFFF, &s));  // /32
  TEST_ASSERT_FALSE(Subnet::fromIpMask(0xC0A80105, 0xFF00FF00, &s));  // дырявая маска
}

void test_ip_from_bytes() {
  const uint8_t b[4] = {192, 168, 1, 50};
  TEST_ASSERT_EQUAL_HEX32(0xC0A80132, ipFromBytes(b));
}

void test_bitmap() {
  static HostBitmap bm;
  bm.reset(254);
  TEST_ASSERT_TRUE(bm.set(0));
  TEST_ASSERT_FALSE(bm.set(0));
  TEST_ASSERT_TRUE(bm.set(253));
  TEST_ASSERT_FALSE(bm.set(254));  // вне диапазона
  TEST_ASSERT_TRUE(bm.test(253));
  TEST_ASSERT_FALSE(bm.test(1));
  TEST_ASSERT_EQUAL(2, bm.count());
}

int main(int, char**) {
  UNITY_BEGIN();
  RUN_TEST(test_line_basic_and_crlf);
  RUN_TEST(test_line_fragments_and_empty_lines);
  RUN_TEST(test_line_overflow_then_recovers);
  RUN_TEST(test_line_exact_max_is_accepted);
  RUN_TEST(test_queue_push_peek_consume_wrap);
  RUN_TEST(test_queue_rejects_without_partial_write);
  RUN_TEST(test_queue_preserves_order_across_wrap);
  RUN_TEST(test_subnet_24);
  RUN_TEST(test_subnet_other_masks);
  RUN_TEST(test_ip_from_bytes);
  RUN_TEST(test_bitmap);
  return UNITY_END();
}
