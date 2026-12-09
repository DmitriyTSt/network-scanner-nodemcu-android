package ru.dmitriyt.nodemcunetscanner.demo

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import ru.dmitriyt.nodemcunetscanner.data.EnrichmentParser
import ru.dmitriyt.nodemcunetscanner.data.HistoryDao
import ru.dmitriyt.nodemcunetscanner.data.PopularPorts
import ru.dmitriyt.nodemcunetscanner.data.PortDetails
import ru.dmitriyt.nodemcunetscanner.data.PortScanEntity
import ru.dmitriyt.nodemcunetscanner.data.ScanEntity
import ru.dmitriyt.nodemcunetscanner.data.ScanRecordMode
import ru.dmitriyt.nodemcunetscanner.data.ScanRecordStatus
import ru.dmitriyt.nodemcunetscanner.session.PortProfile
import java.util.Calendar

/**
 * Выдуманная домашняя сеть для скриншотов README. Наблюдения записаны так, как их присылает
 * прошивка (`device_info`, docs/protocol.md §7), и проходят через настоящие [EnrichmentParser],
 * OUI-базу и правила распознавания: тип, производитель и имя на экране вычисляет приложение.
 * MAC — с реальными OUI-префиксами производителей и выдуманными хвостами.
 */
internal object DemoData {
    const val SSID = "Demo-Home"
    const val SUBNET = "192.168.0.0/24"
    const val MASK = "255.255.255.0"
    const val GATEWAY = "192.168.0.1"
    const val BOARD_IP = "192.168.0.57"
    const val BOARD_MAC = "fc:e8:c0:4d:19:a2"
    const val ROUTER_BSSID = "f8:d1:11:3a:52:c5"

    /** Устройство для скриншота карточки. */
    const val CARD_IP = "192.168.0.21"

    class Port(val port: Int, val guess: String, val details: PortDetails? = null)

    class Host(
        val ip: String,
        val mac: String?,
        val rttMs: Double?,
        val infos: List<Pair<String, JsonObject>> = emptyList(),
        val ports: List<Port> = emptyList(),
        val inFirstScan: Boolean = true,
        val inLastScan: Boolean = true,
    )

    private fun dns(hostname: String) = "dns" to buildJsonObject { put("hostname", hostname) }

    private fun ssdp(server: String) = "ssdp" to buildJsonObject { put("server", server) }

    private fun netbios(name: String, workgroup: String) = "netbios" to buildJsonObject {
        put("netbios_name", name)
        put("workgroup", workgroup)
    }

    private fun upnp(friendly: String, manufacturer: String, model: String, number: String, type: String) = "upnp" to buildJsonObject {
        put("friendly_name", friendly)
        put("manufacturer", manufacturer)
        put("model", model)
        put("model_number", number)
        put("device_type", type)
    }

    private fun wsd(types: List<String>, computer: String? = null) = "wsd" to buildJsonObject {
        putJsonArray("types") { types.forEach { add(JsonPrimitive(it)) } }
        if (computer != null) put("computer", computer)
    }

    private class Svc(val type: String, val name: String, val port: Int)

    private fun mdns(hostname: String?, services: List<Svc> = emptyList(), txt: Map<String, String> = emptyMap()) = "mdns" to buildJsonObject {
        if (hostname != null) put("hostname", hostname)
        if (services.isNotEmpty()) {
            putJsonArray("services") {
                services.forEach { s ->
                    addJsonObject {
                        put("type", s.type)
                        put("name", s.name)
                        put("port", s.port)
                    }
                }
            }
        }
        if (txt.isNotEmpty()) putJsonObject("txt") { txt.forEach { (k, v) -> put(k, v) } }
    }

    private const val LG_TV = "[LG] webOS TV OLED55C3"
    private const val HP_PRINTER = "HP LaserJet MFP M140we (5C8A3B)"

    val home = listOf(
        Host(
            "192.168.0.1", "f8:d1:11:3a:52:c4", 2.1,
            listOf(
                ssdp("Linux/4.4 UPnP/1.0 MiniUPnPd/2.2"),
                upnp("Archer AX55", "TP-Link", "Archer AX55", "1.0", "urn:schemas-upnp-org:device:InternetGatewayDevice:2"),
            ),
        ),
        Host(
            "192.168.0.10", "fc:e2:6c:81:0b:37", 4.8,
            listOf(
                mdns(
                    "Anna-MacBook-Air.local",
                    listOf(Svc("_companion-link._tcp", "Anna's MacBook Air", 49380)),
                    mapOf("model" to "MacBookAir10,1"),
                ),
                dns("Anna-MacBook-Air.lan"),
            ),
        ),
        Host(
            "192.168.0.14", "5a:3f:8c:12:e4:71", 38.6,
            listOf(
                mdns(
                    "Annas-iPhone.local",
                    listOf(Svc("_companion-link._tcp", "Anna's iPhone", 49420)),
                    mapOf("model" to "iPhone15,4"),
                ),
            ),
        ),
        Host(
            CARD_IP, "f8:01:b4:6e:2a:93", 6.3,
            listOf(
                ssdp("WebOS/1.5 UPnP/1.0 webOSTV/1.0"),
                upnp(LG_TV, "LG Electronics", "OLED55C3RLA", "55C3", "urn:schemas-upnp-org:device:MediaRenderer:1"),
                mdns(
                    "LGwebOSTV.local",
                    listOf(Svc("_airplay._tcp", LG_TV, 7000), Svc("_hap._tcp", LG_TV, 7000)),
                ),
                dns("LGwebOSTV.lan"),
            ),
            ports = listOf(
                Port(3000, "http-alt", PortDetails(httpStatus = 200)),
                Port(7000, "airplay", PortDetails(httpStatus = 403, httpServer = "AirTunes/377.40.00")),
                Port(49152, "upnp", PortDetails(httpStatus = 404, httpServer = "WebOS/1.5 UPnP/1.0 webOSTV/1.0")),
            ),
        ),
        Host(
            "192.168.0.30", "e8:d8:d1:5c:8a:3b", 3.4,
            listOf(
                mdns(
                    "HP5C8A3B.local",
                    listOf(Svc("_ipp._tcp", HP_PRINTER, 631), Svc("_pdl-datastream._tcp", HP_PRINTER, 9100), Svc("_http._tcp", HP_PRINTER, 80)),
                    mapOf("ty" to "HP LaserJet MFP M140we", "usb_mfg" to "HP"),
                ),
                wsd(listOf("wsdp:Device", "wprt:PrintDeviceType")),
            ),
        ),
        Host(
            "192.168.0.42", "d8:3a:dd:4f:07:9e", 3.9,
            listOf(
                mdns("homeassistant.local", listOf(Svc("_home-assistant._tcp", "Home", 8123))),
                dns("homeassistant.lan"),
            ),
        ),
        Host(
            "192.168.0.55", "f8:8f:ca:27:b1:6d", 7.7,
            listOf(
                mdns(
                    "6f1c2e9a3b4d5e6f7a8b9c0d1e2f3a4b.local",
                    listOf(Svc("_googlecast._tcp", "Chromecast-6f1c2e9a3b4d5e6f7a8b9c0d1e2f3a4b", 8009)),
                    mapOf("fn" to "Спальня", "md" to "Chromecast"),
                ),
            ),
        ),
        Host(
            "192.168.0.63", "d8:bb:c1:93:6a:0e", 1.8,
            listOf(
                netbios("DESKTOP-K7M2Q9P", "WORKGROUP"),
                wsd(listOf("wsdp:Device", "pub:Computer"), "DESKTOP-K7M2Q9P/Workgroup:WORKGROUP"),
                dns("DESKTOP-K7M2Q9P.lan"),
            ),
        ),
        Host("192.168.0.77", "fc:0f:e6:3d:88:51", 5.2, listOf(dns("PS5-418.lan")), inFirstScan = false),
        Host("192.168.0.88", "8a:41:f2:6b:c0:13", 45.0, listOf(dns("Galaxy-S23.lan")), inLastScan = false),
        Host("192.168.0.95", "fc:b4:67:22:9d:e1", 11.2),
    )

    /** Другие сети в истории главного экрана: только MAC/IP. */
    private val dacha = listOf(
        Host("192.168.1.1", "50:ff:20:1a:7c:02", 1.9, listOf(dns("Keenetic-1702.lan"))),
        Host("192.168.1.33", "fc:e2:6c:81:0b:37", 6.1),
        Host("192.168.1.40", "fc:b4:67:61:a0:5c", 12.4),
        Host("192.168.1.41", "fc:b4:67:61:a2:18", 14.0),
    )

    private val parents = listOf(
        Host("192.168.31.1", "64:64:4a:8e:31:07", 2.5),
        Host("192.168.31.20", "e8:d8:d1:02:44:9f", 4.4),
        Host("192.168.31.36", "f8:01:b4:12:7d:60", 7.9),
        Host("192.168.31.102", "7e:2a:91:d4:05:3b", 52.0),
        Host("192.168.31.140", "fc:e2:6c:33:9a:10", 5.5),
        Host("192.168.31.141", "f8:8f:ca:58:0e:24", 8.8),
    )

    /** Сегодня в [hour]:[minute] минус [daysAgo] дней. */
    private fun at(daysAgo: Int, hour: Int, minute: Int): Long = Calendar.getInstance().run {
        add(Calendar.DAY_OF_YEAR, -daysAgo)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /** Записывает историю в базу; возвращает ID демо-сети и ID устройства по IP. */
    suspend fun seed(dao: HistoryDao): Pair<Long, Map<String, Long>> {
        scan(dao, "Parents-WiFi", "192.168.31.0/24", "192.168.31.1", parents, at(16, 19, 5), ScanRecordMode.QUICK, ScanRecordStatus.CANCELLED)
        scan(dao, "Dacha", "192.168.1.0/24", "192.168.1.1", dacha, at(9, 14, 20), ScanRecordMode.QUICK, ScanRecordStatus.DONE)
        scan(dao, SSID, SUBNET, GATEWAY, home.filter { it.inFirstScan }, at(3, 21, 12), ScanRecordMode.FULL, ScanRecordStatus.DONE)
        val (networkId, ids) = scan(dao, SSID, SUBNET, GATEWAY, home.filter { it.inLastScan }, at(0, 11, 42), ScanRecordMode.FULL, ScanRecordStatus.DONE)
        home.filter { it.ports.isNotEmpty() }.forEach { h -> ports(dao, ids.getValue(h.ip), h.ports, at(0, 11, 47)) }
        return networkId to ids
    }

    private suspend fun scan(
        dao: HistoryDao,
        ssid: String,
        subnet: String,
        gateway: String,
        hosts: List<Host>,
        startedAt: Long,
        mode: ScanRecordMode,
        status: ScanRecordStatus,
    ): Pair<Long, Map<String, Long>> {
        val networkId = dao.ensureNetwork(ssid, subnet)
        dao.setGateway(networkId, gateway)
        val scanId = dao.insertScan(
            ScanEntity(networkId = networkId, requestId = "demo-$startedAt", startedAt = startedAt, status = ScanRecordStatus.RUNNING, mode = mode),
        )
        var t = startedAt + 1_200
        val ids = LinkedHashMap<String, Long>()
        hosts.forEach { h ->
            ids[h.ip] = dao.recordFound(networkId, scanId, h.mac, h.ip, h.rttMs, t)
            t += 150
        }
        hosts.forEach { h ->
            h.infos.forEach { (source, fields) ->
                dao.recordInfo(networkId, scanId, h.mac, h.ip, source, EnrichmentParser.parse(source, fields), t)
                t += 400
            }
        }
        dao.finishScan(scanId, status, startedAt + 31_000, null)
        return networkId to ids
    }

    private suspend fun ports(dao: HistoryDao, deviceId: Long, open: List<Port>, startedAt: Long) {
        val id = dao.insertPortScan(
            PortScanEntity(
                deviceId = deviceId,
                requestId = "demo-ports",
                startedAt = startedAt,
                profile = PortProfile.POPULAR,
                fromPort = 0,
                toPort = 0,
                status = ScanRecordStatus.RUNNING,
            ),
        )
        open.forEach { p ->
            dao.recordOpenPort(deviceId, p.port, p.guess, startedAt + 300)
            p.details?.let { dao.recordPortDetails(deviceId, p.port, it, startedAt + 900) }
        }
        val total = PopularPorts.PORTS.size
        dao.finishPortScan(id, ScanRecordStatus.DONE, startedAt + 1_400, total, open.size, total - open.size, 0, 0, null)
    }
}
