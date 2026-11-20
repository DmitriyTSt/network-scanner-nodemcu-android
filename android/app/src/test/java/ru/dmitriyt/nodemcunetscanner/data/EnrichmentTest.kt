package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EnrichmentTest {

    private fun fields(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `dns hostname is normalized and junk dropped`() {
        val e = EnrichmentParser.parse("dns", fields("""{"hostname":"Living-Room.lan."}"""))
        assertEquals(listOf(Enrichment.Name(NameKind.HOSTNAME, "Living-Room")), e.names)
        assertTrue(EnrichmentParser.parse("dns", fields("""{"hostname":"192-168-0-5.local"}""")).isEmpty)
        assertTrue(EnrichmentParser.parse("dns", fields("""{"hostname":"localhost"}""")).isEmpty)
        assertEquals("host", EnrichmentParser.hostname("host.home.arpa"))
        assertEquals("local", EnrichmentParser.hostname("local"))
    }

    @Test
    fun `mdns services txt and hostname`() {
        val e = EnrichmentParser.parse(
            "mdns",
            fields(
                """{"hostname":"MacBook-Pro.local","txt":{"model":"MacBookPro16,1","md":"0,1,2","fn":"Гостиная"},
                   "services":[{"type":"_airplay._tcp","name":"MacBook Pro — Дмитрий","port":7000},{"type":"_smb._tcp","name":""}]}""",
            ),
        )
        assertTrue(Enrichment.Name(NameKind.HOSTNAME, "MacBook-Pro") in e.names)
        assertTrue(Enrichment.Name(NameKind.FRIENDLY, "Гостиная") in e.names)
        assertTrue(Enrichment.Name(NameKind.SERVICE, "MacBook Pro — Дмитрий") in e.names)
        assertEquals(listOf(Enrichment.Attr(AttrKey.MODEL, "MacBookPro16,1")), e.attrs)  // md AirPlay — не модель
        assertEquals(Enrichment.Service("_airplay._tcp", "MacBook Pro — Дмитрий", 7000), e.services[0])
        assertNull(e.services[1].port)
    }

    @Test
    fun `netbios upnp and wsd`() {
        val nb = EnrichmentParser.parse("netbios", fields("""{"netbios_name":"HOME-PC","workgroup":"WORKGROUP"}"""))
        assertEquals(listOf(Enrichment.Name(NameKind.NETBIOS, "HOME-PC")), nb.names)
        assertEquals(listOf(Enrichment.Attr(AttrKey.WORKGROUP, "WORKGROUP")), nb.attrs)
        val up = EnrichmentParser.parse(
            "upnp",
            fields("""{"friendly_name":"RT-AX58U-1A2C","manufacturer":"ASUSTeK","model":"ASUS Wireless Router","model_number":"RT-AX58U","device_type":"urn:schemas-upnp-org:device:InternetGatewayDevice:1"}"""),
        )
        assertEquals(listOf(Enrichment.Name(NameKind.FRIENDLY, "RT-AX58U-1A2C")), up.names)
        assertEquals(4, up.attrs.size)
        val wsd = EnrichmentParser.parse("wsd", fields("""{"types":["wsdp:Device","pub:Computer"],"computer":"DESKTOP-AB12/Workgroup:HOME"}"""))
        assertTrue(Enrichment.Name(NameKind.COMPUTER, "DESKTOP-AB12") in wsd.names)
        assertTrue(Enrichment.Attr(AttrKey.WSD_TYPES, "wsdp:Device pub:Computer") in wsd.attrs)
        assertTrue(Enrichment.Attr(AttrKey.WORKGROUP, "HOME") in wsd.attrs)
        assertTrue(EnrichmentParser.parse("icmp", fields("""{"rtt_ms":1.0}""")).isEmpty)
    }
}

class RecognitionTest {

    private val recognizer = Recognizer.parse(File("src/main/assets/recognition_rules.json").readText())

    private var t = 0L

    private fun name(source: String, kind: String, value: String) = DeviceNameEntity(1, source, kind, value, ++t, ++t)
    private fun attr(source: String, key: String, value: String) = DeviceAttrEntity(1, source, key, value, ++t)
    private fun service(type: String) = DeviceServiceEntity(1, "mdns", type, "x", null, ++t)

    private fun facts(
        vendor: String? = null,
        gateway: Boolean = false,
        names: List<DeviceNameEntity> = emptyList(),
        services: List<DeviceServiceEntity> = emptyList(),
        attrs: List<DeviceAttrEntity> = emptyList(),
        ports: List<DevicePortEntity> = emptyList(),
    ) = DeviceFacts(vendor, false, gateway, names, services, attrs, ports)

    private fun port(n: Int, server: String? = null, title: String? = null, tlsOrg: String? = null) =
        DevicePortEntity(1, n, null, 0, 0, httpStatus = server?.let { 200 }, httpServer = server, httpTitle = title, tlsOrg = tlsOrg)

    @Test
    fun `ports and web probes are hints`() {
        // Только порт печати — принтер со средней уверенностью.
        val printer = recognizer.recognize(facts(ports = listOf(port(9100))))
        assertEquals("PRINTER", printer.type)
        assertEquals(Confidence.MEDIUM, printer.confidence)
        // Веб-интерфейс Synology — NAS с высокой.
        val nas = recognizer.recognize(facts(ports = listOf(port(5000, "nginx", "HOME-NAS - Synology NAS"), port(22))))
        assertEquals("NAS", nas.type)
        assertEquals(Confidence.HIGH, nas.confidence)
        assertTrue(recognizer.recognize(facts(ports = listOf(port(5001, tlsOrg = "Synology Inc.")))).type == "NAS")
        // SSH сам по себе — слабая подсказка, а Raspberry Pi с Home Assistant остаётся компьютером.
        assertEquals(Confidence.LOW, recognizer.recognize(facts(ports = listOf(port(22)))).confidence)
        val rpi = recognizer.recognize(facts(vendor = "Raspberry Pi Trading Ltd", ports = listOf(port(22), port(8123))))
        assertEquals("COMPUTER", rpi.type)
        // Порт сам не перебивает сильный признак: Mac с AirPlay остаётся ноутбуком.
        val mac = recognizer.recognize(
            facts(attrs = listOf(attr("mdns", AttrKey.MODEL, "MacBookPro16,1")), ports = listOf(port(7000, "AirTunes/960.13.1"))),
        )
        assertEquals("LAPTOP", mac.type)
    }

    @Test
    fun `rules file parses and every rule has a known type`() {
        val types = setOf("ROUTER", "PHONE", "LAPTOP", "COMPUTER", "TABLET", "TV", "PRINTER", "CAMERA", "SMART_HOME", "CONSOLE", "NAS", "OTHER")
        val rules = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(RuleSet.serializer(), File("src/main/assets/recognition_rules.json").readText()).rules
        assertTrue(rules.isNotEmpty())
        rules.forEach { assertTrue("${it.id}: ${it.type}", it.type in types) }
        assertEquals(rules.size, rules.map { it.id }.toSet().size)
    }

    @Test
    fun `router by gateway and upnp igd`() {
        val r = recognizer.recognize(
            facts(gateway = true, attrs = listOf(attr("upnp", AttrKey.DEVICE_TYPE, "urn:schemas-upnp-org:device:InternetGatewayDevice:1"))),
        )
        assertEquals("ROUTER", r.type)
        assertEquals(Confidence.HIGH, r.confidence)
        assertEquals(3, r.reasons.size)
        assertEquals(Confidence.MEDIUM, recognizer.recognize(facts(gateway = true)).confidence)
    }

    @Test
    fun `apple models`() {
        fun type(model: String) = recognizer.recognize(facts(attrs = listOf(attr("mdns", AttrKey.MODEL, model)))).type
        assertEquals("LAPTOP", type("MacBookPro16,1"))
        assertEquals("PHONE", type("iPhone14,5"))
        assertEquals("TV", type("AppleTV11,1"))
        assertEquals("COMPUTER", type("Macmini9,1"))
        val mac = recognizer.recognize(facts(attrs = listOf(attr("mdns", AttrKey.MODEL, "MacBookPro16,1"))))
        assertEquals("MacBookPro16,1", mac.model)
    }

    @Test
    fun `synology nas wins over windows-like signals`() {
        val r = recognizer.recognize(
            facts(
                vendor = "Synology Incorporated",
                names = listOf(name("netbios", NameKind.NETBIOS, "HOME-NAS")),
                attrs = listOf(
                    attr("wsd", AttrKey.WSD_TYPES, "wsdp:Device pub:Computer"),
                    attr("upnp", AttrKey.MODEL, "DS224+"),
                    attr("upnp", AttrKey.MODEL_NUMBER, "DS224+ 7.3-86009"),
                ),
            ),
        )
        assertEquals("NAS", r.type)
        assertEquals("DS224+", r.model)
    }

    @Test
    fun `yandex raspberry android windows tv printer`() {
        val yandex = recognizer.recognize(
            facts(services = listOf(service("_yandexio._tcp")), names = listOf(name("mdns", NameKind.HOSTNAME, "yandexmicro-LP00"))),
        )
        assertEquals("SMART_HOME", yandex.type)
        assertEquals("Яндекс Станция Мини", yandex.model)
        val rpi = recognizer.recognize(facts(vendor = "Raspberry Pi Trading Ltd", services = listOf(service("_workstation._tcp"))))
        assertEquals("COMPUTER", rpi.type)
        assertEquals("Raspberry Pi", rpi.model)
        assertEquals("PHONE", recognizer.recognize(facts(names = listOf(name("mdns", NameKind.HOSTNAME, "Android_X7Q2LRCJ")))).type)
        assertEquals("COMPUTER", recognizer.recognize(facts(attrs = listOf(attr("ssdp", AttrKey.SERVER, "Windows/10.0.19045 UPnP/1.0")))).type)
        val tv = recognizer.recognize(
            facts(attrs = listOf(attr("upnp", AttrKey.DEVICE_TYPE, "urn:schemas-upnp-org:device:MediaRenderer:1"), attr("upnp", AttrKey.MANUFACTURER, "Samsung Electronics"))),
        )
        assertEquals("TV", tv.type)
        assertEquals(Confidence.HIGH, tv.confidence)
        assertEquals("PRINTER", recognizer.recognize(facts(services = listOf(service("_ipp._tcp")))).type)
    }

    @Test
    fun `samsung tvs from real scan`() {
        val small = recognizer.recognize(
            facts(
                attrs = listOf(
                    attr("upnp", AttrKey.MANUFACTURER, "Samsung Electronics"),
                    attr("upnp", AttrKey.MODEL, "UE43N5000"),
                    attr("upnp", AttrKey.MODEL_NUMBER, "AllShare1.0"),
                    attr("upnp", AttrKey.DEVICE_TYPE, "urn:samsung.com:device:ScreenSharing:1"),
                ),
            ),
        )
        assertEquals("TV", small.type)
        assertEquals(Confidence.HIGH, small.confidence)
        assertEquals("UE43N5000", small.model)
        val big = recognizer.recognize(
            facts(
                attrs = listOf(
                    attr("upnp", AttrKey.MODEL, "UE55CU7100UXRU"),
                    attr("upnp", AttrKey.MODEL_NUMBER, "1.0"),
                    attr("upnp", AttrKey.DEVICE_TYPE, "urn:dial-multiscreen-org:device:dialreceiver:1"),
                ),
            ),
        )
        assertEquals("TV", big.type)
        assertEquals("UE55CU7100UXRU", big.model)
        val router = recognizer.recognize(
            facts(attrs = listOf(attr("upnp", AttrKey.MODEL, "ASUS Wireless Router"), attr("upnp", AttrKey.MODEL_NUMBER, "RT-AX58U"))),
        )
        assertEquals("RT-AX58U", router.model)
    }

    @Test
    fun `nothing known gives no type`() {
        val r = recognizer.recognize(facts(vendor = "Unknown Corp"))
        assertNull(r.type)
        assertNull(r.confidence)
        assertTrue(r.reasons.isEmpty())
    }

    @Test
    fun `name priority`() {
        val names = listOf(
            name("dns", NameKind.HOSTNAME, "dns-name"),
            name("netbios", NameKind.NETBIOS, "HOME-PC"),
            name("upnp", NameKind.FRIENDLY, "HMS (HOME-PC)"),
        )
        assertEquals("HMS (HOME-PC)", NameChooser.pick(names)!!.value)
        // friendlyName медиасервера уступает имени хоста.
        val media = listOf(attr("upnp", AttrKey.DEVICE_TYPE, "urn:schemas-upnp-org:device:MediaServer:1"))
        assertEquals("HOME-PC", NameChooser.pick(names, media)!!.value)
        assertEquals("dns-name", NameChooser.pick(names.take(1))!!.value)
        // Общее имя mDNS «Android» уступает конкретному имени DNS.
        val phone = listOf(name("mdns", NameKind.HOSTNAME, "Android"), name("dns", NameKind.HOSTNAME, "Galaxy-A52"))
        assertEquals("Galaxy-A52", NameChooser.pick(phone)!!.value)
        assertEquals("Android", NameChooser.pick(phone.take(1))!!.value)
        assertNull(NameChooser.pick(emptyList()))
    }

    @Test
    fun `uuid and hash names lose to readable ones`() {
        // Raspberry Pi с Home Assistant из реального полного скана: цель SRV `_home-assistant._tcp` —
        // `<uuid>.local`, и это самое свежее mDNS-имя хоста.
        val rpi = listOf(
            name("dns", NameKind.HOSTNAME, "HOME-RPi-eth"),
            name("dns", NameKind.HOSTNAME, "home-rpi"),
            name("mdns", NameKind.HOSTNAME, "home-rpi"),
            name("mdns", NameKind.SERVICE, "home-rpi [dc:a6:32:00:00:01]"),
            name("mdns", NameKind.HOSTNAME, "ad03b8c8643441f88f316d53df896c74"),
            name("mdns", NameKind.SERVICE, "Home Assistant"),
        )
        assertEquals(AutoName("home-rpi", "mdns", NameKind.HOSTNAME), NameChooser.pick(rpi))
        // UUID с дефисами тоже уступает — даже имени DNS ниже по приоритету.
        val cast = listOf(
            name("dns", NameKind.HOSTNAME, "living-room"),
            name("mdns", NameKind.HOSTNAME, "8f8f2c1e-3b4a-4d5e-9f60-a1b2c3d4e5f6"),
        )
        assertEquals("living-room", NameChooser.pick(cast)!!.value)
        // Общее имя всё же понятнее хэша; если других нет — показывается хэш.
        val generic = listOf(name("mdns", NameKind.HOSTNAME, "ad03b8c8643441f88f316d53df896c74"), name("dns", NameKind.HOSTNAME, "Android"))
        assertEquals("Android", NameChooser.pick(generic)!!.value)
        assertEquals("ad03b8c8643441f88f316d53df896c74", NameChooser.pick(generic.take(1))!!.value)
        // Короткие hex-фрагменты и MAC в имени не делают его машинным.
        assertFalse(NameChooser.opaque("home-rpi [dc:a6:32:00:00:01]"))
        assertFalse(NameChooser.opaque("ESP-1A2B3C"))
        assertFalse(NameChooser.opaque("Living Room"))
        assertTrue(NameChooser.opaque("Chromecast-Ultra-8f8f2c1e3b4a4d5e9f60a1b2c3d4e5f6"))
    }
}
