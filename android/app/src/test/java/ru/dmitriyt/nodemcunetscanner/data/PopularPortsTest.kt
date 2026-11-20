package ru.dmitriyt.nodemcunetscanner.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Набор популярных портов Android совпадает с прошивкой (порты, сервисы, версия). */
class PopularPortsTest {

    private fun firmwareFile(name: String): File {
        // Рабочая папка unit-тестов — модуль android/app.
        val candidates = listOf("../../nodemcu/lib/netcore/src/$name", "../nodemcu/lib/netcore/src/$name", "nodemcu/lib/netcore/src/$name")
        return candidates.map(::File).first { it.exists() }
    }

    @Test
    fun `mirror matches firmware table`() {
        val rows = Regex("""\{(\d+), [HTN], "([^"]*)"\},""").findAll(firmwareFile("port_table.cpp").readText())
            .map { it.groupValues[1].toInt() to it.groupValues[2] }
            .toList()
        assertEquals(rows.map { it.first }, PopularPorts.PORTS)
        assertEquals(rows.toMap(), PopularPorts.GUESS)
        val version = Regex("""kPopularPortsVersion = (\d+)""").find(firmwareFile("port_table.h").readText())!!.groupValues[1].toInt()
        assertEquals(version, PopularPorts.VERSION)
    }
}
