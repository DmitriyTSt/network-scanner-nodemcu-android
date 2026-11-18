package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OuiDatabaseTest {
    private val tsv = """
        600194	Espressif Inc.
        3C22FB	Apple, Inc.
        70B3D5	IEEE Registration Authority
        70B3D5123	Tiny Vendor
        1C21D19	Medium Vendor
        1C21D1	IEEE Registration Authority
        garbage line
        ZZZZZZ	Bad
    """.trimIndent()

    private val db = OuiDatabase { tsv.byteInputStream() }

    @Test
    fun `longest prefix wins`() = runTest {
        assertEquals("Espressif Inc.", db.vendor("60:01:94:aa:bb:cc"))
        assertEquals("Tiny Vendor", db.vendor("70:b3:d5:12:3f:00"))
        assertEquals("IEEE Registration Authority", db.vendor("70:b3:d5:99:00:00"))
        assertEquals("Medium Vendor", db.vendor("1c:21:d1:9a:bc:de"))
    }

    @Test
    fun `random mac has no vendor`() = runTest {
        // 3e = 0011 1110: бит locally administered установлен, хотя 3C22FB есть в базе.
        assertNull(db.vendor("3e:22:fb:00:00:01"))
        assertEquals("Apple, Inc.", db.vendor("3c:22:fb:00:00:01"))
    }

    @Test
    fun `unknown and malformed`() = runTest {
        assertNull(db.vendor("00:00:00:00:00:01"))
        assertNull(db.vendor("not a mac"))
        assertNull(db.vendor(null))
    }

    @Test
    fun `missing asset does not crash`() = runTest {
        val broken = OuiDatabase { throw java.io.FileNotFoundException("oui.tsv") }
        assertNull(broken.vendor("60:01:94:aa:bb:cc"))
    }
}
