package ru.dmitriyt.nodemcunetscanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ServiceRulesTest {

    private val rules = ServiceRules.parse(File("src/main/assets/service_rules.json").readText())

    @Test
    fun `file parses, ports are valid and regexes compile`() {
        val set = kotlinx.serialization.json.Json.decodeFromString(ServiceRuleSet.serializer(), File("src/main/assets/service_rules.json").readText())
        assertTrue(set.ports.keys.all { it.toIntOrNull() in 1..65535 })
        set.products.forEach { Regex(it.match) }
    }

    @Test
    fun `product beats port label, port label beats firmware guess`() {
        val dsm = PortDetails(httpStatus = 200, httpServer = "nginx", httpTitle = "HOME-NAS - Synology NAS")
        assertEquals("Synology DSM", rules.label(5000, "http-alt", dsm))
        assertEquals("Synology DSM", rules.label(5001, "https-alt", PortDetails(tlsSubject = "synology", tlsOrg = "Synology Inc.")))
        assertEquals("AirPlay", rules.label(5000, "http-alt", PortDetails(httpStatus = 403, httpServer = "AirTunes/960.13.1")))
        assertEquals("SSH", rules.label(22, "ssh", null))
        assertEquals("Jellyfin", rules.label(8096, null, null))
        // Нет правила — предположение прошивки, затем таблица популярных портов.
        assertEquals("http-alt", rules.label(9080, null, null))
        assertEquals("custom", rules.label(40000, "custom", null))
        assertNull(rules.label(40001, null, null))
    }
}
