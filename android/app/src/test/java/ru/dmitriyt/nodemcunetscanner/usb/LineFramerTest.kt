package ru.dmitriyt.nodemcunetscanner.usb

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.dmitriyt.nodemcunetscanner.usb.LineFramer.Frame

class LineFramerTest {

    private fun LineFramer.feedText(s: String) = feed(s.toByteArray())

    @Test
    fun `assembles fragments and strips CR`() {
        val f = LineFramer()
        assertEquals(emptyList<Frame>(), f.feedText("{\"a\""))
        assertEquals(listOf(Frame.Line("{\"a\":1}")), f.feedText(":1}\r\n"))
    }

    @Test
    fun `several lines in one chunk and empty lines skipped`() {
        val f = LineFramer()
        assertEquals(listOf(Frame.Line("x"), Frame.Line("y")), f.feedText("x\n\n\r\ny\n"))
    }

    @Test
    fun `overflow drops line until newline then recovers`() {
        val f = LineFramer(maxBytes = 8)
        assertEquals(emptyList<Frame>(), f.feedText("0123456789abc"))
        assertEquals(listOf(Frame.Overflow, Frame.Line("ok")), f.feedText("def\nok\n"))
    }

    @Test
    fun `line of exactly max bytes is accepted`() {
        val f = LineFramer(maxBytes = 4)
        assertEquals(listOf(Frame.Line("abcd")), f.feedText("abcd\n"))
    }

    @Test
    fun `utf8 split across chunks is decoded after full line`() {
        val f = LineFramer()
        val bytes = "сеть\n".toByteArray()
        assertEquals(emptyList<Frame>(), f.feed(bytes.copyOfRange(0, 3)))
        assertEquals(listOf(Frame.Line("сеть")), f.feed(bytes.copyOfRange(3, bytes.size)))
    }

    @Test
    fun `boot noise is passed as line for codec to ignore`() {
        val f = LineFramer()
        val noise = byteArrayOf(0x72, 0x6c, 0x00, 0xFF.toByte(), 0x0a)
        assertEquals(1, f.feed(noise).size)
    }
}
