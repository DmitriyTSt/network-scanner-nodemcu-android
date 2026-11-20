package ru.dmitriyt.nodemcunetscanner.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BoardSessionTest {

    private class FakeLink : BoardLink {
        private val incoming = Channel<LinkFrame>(Channel.UNLIMITED)
        override val frames: Flow<LinkFrame> = incoming.receiveAsFlow()
        val sent = mutableListOf<JsonObject>()
        var closed = false
        var respond: FakeLink.(name: String, id: String, data: JsonObject) -> Unit = { _, _, _ -> }

        override suspend fun send(line: String) {
            val obj = Json.parseToJsonElement(line).jsonObject
            sent += obj
            respond(obj.str("name"), obj.str("id"), obj["data"]!!.jsonObject)
        }

        override fun close() {
            closed = true
            incoming.close()
        }

        fun emit(name: String, id: String?, data: String = "{}") {
            val idPart = if (id != null) ""","id":"$id"""" else ""
            incoming.trySend(LinkFrame.Line("""{"v":1,"type":"event","name":"$name"$idPart,"data":$data}"""))
        }

        fun noise(text: String) = incoming.trySend(LinkFrame.Line(text))

        fun lastId(name: String): String = sent.last { it.str("name") == name }.str("id")

        private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    }

    /** Плата, которая отвечает на hello и wifi_status. */
    private fun FakeLink.standardBoard(wifiConnected: Boolean = false, caps: String = "\"wifi_scan\",\"ping\"") {
        respond = { name, id, _ ->
            when (name) {
                "hello" -> emit(
                    "result",
                    id,
                    """{"protocol":1,"firmware":"0.2.0","board":"esp8266","ready":true,"capabilities":[$caps]}""",
                )
                "wifi_status" -> emit(
                    "result",
                    id,
                    if (wifiConnected) WIFI_JSON.replace("\"state\":\"connected\"", "\"connected\":true") else """{"connected":false}""",
                )
                "cancel" -> emit("result", id)
            }
        }
    }

    private val logs = mutableListOf<String>()

    private fun TestScope.newSession() = BoardSession(backgroundScope, log = { logs += it })

    @Test
    fun `handshake leads to wifi selection`() = runTest {
        val s = newSession()
        val link = FakeLink().apply { standardBoard() }
        link.noise("\u0000rl\u0001garbage")
        s.attach(link)
        runCurrent()
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, s.state.value.phase)
        assertEquals("0.2.0", s.state.value.board?.firmware)
        assertTrue(s.state.value.board!!.canScanWifi)
        assertNull(s.state.value.usbProblem)
    }

    @Test
    fun `handshake retries then reports no response`() = runTest {
        val s = newSession()
        val link = FakeLink()
        s.attach(link)
        runCurrent()
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(2, link.sent.count { it["name"].toString() == "\"hello\"" })
        advanceTimeBy(4_200)
        runCurrent()
        assertEquals(3, link.sent.size)
        assertEquals(UsbProblem.NoResponse, s.state.value.usbProblem)
        assertEquals(Phase.HANDSHAKE, s.state.value.phase)
    }

    @Test
    fun `handshake succeeds on second attempt`() = runTest {
        val s = newSession()
        val link = FakeLink()
        var hellos = 0
        link.respond = { name, id, _ ->
            if (name == "hello" && ++hellos == 2) emit("result", id, """{"protocol":1,"firmware":"0.1.0","board":"esp8266"}""")
            if (name == "wifi_status") emit("result", id, """{"connected":false}""")
        }
        s.attach(link)
        runCurrent()
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, s.state.value.phase)
    }

    @Test
    fun `protocol mismatch blocks network commands`() = runTest {
        val s = newSession()
        val link = FakeLink()
        link.respond = { name, id, _ -> if (name == "hello") emit("result", id, """{"protocol":0,"firmware":"0.0.9"}""") }
        s.attach(link)
        runCurrent()
        assertEquals(UsbProblem.ProtocolMismatch("0.0.9"), s.state.value.usbProblem)
        assertFalse(s.connectWifi("x", "y"))
    }

    @Test
    fun `wifi connect success and password never logged`() = runTest {
        val s = newSession()
        val link = FakeLink().apply { standardBoard() }
        s.attach(link)
        runCurrent()
        assertTrue(s.connectWifi("HomeWiFi", "secret-pass-42"))
        runCurrent()
        assertEquals(Phase.WIFI_CONNECTING, s.state.value.phase)
        val id = link.lastId("wifi_connect")
        link.emit("wifi_state", id, """{"state":"connecting"}""")
        advanceTimeBy(1_900)
        link.emit("heartbeat", id, """{"state":"running"}""")
        advanceTimeBy(1_900)
        link.emit("done", id, WIFI_JSON)
        runCurrent()
        val st = s.state.value
        assertEquals(Phase.READY, st.phase)
        assertEquals("192.168.1.34", st.wifi?.ip)
        assertEquals(listOf("192.168.1.1"), st.wifi?.dns)
        assertEquals(254L, st.wifi?.hostCount)
        assertTrue(logs.none { it.contains("secret-pass-42") })
        assertTrue(logs.any { it.contains("\"password\":\"***\"") })
    }

    @Test
    fun `wifi auth error is a wifi problem not usb problem`() = runTest {
        val s = newSession()
        val link = FakeLink().apply { standardBoard() }
        s.attach(link)
        runCurrent()
        s.connectWifi("HomeWiFi", "wrong")
        runCurrent()
        link.emit("error", link.lastId("wifi_connect"), """{"code":"WIFI_AUTH_FAILED","message":"m","retryable":true}""")
        runCurrent()
        val st = s.state.value
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, st.phase)
        assertEquals("WIFI_AUTH_FAILED", st.wifiProblem?.code)
        assertNull(st.usbProblem)
    }

    @Test
    fun `scan streams devices before done`() = runTest {
        val s = connectedSession()
        val link = currentLink
        assertTrue(s.startScan())
        runCurrent()
        val id = link.lastId("scan_start")
        link.emit("progress", id, """{"stage":"discovery","completed":10,"total":254}""")
        link.emit("device_found", id, """{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"arp"}""")
        link.emit("device_found", id, """{"mac":"02:11:22:33:44:66","ip":"192.168.1.5","source":"arp"}""")
        runCurrent()
        var st = s.state.value
        assertEquals(Phase.SCANNING, st.phase)
        assertEquals(listOf("192.168.1.5", "192.168.1.50"), st.scan!!.devices.map { it.ip })
        assertEquals(10, st.scan!!.completed)
        link.emit("device_info", id, """{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"icmp","fields":{"rtt_ms":4.1}}""")
        link.emit("done", id, """{"devices":2,"completed":true}""")
        runCurrent()
        st = s.state.value
        assertEquals(Phase.READY, st.phase)
        assertEquals(ScanStatus.DONE, st.scan!!.status)
        assertEquals(4.1, st.scan!!.devices.last().rttMs!!, 0.001)
        assertFalse(st.scan!!.partial)
    }

    @Test
    fun `cancel keeps partial result and returns to ready`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startScan()
        runCurrent()
        val id = link.lastId("scan_start")
        link.emit("device_found", id, """{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"arp"}""")
        runCurrent()
        s.cancelOperation()
        runCurrent()
        val cancel = link.sent.last()
        assertEquals(id, cancel["data"]!!.jsonObject["target_id"]!!.jsonPrimitive.content)
        assertTrue(s.state.value.scan!!.cancelRequested)
        link.emit("cancelled", id, """{"checked":42}""")
        runCurrent()
        val st = s.state.value
        assertEquals(Phase.READY, st.phase)
        assertEquals(ScanStatus.CANCELLED, st.scan!!.status)
        assertTrue(st.scan!!.partial)
        assertEquals(1, st.scan!!.devices.size)
        assertTrue(s.startScan())
    }

    @Test
    fun `silence during scan ends with timeout and new handshake`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startScan()
        runCurrent()
        val hellosBefore = link.sent.count { it["name"].toString() == "\"hello\"" }
        advanceTimeBy(6_100)
        runCurrent()
        val st = s.state.value
        assertEquals(ScanStatus.FAILED, st.scan!!.status)
        assertEquals("USB_TIMEOUT", st.scan!!.failureCode)
        assertTrue(link.sent.count { it["name"].toString() == "\"hello\"" } > hellosBefore)
    }

    @Test
    fun `heartbeat keeps long scan alive`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startScan()
        runCurrent()
        val id = link.lastId("scan_start")
        repeat(10) {
            advanceTimeBy(2_000)
            link.emit("heartbeat", id, """{"state":"running"}""")
            runCurrent()
        }
        assertEquals(ScanStatus.RUNNING, s.state.value.scan!!.status)
    }

    @Test
    fun `usb detach keeps partial devices and stale ids are ignored after reconnect`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startScan()
        runCurrent()
        val oldId = link.lastId("scan_start")
        link.emit("device_found", oldId, """{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"arp"}""")
        runCurrent()
        s.detach()
        runCurrent()
        var st = s.state.value
        assertEquals(Phase.NO_USB, st.phase)
        assertEquals(UsbProblem.Disconnected, st.usbProblem)
        assertEquals(ScanStatus.FAILED, st.scan!!.status)
        assertEquals("USB_DISCONNECTED", st.scan!!.failureCode)
        assertEquals(1, st.scan!!.devices.size)
        assertTrue(link.closed)

        val link2 = FakeLink().apply { standardBoard(wifiConnected = true) }
        s.attach(link2)
        runCurrent()
        assertEquals(Phase.READY, s.state.value.phase)
        link2.emit("device_found", oldId, """{"mac":"02:00:00:00:00:99","ip":"192.168.1.99","source":"arp"}""")
        runCurrent()
        st = s.state.value
        assertEquals(1, st.scan!!.devices.size)
        assertFalse(link2.sent.first()["id"].toString() == link.sent.first()["id"].toString())
    }

    @Test
    fun `board reboot triggers new handshake`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startScan()
        runCurrent()
        link.respond = { name, id, _ ->
            if (name == "hello") emit("result", id, """{"protocol":1,"firmware":"0.1.0","board":"esp8266"}""")
            if (name == "wifi_status") emit("result", id, """{"connected":false}""")
        }
        link.emit("boot", null, """{"firmware":"0.1.0","reset_reason":"Power On"}""")
        runCurrent()
        val st = s.state.value
        assertEquals(ScanStatus.FAILED, st.scan!!.status)
        assertEquals("BOARD_REBOOTED", st.scan!!.failureCode)
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, st.phase)
        assertEquals(UsbProblem.BoardRebooted, st.usbProblem)
    }

    @Test
    fun `wifi lost during scan`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startScan()
        runCurrent()
        val id = link.lastId("scan_start")
        link.emit("wifi_lost", null)
        link.emit("error", id, """{"code":"WIFI_LOST","message":"lost","retryable":true}""")
        runCurrent()
        val st = s.state.value
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, st.phase)
        assertNull(st.wifi)
        assertEquals("WIFI_LOST", st.wifiProblem?.code)
        assertTrue(st.scan!!.partial)
    }

    @Test
    fun `wifi scan merges networks by ssid and blocks other operations`() = runTest {
        val s = newSession()
        val link = FakeLink().apply { standardBoard() }
        s.attach(link)
        runCurrent()
        assertTrue(s.scanWifi())
        runCurrent()
        assertEquals(WifiScanStatus.RUNNING, s.state.value.wifiScan?.status)
        assertFalse(s.scanWifi())
        val id = link.lastId("wifi_scan")
        link.emit("wifi_network", id, """{"ssid":"Weak","rssi":-80,"channel":1,"auth":"open"}""")
        link.emit("wifi_network", id, """{"ssid":"Home","rssi":-60,"channel":5,"auth":"wpa2"}""")
        link.emit("wifi_network", id, """{"ssid":"Home","rssi":-45,"channel":5,"auth":"wpa2"}""")
        link.emit("wifi_network", id, """{"ssid":"Home","rssi":-70,"channel":11,"auth":"wpa2"}""")
        link.emit("done", id, """{"count":4}""")
        runCurrent()
        val ws = s.state.value.wifiScan!!
        assertEquals(WifiScanStatus.DONE, ws.status)
        assertEquals(listOf("Home" to -45, "Weak" to -80), ws.networks.map { it.ssid to it.rssi })
        assertFalse(ws.networks.last().secure)
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, s.state.value.phase)
    }

    @Test
    fun `connect during wifi scan cancels the scan first`() = runTest {
        val s = newSession()
        val link = FakeLink().apply { standardBoard() }
        s.attach(link)
        runCurrent()
        s.scanWifi()
        runCurrent()
        val scanId = link.lastId("wifi_scan")
        assertTrue(s.connectWifi("Home", "pw"))
        runCurrent()
        val names = link.sent.map { it["name"].toString().trim('"') }
        assertEquals(listOf("wifi_scan", "cancel", "wifi_connect"), names.takeLast(3))
        assertEquals(scanId, link.sent[link.sent.size - 2]["data"]!!.jsonObject["target_id"]!!.jsonPrimitive.content)
        assertEquals(Phase.WIFI_CONNECTING, s.state.value.phase)
        assertEquals(WifiScanStatus.DONE, s.state.value.wifiScan?.status)
    }

    @Test
    fun `old firmware without wifi_scan`() = runTest {
        val s = newSession()
        val link = FakeLink()
        link.respond = { name, id, _ ->
            when (name) {
                "hello" -> emit("result", id, """{"protocol":1,"firmware":"0.1.0","board":"esp8266"}""")
                "wifi_status" -> emit("result", id, """{"connected":false}""")
                "wifi_scan" -> emit("error", id, """{"code":"INVALID_COMMAND","message":"Unknown command","retryable":false}""")
            }
        }
        s.attach(link)
        runCurrent()
        assertFalse(s.state.value.board!!.canScanWifi)
        s.scanWifi()
        runCurrent()
        assertEquals(WifiScanStatus.UNSUPPORTED, s.state.value.wifiScan?.status)
        assertTrue(s.connectWifi("Home", "pw"))
    }

    @Test
    fun `scan refused when not ready`() = runTest {
        val s = newSession()
        assertFalse(s.startScan())
        val link = FakeLink().apply { standardBoard() }
        s.attach(link)
        runCurrent()
        assertFalse(s.startScan())
    }

    @Test
    fun `ping streams samples and summary`() = runTest {
        val s = connectedSession()
        val link = currentLink
        assertTrue(s.startPing("192.168.1.50"))
        runCurrent()
        assertEquals(Phase.PINGING, s.state.value.phase)
        val cmd = link.sent.last { it["name"]!!.jsonPrimitive.content == "ping_start" }
        val data = cmd["data"]!!.jsonObject
        assertEquals("192.168.1.50", data["ip"]!!.jsonPrimitive.content)
        assertEquals("4", data["count"]!!.jsonPrimitive.content)
        assertEquals("1000", data["interval_ms"]!!.jsonPrimitive.content)
        assertEquals("1000", data["timeout_ms"]!!.jsonPrimitive.content)
        // Во время ping другие длительные операции не стартуют.
        assertFalse(s.startScan())
        val id = link.lastId("ping_start")
        link.emit("ping_sample", id, """{"seq":1,"status":"reply","rtt_ms":8.4}""")
        link.emit("ping_sample", id, """{"seq":2,"status":"timeout"}""")
        runCurrent()
        assertEquals(listOf(PingSample(1, 8.4), PingSample(2, null)), s.state.value.ping!!.samples)
        link.emit("done", id, """{"sent":4,"received":3,"loss_percent":25,"rtt_min_ms":7.9,"rtt_avg_ms":8.7,"rtt_max_ms":9.5}""")
        runCurrent()
        val st = s.state.value
        assertEquals(Phase.READY, st.phase)
        assertEquals(PingStatus.DONE, st.ping!!.status)
        assertEquals(PingSummary(4, 3, 25, 7.9, 8.7, 9.5), st.ping!!.summary)
    }

    @Test
    fun `ping without replies has no rtt`() = runTest {
        val s = connectedSession()
        s.startPing("192.168.1.200")
        runCurrent()
        val id = currentLink.lastId("ping_start")
        currentLink.emit("done", id, """{"sent":4,"received":0,"loss_percent":100}""")
        runCurrent()
        val summary = s.state.value.ping!!.summary!!
        assertEquals(100, summary.lossPercent)
        assertNull(summary.rttAvgMs)
    }

    @Test
    fun `dismiss ping cancels running ping`() = runTest {
        val s = connectedSession()
        val link = currentLink
        s.startPing("192.168.1.50")
        runCurrent()
        val id = link.lastId("ping_start")
        s.dismissPing()
        runCurrent()
        assertEquals(id, link.sent.last()["data"]!!.jsonObject["target_id"]!!.jsonPrimitive.content)
        assertNull(s.state.value.ping)
        link.emit("cancelled", id, """{"sent":1,"received":1}""")
        runCurrent()
        assertEquals(Phase.READY, s.state.value.phase)
    }

    @Test
    fun `ping hidden for old firmware`() = runTest {
        val s = newSession()
        val link = FakeLink().apply { standardBoard(wifiConnected = true, caps = "\"wifi_scan\"") }
        s.attach(link)
        runCurrent()
        assertFalse(s.state.value.board!!.canPing)
        assertFalse(s.startPing("192.168.1.50"))
    }

    @Test
    fun `scan events for history`() = runTest {
        val s = connectedSession()
        val link = currentLink
        val events = mutableListOf<BoardSession.ScanEvent>()
        backgroundScope.launch { s.scanEvents.collect { events += it } }
        s.startScan()
        runCurrent()
        val id = link.lastId("scan_start")
        link.emit("device_found", id, """{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"arp"}""")
        runCurrent()
        // USB пропал во время скана: история получает завершение FAILED.
        s.detach()
        runCurrent()
        val started = events[0] as BoardSession.ScanEvent.Started
        assertEquals("HomeWiFi", started.ssid)
        assertEquals("192.168.1.0/24", started.subnet)
        assertEquals("192.168.1.50", (events[1] as BoardSession.ScanEvent.Device).ip)
        val finished = events[2] as BoardSession.ScanEvent.Finished
        assertEquals(ScanStatus.FAILED, finished.status)
        assertEquals("USB_DISCONNECTED", finished.failureCode)
    }

    @Test
    fun `full scan sends mode and hints and splits info events`() = runTest {
        val s = connectedSession(caps = FULL_CAPS)
        val link = currentLink
        val events = mutableListOf<BoardSession.ScanEvent>()
        backgroundScope.launch { s.scanEvents.collect { events += it } }
        val hints = (1..40).map { ScanHint("192.168.1.$it", if (it == 1) "02:11:22:33:44:55" else null) }
        assertTrue(s.startScan(ScanMode.FULL, hints))
        runCurrent()
        val cmd = link.sent.last { it["name"]!!.jsonPrimitive.content == "scan_start" }["data"]!!.jsonObject
        assertEquals("full", cmd["mode"]!!.jsonPrimitive.content)
        val sentHints = cmd["hints"]!!.jsonArray
        assertEquals(BoardSession.MAX_HINTS, sentHints.size)
        assertEquals("02:11:22:33:44:55", sentHints[0].jsonObject["mac"]!!.jsonPrimitive.content)
        assertNull(sentHints[1].jsonObject["mac"])
        val id = link.lastId("scan_start")
        link.emit("progress", id, """{"stage":"discovery_retry","completed":5,"total":10,"pass":2,"passes":3}""")
        link.emit("device_info", id, """{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"icmp","fields":{"rtt_ms":4.1}}""")
        link.emit("device_info", id, """{"ip":"192.168.1.60","source":"mdns","fields":{"hostname":"tv.local"}}""")
        runCurrent()
        val scan = s.state.value.scan!!
        assertEquals(ScanMode.FULL, scan.mode)
        assertEquals(2, scan.pass)
        assertEquals(3, scan.passes)
        val started = events[0] as BoardSession.ScanEvent.Started
        assertEquals(ScanMode.FULL, started.mode)
        assertEquals("192.168.1.1", started.gateway)
        // RTT остаётся наблюдением устройства, имя уходит событием Info.
        assertEquals(4.1, (events[1] as BoardSession.ScanEvent.Device).rttMs!!, 0.001)
        val info = events[2] as BoardSession.ScanEvent.Info
        assertEquals("mdns", info.source)
        assertNull(info.mac)
        assertEquals(3, events.size)
    }

    @Test
    fun `full scan refused without capability and hints dropped without scan_hints`() = runTest {
        val s = connectedSession()
        assertFalse(s.startScan(ScanMode.FULL))
        val s2 = connectedSession(caps = "\"scan_full\"")
        assertTrue(s2.startScan(ScanMode.FULL, listOf(ScanHint("192.168.1.2", null))))
        runCurrent()
        val cmd = currentLink.sent.last { it["name"]!!.jsonPrimitive.content == "scan_start" }["data"]!!.jsonObject
        assertNull(cmd["hints"])
    }

    @Test
    fun `port scan streams open ports info and counts`() = runTest {
        val s = connectedSession(caps = PORT_CAPS)
        val link = currentLink
        val events = mutableListOf<BoardSession.PortEvent>()
        backgroundScope.launch { s.portEvents.collect { events += it } }
        assertTrue(s.startPortScan(7, "192.168.1.50", "02:11:22:33:44:55", PortProfile.RANGE, 20, 100))
        runCurrent()
        val cmd = link.sent.last { it["name"]!!.jsonPrimitive.content == "ports_start" }["data"]!!.jsonObject
        assertEquals("range", cmd["profile"]!!.jsonPrimitive.content)
        assertEquals(20, cmd["from"]!!.jsonPrimitive.content.toInt())
        assertEquals("02:11:22:33:44:55", cmd["mac"]!!.jsonPrimitive.content)
        assertEquals(Phase.PORT_SCANNING, s.state.value.phase)
        assertEquals(BoardBusy.Ports("192.168.1.50", 7), s.state.value.busy)
        // Плата занята: ping и второй скан портов не стартуют.
        assertFalse(s.startPing("192.168.1.50"))
        assertFalse(s.startPortScan(7, "192.168.1.50", null, PortProfile.POPULAR))
        assertFalse(s.startScan())

        val id = link.lastId("ports_start")
        link.emit("progress", id, """{"stage":"ports","completed":40,"total":81}""")
        link.emit("port_result", id, """{"port":80,"state":"open","service_guess":"http"}""")
        link.emit("port_result", id, """{"port":22,"state":"open","service_guess":"ssh"}""")
        link.emit("port_result", id, """{"port":23,"state":"error"}""")
        link.emit("port_info", id, """{"port":80,"source":"http","fields":{"status":200,"server":"nginx","title":"NAS"}}""")
        link.emit("done", id, """{"checked":81,"open":2,"closed":70,"timeouts":8,"errors":1,"profile":"range"}""")
        runCurrent()
        val p = s.state.value.ports!!
        assertEquals(PortScanStatus.DONE, p.status)
        assertEquals(listOf(22, 80), p.open.map { it.port })
        assertEquals("nginx", p.open[1].details?.httpServer)
        assertEquals(listOf(23), p.errorPorts)
        assertEquals(PortCounts(81, 2, 70, 8, 1), p.counts)
        assertFalse(p.partial)
        assertEquals(Phase.READY, s.state.value.phase)
        assertNull(s.state.value.busy)

        val started = events[0] as BoardSession.PortEvent.Started
        assertEquals(7, started.deviceId)
        assertEquals(20 to 100, started.from to started.to)
        assertEquals(2, events.count { it is BoardSession.PortEvent.Open })
        assertEquals(1, events.count { it is BoardSession.PortEvent.Info })
        assertEquals(PortScanStatus.DONE, (events.last() as BoardSession.PortEvent.Finished).status)
    }

    @Test
    fun `port scan cancel, errors and usb loss are partial`() = runTest {
        val s = connectedSession(caps = PORT_CAPS)
        var link = currentLink
        assertFalse(s.startPortScan(1, "192.168.1.50", null, PortProfile.RANGE, 100, 20))
        assertTrue(s.startPortScan(1, "192.168.1.50", null, PortProfile.ALL))
        runCurrent()
        val cmd = link.sent.last { it["name"]!!.jsonPrimitive.content == "ports_start" }["data"]!!.jsonObject
        assertNull(cmd["from"])
        var id = link.lastId("ports_start")
        s.cancelOperation()
        runCurrent()
        assertTrue(s.state.value.ports!!.cancelRequested)
        link.emit("cancelled", id, """{"checked":42,"open":1,"closed":41,"timeouts":0,"errors":0}""")
        runCurrent()
        assertEquals(PortScanStatus.CANCELLED, s.state.value.ports!!.status)
        assertEquals(42, s.state.value.ports!!.counts!!.checked)
        assertTrue(s.state.value.ports!!.partial)

        // Узел не ответил на ARP.
        assertTrue(s.startPortScan(1, "192.168.1.51", null, PortProfile.POPULAR))
        runCurrent()
        id = link.lastId("ports_start")
        link.emit("error", id, """{"code":"HOST_UNREACHABLE","message":"m","retryable":true}""")
        runCurrent()
        assertEquals("HOST_UNREACHABLE", s.state.value.ports!!.failureCode)
        assertEquals(Phase.READY, s.state.value.phase)

        // Потеря Wi-Fi.
        assertTrue(s.startPortScan(1, "192.168.1.51", null, PortProfile.POPULAR))
        runCurrent()
        id = link.lastId("ports_start")
        link.emit("wifi_lost", null)
        runCurrent()
        assertEquals(Phase.PORT_SCANNING, s.state.value.phase)
        link.emit("error", id, """{"code":"WIFI_LOST","message":"lost","retryable":true}""")
        runCurrent()
        assertEquals(Phase.WIFI_PROFILE_REQUIRED, s.state.value.phase)
        assertEquals(PortScanStatus.FAILED, s.state.value.ports!!.status)

        // USB отключён во время скана.
        val s2 = connectedSession(caps = PORT_CAPS)
        link = currentLink
        val events = mutableListOf<BoardSession.PortEvent>()
        backgroundScope.launch { s2.portEvents.collect { events += it } }
        assertTrue(s2.startPortScan(1, "192.168.1.50", null, PortProfile.POPULAR))
        runCurrent()
        link.emit("progress", link.lastId("ports_start"), """{"stage":"ports","completed":40,"total":105}""")
        runCurrent()
        s2.detach()
        runCurrent()
        assertEquals("USB_DISCONNECTED", s2.state.value.ports!!.failureCode)
        val finished = events.last() as BoardSession.PortEvent.Finished
        assertEquals("USB_DISCONNECTED", finished.failureCode)
        // Итога платы нет — проверенное берётся из последнего progress.
        assertNull(finished.counts)
        assertEquals(40, finished.checked)
    }

    @Test
    fun `port scan heartbeat keeps long scan alive and silence fails it`() = runTest {
        val s = connectedSession(caps = PORT_CAPS)
        val link = currentLink
        assertTrue(s.startPortScan(1, "192.168.1.50", null, PortProfile.ALL))
        runCurrent()
        val id = link.lastId("ports_start")
        repeat(5) {
            advanceTimeBy(2_000)
            link.emit("heartbeat", id, """{"state":"running"}""")
            runCurrent()
        }
        assertEquals(PortScanStatus.RUNNING, s.state.value.ports!!.status)
        advanceTimeBy(6_100)
        runCurrent()
        assertEquals("USB_TIMEOUT", s.state.value.ports!!.failureCode)
    }

    @Test
    fun `port scan unavailable on old firmware`() = runTest {
        val s = connectedSession()
        assertFalse(s.state.value.board!!.canScanPorts)
        assertFalse(s.startPortScan(1, "192.168.1.50", null, PortProfile.POPULAR))
    }

    private lateinit var currentLink: FakeLink

    private fun TestScope.connectedSession(caps: String = "\"wifi_scan\",\"ping\""): BoardSession {
        val s = newSession()
        currentLink = FakeLink().apply { standardBoard(wifiConnected = true, caps = caps) }
        s.attach(currentLink)
        runCurrent()
        assertEquals(Phase.READY, s.state.value.phase)
        return s
    }

    private companion object {
        const val FULL_CAPS = "\"wifi_scan\",\"ping\",\"scan_full\",\"scan_hints\""
        const val PORT_CAPS = "\"wifi_scan\",\"ping\",\"ports\""
        const val WIFI_JSON =
            """{"state":"connected","ssid":"HomeWiFi","ip":"192.168.1.34","mask":"255.255.255.0",""" +
                """"gateway":"192.168.1.1","dns":["192.168.1.1"],"rssi":-61,"mac":"60:01:94:00:00:01"}"""
    }
}
