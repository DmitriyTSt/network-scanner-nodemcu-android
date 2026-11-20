package ru.dmitriyt.nodemcunetscanner.protocol

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolCodecTest {

    private fun event(line: String): BoardEvent = (ProtocolCodec.decode(line) as Decoded.Event).event

    @Test
    fun `decodes ping_sample`() {
        val reply = event("""{"v":1,"type":"event","name":"ping_sample","id":"c-20","data":{"seq":1,"status":"reply","rtt_ms":8.4}}""")
        assertEquals(BoardEvent.PingSample("c-20", 1, "reply", 8.4), reply)
        val timeout = event("""{"v":1,"type":"event","name":"ping_sample","id":"c-20","data":{"seq":2,"status":"timeout"}}""")
        assertEquals(BoardEvent.PingSample("c-20", 2, "timeout", null), timeout)
    }

    @Test
    fun `decodes port_result and port_info`() {
        val open = event("""{"v":1,"type":"event","name":"port_result","id":"c-30","data":{"port":443,"state":"open","service_guess":"https"}}""")
        assertEquals(BoardEvent.PortResult("c-30", 443, "open", "https"), open)
        val err = event("""{"v":1,"type":"event","name":"port_result","id":"c-30","data":{"port":7,"state":"error"}}""")
        assertEquals(BoardEvent.PortResult("c-30", 7, "error", null), err)
        val info = event(
            """{"v":1,"type":"event","name":"port_info","id":"c-30","data":{"port":80,"source":"http","fields":{"status":200,"title":"ASUS"}}}""",
        ) as BoardEvent.PortInfo
        assertEquals(80, info.port)
        assertEquals("http", info.source)
        assertEquals(setOf("status", "title"), info.fields.keys)
        // Порт вне 1..65535 — некорректное событие, а не падение.
        assertTrue(
            ProtocolCodec.decode("""{"v":1,"type":"event","name":"port_result","id":"c-30","data":{"port":0,"state":"open"}}""") is Decoded.Invalid,
        )
    }

    @Test
    fun `encodes command envelope`() {
        val line = ProtocolCodec.encodeCommand("scan_start", "c-1-000003", buildJsonObject { put("mode", "quick") })
        assertEquals("""{"v":1,"type":"cmd","name":"scan_start","id":"c-1-000003","data":{"mode":"quick"}}""", line)
    }

    @Test
    fun `decodes device_found and ignores unknown fields`() {
        val ev = event(
            """{"v":1,"type":"event","name":"device_found","id":"c-3","extra":5,""" +
                """"data":{"mac":"02:11:22:33:44:55","ip":"192.168.1.50","source":"arp","future":true}}""",
        )
        assertEquals(BoardEvent.DeviceFound("c-3", "02:11:22:33:44:55", "192.168.1.50", "arp", null), ev)
    }

    @Test
    fun `decodes error`() {
        val ev = event(
            """{"v":1,"type":"event","name":"error","id":"c-4","data":{"code":"WIFI_AUTH_FAILED","message":"m","retryable":true}}""",
        )
        assertEquals(BoardEvent.Error("c-4", "WIFI_AUTH_FAILED", "m", true), ev)
    }

    @Test
    fun `async events without id`() {
        assertEquals(BoardEvent.WifiLost, event("""{"v":1,"type":"event","name":"wifi_lost","data":{}}"""))
        assertEquals(
            BoardEvent.Boot("0.1.0", "Power On"),
            event("""{"v":1,"type":"event","name":"boot","data":{"firmware":"0.1.0","reset_reason":"Power On"}}"""),
        )
    }

    @Test
    fun `decodes wifi_network`() {
        val ev = event(
            """{"v":1,"type":"event","name":"wifi_network","id":"c-1-000004","data":{"ssid":"Example_Home","bssid":"68:FF:7B:00:00:02","rssi":-40,"channel":5,"auth":"wpa2"}}""",
        )
        assertEquals(BoardEvent.WifiNetwork("c-1-000004", "Example_Home", "68:FF:7B:00:00:02", -40, 5, "wpa2"), ev)
    }

    @Test
    fun `unknown event does not crash`() {
        assertEquals(BoardEvent.Unknown("c-9", "snmp_info"), event("""{"v":1,"type":"event","name":"snmp_info","id":"c-9","data":{}}"""))
    }

    @Test
    fun `noise and invalid envelopes`() {
        assertTrue(ProtocolCodec.decode("rl\u0000l") is Decoded.Noise)
        assertTrue(ProtocolCodec.decode("{broken") is Decoded.Noise)
        val mismatch = ProtocolCodec.decode("""{"v":2,"type":"event","name":"result","data":{}}""")
        assertTrue(mismatch is Decoded.Invalid && mismatch.protocolMismatch)
        assertTrue(ProtocolCodec.decode("""{"v":1,"type":"event","name":"device_found","data":{"mac":"x"}}""") is Decoded.Invalid)
    }

    @Test
    fun `password is redacted for logs`() {
        val line = ProtocolCodec.encodeCommand(
            "wifi_connect",
            "c-1-000002",
            buildJsonObject {
                put("ssid", "HomeWiFi")
                put("password", "super-secret-123")
            },
        )
        val redacted = ProtocolCodec.redact(line)
        assertFalse(redacted.contains("super-secret-123"))
        assertTrue(redacted.contains("\"password\":\"***\""))
        assertTrue(redacted.contains("HomeWiFi"))
    }

    @Test
    fun `redact leaves lines without password untouched`() {
        val line = """{"v":1,"type":"cmd","name":"hello","id":"c-1","data":{}}"""
        assertEquals(line, ProtocolCodec.redact(line))
    }
}
