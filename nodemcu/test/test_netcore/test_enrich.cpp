// Тесты разборщиков источников имён (этап 3): DNS/mDNS, NBSTAT, SSDP, XML, URL.
#include <string.h>
#include <unity.h>

#include <string>
#include <vector>

#include "dns_msg.h"
#include "nbstat.h"
#include "ssdp.h"
#include "subnet.h"
#include "text.h"
#include "url.h"
#include "xml_extract.h"

using namespace netcore;

namespace {

struct Buf {
  std::vector<uint8_t> b;
  void u8(uint8_t v) { b.push_back(v); }
  void u16(uint16_t v) {
    u8(uint8_t(v >> 8));
    u8(uint8_t(v));
  }
  void u32(uint32_t v) {
    u16(uint16_t(v >> 16));
    u16(uint16_t(v));
  }
  void label(const char* s) {
    u8(uint8_t(strlen(s)));
    for (const char* p = s; *p; p++) u8(uint8_t(*p));
  }
  void ptr(uint16_t off) { u16(uint16_t(0xC000 | off)); }
  size_t size() const { return b.size(); }
  // Начать запись с типом/классом; возвращает позицию поля rdlength.
  size_t rr(uint16_t type) {
    u16(type);
    u16(0x8001);
    u32(120);
    size_t at = size();
    u16(0);
    return at;
  }
  void fixLen(size_t at) {
    uint16_t n = uint16_t(size() - at - 2);
    b[at] = uint8_t(n >> 8);
    b[at + 1] = uint8_t(n);
  }
};

}  // namespace

void test_dns_query_and_reverse_name() {
  char name[40];
  TEST_ASSERT_TRUE(dns::reverseName(0xC0A80132, name, sizeof(name)) > 0);
  TEST_ASSERT_EQUAL_STRING("50.1.168.192.in-addr.arpa", name);
  uint8_t buf[128];
  dns::QueryBuilder q(buf, sizeof(buf), 0x1234, true);
  TEST_ASSERT_TRUE(q.add("_http._tcp.local", dns::kTypePtr, true));
  size_t n = q.length();
  TEST_ASSERT_EQUAL(12 + 18 + 4, n);
  TEST_ASSERT_EQUAL_HEX8(0x12, buf[0]);
  TEST_ASSERT_EQUAL_HEX8(0x01, buf[2]);  // RD
  TEST_ASSERT_EQUAL(1, buf[5]);          // QDCOUNT
  TEST_ASSERT_EQUAL(5, buf[12]);         // "_http"
  TEST_ASSERT_EQUAL_HEX8(0x80, buf[n - 2]);  // бит QU
  // Слишком длинная метка и переполнение буфера.
  dns::QueryBuilder bad(buf, 20, 1, false);
  TEST_ASSERT_FALSE(bad.add("_services._dns-sd._udp.local", dns::kTypePtr, false));
  TEST_ASSERT_EQUAL(0, bad.length());
}

void test_dns_parse_mdns_response_with_compression() {
  Buf m;
  m.u16(0);
  m.u16(0x8400);
  m.u16(0);
  m.u16(3);
  m.u16(0);
  m.u16(1);
  // PTR _airplay._tcp.local -> "Living Room.TV"._airplay._tcp.local
  size_t type_off = m.size();
  m.label("_airplay");
  m.label("_tcp");
  size_t local_off = m.size();
  m.label("local");
  m.u8(0);
  size_t at = m.rr(dns::kTypePtr);
  size_t inst_off = m.size();
  m.label("Living Room.TV");
  m.ptr(uint16_t(type_off));
  m.fixLen(at);
  // SRV instance -> lr-tv.local:7000
  m.ptr(uint16_t(inst_off));
  at = m.rr(dns::kTypeSrv);
  m.u16(0);
  m.u16(0);
  m.u16(7000);
  size_t host_off = m.size();
  m.label("lr-tv");
  m.ptr(uint16_t(local_off));
  m.fixLen(at);
  // TXT
  m.ptr(uint16_t(inst_off));
  at = m.rr(dns::kTypeTxt);
  m.label("model=AppleTV11,1");
  m.u8(0);  // пустая строка пропускается
  m.label("rpMd=x");
  m.fixLen(at);
  // A lr-tv.local
  m.ptr(uint16_t(host_off));
  at = m.rr(dns::kTypeA);
  m.u32(0xC0A80132);
  m.fixLen(at);

  dns::Reader r;
  TEST_ASSERT_TRUE(r.begin(m.b.data(), m.size()));
  TEST_ASSERT_TRUE(r.response());
  dns::Record rec;
  TEST_ASSERT_TRUE(r.next(&rec));
  TEST_ASSERT_EQUAL(dns::kTypePtr, rec.type);
  TEST_ASSERT_EQUAL_STRING("_airplay._tcp.local", rec.name.text);
  TEST_ASSERT_EQUAL_STRING("Living Room.TV._airplay._tcp.local", rec.target.text);
  TEST_ASSERT_EQUAL(14, rec.target.first_label_len);
  TEST_ASSERT_TRUE(r.next(&rec));
  TEST_ASSERT_EQUAL(dns::kTypeSrv, rec.type);
  TEST_ASSERT_EQUAL(7000, rec.port);
  TEST_ASSERT_EQUAL_STRING("lr-tv.local", rec.target.text);
  TEST_ASSERT_TRUE(r.next(&rec));
  TEST_ASSERT_EQUAL(dns::kTypeTxt, rec.type);
  uint16_t pos = 0;
  const char* s;
  uint8_t n;
  TEST_ASSERT_TRUE(dns::txtNext(rec.rdata, rec.rdlen, &pos, &s, &n));
  TEST_ASSERT_EQUAL(17, n);
  TEST_ASSERT_EQUAL_INT(0, strncmp(s, "model=AppleTV11,1", n));
  TEST_ASSERT_TRUE(dns::txtNext(rec.rdata, rec.rdlen, &pos, &s, &n));
  TEST_ASSERT_EQUAL_INT(0, strncmp(s, "rpMd=x", n));
  TEST_ASSERT_FALSE(dns::txtNext(rec.rdata, rec.rdlen, &pos, &s, &n));
  TEST_ASSERT_TRUE(r.next(&rec));
  TEST_ASSERT_EQUAL(dns::kTypeA, rec.type);
  TEST_ASSERT_EQUAL_HEX32(0xC0A80132, rec.a);
  TEST_ASSERT_EQUAL_STRING("lr-tv.local", rec.name.text);
  TEST_ASSERT_FALSE(r.next(&rec));

  // Усечённый пакет: первая запись разбирается, дальше — остановка без выхода за границы.
  TEST_ASSERT_TRUE(r.begin(m.b.data(), at - 4));
  int count = 0;
  while (r.next(&rec)) count++;
  TEST_ASSERT_EQUAL(3, count);
}

void test_dns_rejects_pointer_loops_and_forward_pointers() {
  Buf m;
  m.u16(0);
  m.u16(0x8400);
  m.u16(0);
  m.u16(1);
  m.u16(0);
  m.u16(0);
  // Имя указывает само на себя.
  m.ptr(12);
  m.rr(dns::kTypeA);
  dns::Reader r;
  dns::Record rec;
  TEST_ASSERT_TRUE(r.begin(m.b.data(), m.size()));
  TEST_ASSERT_FALSE(r.next(&rec));
  // Указатель вперёд.
  Buf f;
  f.u16(0);
  f.u16(0x8400);
  f.u16(0);
  f.u16(1);
  f.u16(0);
  f.u16(0);
  f.ptr(40);
  f.rr(dns::kTypeA);
  for (int i = 0; i < 40; i++) f.u8(0);
  TEST_ASSERT_TRUE(r.begin(f.b.data(), f.size()));
  TEST_ASSERT_FALSE(r.next(&rec));
}

void test_dns_long_name_is_truncated_on_utf8_boundary() {
  Buf m;
  m.u16(0);
  m.u16(0x8400);
  m.u16(0);
  m.u16(1);
  m.u16(0);
  m.u16(0);
  std::string lbl;
  for (int i = 0; i < 30; i++) lbl += "\xD0\xB6";  // «ж» × 30 = 60 байт
  for (int i = 0; i < 3; i++) m.label(lbl.c_str());
  m.u8(0);
  size_t at = m.rr(dns::kTypeA);
  m.u32(1);
  m.fixLen(at);
  dns::Reader r;
  dns::Record rec;
  TEST_ASSERT_TRUE(r.begin(m.b.data(), m.size()));
  TEST_ASSERT_TRUE(r.next(&rec));
  TEST_ASSERT_TRUE(rec.name.truncated);
  size_t len = strlen(rec.name.text);
  TEST_ASSERT_TRUE(len < dns::kMaxName);
  // Последний байт — конец полного символа: «ж» = D0 B6.
  TEST_ASSERT_EQUAL_HEX8(0xB6, uint8_t(rec.name.text[len - 1]));
  TEST_ASSERT_EQUAL(60, rec.name.first_label_len);
}

void test_nbstat_query_and_parse() {
  uint8_t q[64];
  TEST_ASSERT_EQUAL(nbstat::kQueryLen, nbstat::buildQuery(q, sizeof(q), 0xBEEF));
  TEST_ASSERT_EQUAL(32, q[12]);
  TEST_ASSERT_EQUAL('C', q[13]);
  TEST_ASSERT_EQUAL('K', q[14]);
  TEST_ASSERT_EQUAL(0x21, q[47]);

  Buf m;
  m.u16(0xBEEF);
  m.u16(0x8400);
  m.u16(0);
  m.u16(1);
  m.u16(0);
  m.u16(0);
  m.u8(32);
  for (int i = 0; i < 32; i++) m.u8('A');
  m.u8(0);
  m.u16(0x21);
  m.u16(1);
  m.u32(0);
  size_t at = m.size();
  m.u16(0);
  m.u8(3);
  auto entry = [&](const char* name, uint8_t suffix, uint16_t flags) {
    char padded[15];
    memset(padded, ' ', 15);
    memcpy(padded, name, strlen(name));
    for (char c : padded) m.u8(uint8_t(c));
    m.u8(suffix);
    m.u16(flags);
  };
  entry("WORKGROUP", 0x00, 0x8400);
  entry("DESKTOP-AB12", 0x20, 0x0400);  // сервер — не имя компьютера
  entry("DESKTOP-AB12", 0x00, 0x0400);
  for (int i = 0; i < 6; i++) m.u8(0x11);
  m.fixLen(at);
  nbstat::Result res;
  TEST_ASSERT_TRUE(nbstat::parse(m.b.data(), m.size(), &res));
  TEST_ASSERT_EQUAL_STRING("DESKTOP-AB12", res.name);
  TEST_ASSERT_EQUAL_STRING("WORKGROUP", res.workgroup);
  // Обрезанный ответ не читает за границей.
  TEST_ASSERT_FALSE(nbstat::parse(m.b.data(), 40, &res));
}

void test_ssdp_build_and_parse() {
  char buf[256];
  size_t n = ssdp::buildMSearch(buf, sizeof(buf), "ssdp:all", 2);
  TEST_ASSERT_TRUE(n > 0);
  TEST_ASSERT_NOT_NULL(strstr(buf, "MX: 2\r\n"));
  TEST_ASSERT_NOT_NULL(strstr(buf, "ST: ssdp:all\r\n"));

  const char* resp =
      "HTTP/1.1 200 OK\r\n"
      "Cache-Control: max-age=1800\r\n"
      "location:  http://192.168.1.1:1900/rootDesc.xml \r\n"
      "Server: Linux/3.4 UPnP/1.0 MiniUPnPd/2.1\r\n"
      "ST: upnp:rootdevice\r\n"
      "\r\n";
  ssdp::Response r;
  TEST_ASSERT_TRUE(ssdp::parse(resp, strlen(resp), &r));
  TEST_ASSERT_EQUAL_STRING("http://192.168.1.1:1900/rootDesc.xml", r.location);
  TEST_ASSERT_EQUAL_STRING("Linux/3.4 UPnP/1.0 MiniUPnPd/2.1", r.server);
  TEST_ASSERT_EQUAL_STRING("upnp:rootdevice", r.st);
  TEST_ASSERT_FALSE(r.notify);

  const char* notify = "NOTIFY * HTTP/1.1\nHOST: 239.255.255.250:1900\nNT: urn:x\nLOCATION: http://10.0.0.5/d.xml\n\n";
  TEST_ASSERT_TRUE(ssdp::parse(notify, strlen(notify), &r));
  TEST_ASSERT_TRUE(r.notify);
  TEST_ASSERT_EQUAL_STRING("urn:x", r.st);

  const char* search = "M-SEARCH * HTTP/1.1\r\nLOCATION: http://x/\r\n\r\n";
  TEST_ASSERT_FALSE(ssdp::parse(search, strlen(search), &r));
  const char* no_loc = "HTTP/1.1 200 OK\r\nST: a\r\n\r\n";
  TEST_ASSERT_FALSE(ssdp::parse(no_loc, strlen(no_loc), &r));
}

static const char* const kUpnpTags[] = {"friendlyName", "manufacturer", "modelName", "deviceType"};

void test_xml_extract_chunks_namespaces_entities() {
  const char* doc =
      "HTTP/1.0 200 OK\r\nContent-Type: text/xml\r\n\r\n"
      "<?xml version=\"1.0\"?><!-- <friendlyName>no</friendlyName> -->"
      "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
      "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
      "<friendlyName>\n  Living   Room &amp; TV </friendlyName>"
      "<manufacturer a=\"x>y\">Samsung &#x416;&#1078;</manufacturer>"
      "<modelName/>"
      "<deviceList><device><friendlyName>Inner</friendlyName><modelName>UE55</modelName></device></deviceList>"
      "</device></root>";
  // Подаём по 1, 3 и 7 байт: результат не зависит от разбиения.
  for (size_t step : {size_t(1), size_t(3), size_t(7), strlen(doc)}) {
    XmlExtractor x;
    x.reset(kUpnpTags, 4);
    for (size_t i = 0; i < strlen(doc); i += step) {
      size_t n = strlen(doc) - i < step ? strlen(doc) - i : step;
      x.feed(doc + i, n);
    }
    TEST_ASSERT_EQUAL_STRING("Living Room & TV", x.value(0));
    TEST_ASSERT_EQUAL_STRING("Samsung \xD0\x96\xD0\xB6", x.value(1));
    TEST_ASSERT_EQUAL_STRING("UE55", x.value(2));  // пустой <modelName/> пропущен
    TEST_ASSERT_EQUAL_STRING("urn:schemas-upnp-org:device:MediaRenderer:1", x.value(3));
    TEST_ASSERT_TRUE(x.complete());
  }
}

static const char* const kWsdTags[] = {"Types", "XAddrs", "Computer"};

void test_xml_extract_prefixed_and_long_values() {
  std::string doc = "<soap:Envelope><soap:Body><wsd:ProbeMatches><wsd:ProbeMatch>"
                    "<wsd:Types>wsdp:Device pub:Computer</wsd:Types>"
                    "<wsd:XAddrs>http://192.168.1.20:5357/abc</wsd:XAddrs><pub:Computer>";
  for (int i = 0; i < 300; i++) doc += "N";
  doc += "</pub:Computer></wsd:ProbeMatch></wsd:ProbeMatches></soap:Body></soap:Envelope>";
  XmlExtractor x;
  x.reset(kWsdTags, 3);
  x.feed(doc.data(), doc.size());
  TEST_ASSERT_EQUAL_STRING("wsdp:Device pub:Computer", x.value(0));
  TEST_ASSERT_EQUAL_STRING("http://192.168.1.20:5357/abc", x.value(1));
  TEST_ASSERT_EQUAL(XmlExtractor::kMaxValue, strlen(x.value(2)));
  TEST_ASSERT_FALSE(x.has(7));
}

void test_url_parse() {
  uint32_t ip;
  uint16_t port;
  const char* path;
  TEST_ASSERT_TRUE(parseHttpUrl("http://192.168.1.1:1900/rootDesc.xml", &ip, &port, &path));
  TEST_ASSERT_EQUAL_HEX32(0xC0A80101, ip);
  TEST_ASSERT_EQUAL(1900, port);
  TEST_ASSERT_EQUAL_STRING("/rootDesc.xml", path);
  TEST_ASSERT_TRUE(parseHttpUrl("HTTP://10.0.0.2", &ip, &port, &path));
  TEST_ASSERT_EQUAL(80, port);
  TEST_ASSERT_EQUAL_STRING("/", path);
  TEST_ASSERT_FALSE(parseHttpUrl("https://10.0.0.2/", &ip, &port, &path));
  TEST_ASSERT_FALSE(parseHttpUrl("http://router.lan/", &ip, &port, &path));
  TEST_ASSERT_FALSE(parseHttpUrl("http://10.0.0.2:0/", &ip, &port, &path));
  TEST_ASSERT_FALSE(parseHttpUrl("http://10.0.0.2:99999/", &ip, &port, &path));
  TEST_ASSERT_FALSE(parseHttpUrl("http://10.0.0.2x/", &ip, &port, &path));
}

void test_text_helpers() {
  char buf[8];
  TEST_ASSERT_EQUAL(7, copyText(buf, sizeof(buf), "abc\x01" "defgh", 9));
  TEST_ASSERT_EQUAL_STRING("abc def", buf);
  // Обрезка посреди «ж» (D0 B6): 6 байт «abcde» + D0 → без D0.
  TEST_ASSERT_EQUAL(5, copyText(buf, 7, "abcde\xD0\xB6", 7));
  TEST_ASSERT_EQUAL_STRING("abcde", buf);
  char t[16] = "  hi there  ";
  trimSpaces(t);
  TEST_ASSERT_EQUAL_STRING("hi there", t);
  TEST_ASSERT_TRUE(equalsIgnoreCase("FriendlyName", "friendlyname"));
  TEST_ASSERT_FALSE(equalsIgnoreCase("Friendly", "friendlyname"));
  HashSet s;
  s.clear();
  TEST_ASSERT_TRUE(s.insert(fnv1aStr("a")));
  TEST_ASSERT_FALSE(s.insert(fnv1aStr("a")));
  TEST_ASSERT_TRUE(s.insert(fnv1aStr("b")));
  TEST_ASSERT_NOT_EQUAL(fnv1aStr("ab"), fnv1aStr("ba"));
  TEST_ASSERT_EQUAL(fnv1aStr("ab"), fnv1aStr("b", fnv1aStr("a")));
}

void test_parse_mac() {
  uint8_t m[6];
  TEST_ASSERT_TRUE(parseMac("60:01:94:Ab:cD:0f", m));
  TEST_ASSERT_EQUAL_HEX8(0x60, m[0]);
  TEST_ASSERT_EQUAL_HEX8(0xAB, m[3]);
  TEST_ASSERT_EQUAL_HEX8(0x0F, m[5]);
  TEST_ASSERT_FALSE(parseMac("60:01:94:ab:cd", m));
  TEST_ASSERT_FALSE(parseMac("60-01-94-ab-cd-0f", m));
  TEST_ASSERT_FALSE(parseMac("60:01:94:ab:cd:0f:", m));
  TEST_ASSERT_FALSE(parseMac("6:01:94:ab:cd:0f", m));
}

void runEnrichTests() {
  RUN_TEST(test_parse_mac);
  RUN_TEST(test_dns_query_and_reverse_name);
  RUN_TEST(test_dns_parse_mdns_response_with_compression);
  RUN_TEST(test_dns_rejects_pointer_loops_and_forward_pointers);
  RUN_TEST(test_dns_long_name_is_truncated_on_utf8_boundary);
  RUN_TEST(test_nbstat_query_and_parse);
  RUN_TEST(test_ssdp_build_and_parse);
  RUN_TEST(test_xml_extract_chunks_namespaces_entities);
  RUN_TEST(test_xml_extract_prefixed_and_long_values);
  RUN_TEST(test_url_parse);
  RUN_TEST(test_text_helpers);
}
