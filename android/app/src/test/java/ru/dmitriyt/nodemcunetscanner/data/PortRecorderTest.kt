package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.dmitriyt.nodemcunetscanner.session.PortProfile

class PortRecorderTest {

    @Test
    fun `completed scan removes only ports it checked`() {
        val known = listOf(22, 80, 443, 8123, 40000)
        // Популярные: 8123 и 22 в наборе, не открыты — уходят; 40000 вне набора — остаётся.
        assertEquals(listOf(22, 8123), PortRecorder.portsToRemove(known, PortProfile.POPULAR, 0, 0, setOf(80, 443)))
        assertEquals(listOf(22), PortRecorder.portsToRemove(known, PortProfile.RANGE, 1, 100, setOf(80)))
        assertEquals(listOf(22, 443, 8123, 40000), PortRecorder.portsToRemove(known, PortProfile.ALL, 1, 65535, setOf(80)))
    }

    @Test
    fun `port details parse and merge by source`() {
        val http = PortDetails.parse("http", buildJsonObject {
            put("status", 200)
            put("server", " nginx ")
            put("title", "")
        })!!
        assertEquals(200, http.httpStatus)
        assertEquals("nginx", http.httpServer)
        assertNull(http.httpTitle)
        assertNull(PortDetails.parse("http", buildJsonObject { put("server", "x") }))

        val tls = PortDetails.parse("tls", buildJsonObject {
            put("subject_cn", "synology")
            putJsonArray("san") { add(JsonPrimitive("synology")); add(JsonPrimitive("nas.local")) }
            put("self_signed", false)
        })!!
        assertTrue(tls.hasTls)
        assertNull(PortDetails.parse("tls", buildJsonObject { put("self_signed", true) }))

        // Строка истории: HTTP и TLS одного порта хранятся вместе, SAN — через перевод строки.
        val row = DevicePortEntity(1, 443, "https", 0, 0).withDetails(http).withDetails(tls)
        assertEquals("nginx", row.httpServer)
        assertEquals("synology\nnas.local", row.tlsSan)
        assertEquals(listOf("synology", "nas.local"), row.details.tlsSan)
        // Новое HTTP-наблюдение заменяет HTTP-часть целиком, TLS не трогает.
        val updated = row.withDetails(PortDetails(httpStatus = 401, httpTitle = "Login"))
        assertEquals(401, updated.httpStatus)
        assertNull(updated.httpServer)
        assertEquals("synology", updated.tlsSubject)
    }
}
