package ru.dmitriyt.nodemcunetscanner.session

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.dmitriyt.nodemcunetscanner.protocol.BoardEvent

class DeviceMergerTest {

    private fun found(mac: String?, ip: String) = BoardEvent.DeviceFound("s1", mac, ip, "arp", null)

    @Test
    fun `same mac with two ips keeps the lower ip`() {
        // Raspberry: провод .6 и Wi-Fi .155 отвечают одним MAC (ARP flux).
        var list = DeviceMerger.found(emptyList(), found("b8:27:eb:00:00:01", "192.168.0.155"))
        list = DeviceMerger.found(list, found("b8:27:eb:00:00:01", "192.168.0.6"))
        list = DeviceMerger.found(list, found("b8:27:eb:00:00:01", "192.168.0.155"))
        assertEquals(1, list.size)
        assertEquals("192.168.0.6", list.single().ip)
    }

    @Test
    fun `mac-less record by ip adopts mac and ip`() {
        var list = DeviceMerger.found(emptyList(), found(null, "192.168.0.20"))
        list = DeviceMerger.found(list, found("aa:bb:cc:00:00:01", "192.168.0.20"))
        assertEquals("aa:bb:cc:00:00:01", list.single().mac)
        assertEquals("192.168.0.20", list.single().ip)
    }
}
