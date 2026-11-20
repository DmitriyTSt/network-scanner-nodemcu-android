#include <string.h>
#include <unity.h>

#include "event_queue.h"
#include "line_reader.h"
#include "ping_stats.h"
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

void test_parse_ipv4_valid() {
  uint32_t ip = 0;
  TEST_ASSERT_TRUE(parseIpv4("192.168.1.50", &ip));
  TEST_ASSERT_EQUAL_HEX32(0xC0A80132, ip);
  TEST_ASSERT_TRUE(parseIpv4("0.0.0.0", &ip));
  TEST_ASSERT_EQUAL_HEX32(0, ip);
  TEST_ASSERT_TRUE(parseIpv4("255.255.255.255", &ip));
  TEST_ASSERT_EQUAL_HEX32(0xFFFFFFFF, ip);
  TEST_ASSERT_TRUE(parseIpv4("10.0.100.9", &ip));
  TEST_ASSERT_EQUAL_HEX32(0x0A006409, ip);
}

void test_parse_ipv4_invalid() {
  const char* bad[] = {"",         "1.2.3",       "1.2.3.4.5",  "256.1.1.1",  "1.2.3.4 ", " 1.2.3.4",
                       "1..2.3",   "1.2.3.",      ".1.2.3",     "01.2.3.4",   "1.2.3.004", "a.b.c.d",
                       "1.2.3.-4", "+1.2.3.4",    "1.2.3.4x",   "1000.1.1.1", "1,2,3,4",   "192.168.1.1/24"};
  uint32_t ip = 0x12345678;
  for (const char* s : bad) {
    TEST_ASSERT_FALSE_MESSAGE(parseIpv4(s, &ip), s);
  }
  TEST_ASSERT_EQUAL_HEX32(0x12345678, ip);  // при ошибке результат не трогается
  TEST_ASSERT_FALSE(parseIpv4(nullptr, &ip));
}

void test_ping_stats_replies() {
  PingStats st;
  st.reset();
  for (int i = 0; i < 4; i++) st.addSent();
  st.addReply(7900);
  st.addReply(9500);
  st.addReply(8650);
  TEST_ASSERT_EQUAL(4, st.sent());
  TEST_ASSERT_EQUAL(3, st.received());
  TEST_ASSERT_EQUAL(25, st.lossPercent());
  TEST_ASSERT_TRUE(st.hasRtt());
  TEST_ASSERT_EQUAL(79, st.minTenths());
  TEST_ASSERT_EQUAL(95, st.maxTenths());
  TEST_ASSERT_EQUAL(87, st.avgTenths());  // 8683.3 us -> 8.7 ms
}

void test_ping_stats_no_replies() {
  PingStats st;
  st.reset();
  for (int i = 0; i < 4; i++) st.addSent();
  TEST_ASSERT_EQUAL(100, st.lossPercent());
  TEST_ASSERT_FALSE(st.hasRtt());
  TEST_ASSERT_EQUAL(0, st.received());
}

void test_ping_stats_loss_rounding_and_empty() {
  PingStats st;
  st.reset();
  TEST_ASSERT_EQUAL(0, st.lossPercent());  // ничего не отправлено
  for (int i = 0; i < 3; i++) st.addSent();
  st.addReply(1000);
  TEST_ASSERT_EQUAL(67, st.lossPercent());  // 2/3
  st.addReply(1000);
  TEST_ASSERT_EQUAL(33, st.lossPercent());  // 1/3
  st.addReply(1000);
  TEST_ASSERT_EQUAL(0, st.lossPercent());
  st.reset();
  for (int i = 0; i < 20; i++) st.addSent();
  st.addReply(500);
  TEST_ASSERT_EQUAL(95, st.lossPercent());
  TEST_ASSERT_EQUAL(5, st.minTenths());
}

void test_ping_stats_reset_clears_minmax() {
  PingStats st;
  st.reset();
  st.addSent();
  st.addReply(100000);
  st.reset();
  st.addSent();
  st.addReply(2000);
  TEST_ASSERT_EQUAL(20, st.minTenths());
  TEST_ASSERT_EQUAL(20, st.maxTenths());
  TEST_ASSERT_EQUAL(20, st.avgTenths());
}

void test_tenths_rounding_and_format() {
  TEST_ASSERT_EQUAL(0, usToTenthsMs(0));
  TEST_ASSERT_EQUAL(0, usToTenthsMs(49));
  TEST_ASSERT_EQUAL(1, usToTenthsMs(50));
  TEST_ASSERT_EQUAL(84, usToTenthsMs(8449));
  TEST_ASSERT_EQUAL(85, usToTenthsMs(8450));
  TEST_ASSERT_EQUAL(42949673, usToTenthsMs(0xFFFFFFFF));  // без переполнения
  char buf[16];
  TEST_ASSERT_EQUAL(3, formatTenths(84, buf, sizeof(buf)));
  TEST_ASSERT_EQUAL_STRING("8.4", buf);
  formatTenths(0, buf, sizeof(buf));
  TEST_ASSERT_EQUAL_STRING("0.0", buf);
  formatTenths(10, buf, sizeof(buf));
  TEST_ASSERT_EQUAL_STRING("1.0", buf);
  formatTenths(12345, buf, sizeof(buf));
  TEST_ASSERT_EQUAL_STRING("1234.5", buf);
  TEST_ASSERT_EQUAL(0, formatTenths(12345, buf, 4));  // мало места
  TEST_ASSERT_EQUAL_STRING("", buf);
}

void runEnrichTests();
void runPortTests();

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
  RUN_TEST(test_parse_ipv4_valid);
  RUN_TEST(test_parse_ipv4_invalid);
  RUN_TEST(test_ping_stats_replies);
  RUN_TEST(test_ping_stats_no_replies);
  RUN_TEST(test_ping_stats_loss_rounding_and_empty);
  RUN_TEST(test_ping_stats_reset_clears_minmax);
  RUN_TEST(test_tenths_rounding_and_format);
  runEnrichTests();
  runPortTests();
  return UNITY_END();
}
