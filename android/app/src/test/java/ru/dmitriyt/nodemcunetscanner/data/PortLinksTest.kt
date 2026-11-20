package ru.dmitriyt.nodemcunetscanner.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PortLinksTest {

    private val ip = "192.168.1.10"
    private fun action(port: Int, details: PortDetails = PortDetails()) = PortLinks.actionFor(ip, port, details)

    @Test
    fun `default web ports omit port in url`() {
        assertEquals(PortAction.Web("http://$ip/", "$ip:80"), action(80))
        assertEquals(PortAction.Web("https://$ip/", "$ip:443"), action(443))
    }

    @Test
    fun `web by port number`() {
        assertEquals(PortAction.Web("http://$ip:5000/", "$ip:5000"), action(5000))
        assertEquals(PortAction.Web("https://$ip:5001/", "$ip:5001"), action(5001))
        assertEquals(PortAction.Web("http://$ip:8080/", "$ip:8080"), action(8080))
    }

    @Test
    fun `web by observations on unusual port`() {
        assertEquals(PortAction.Web("http://$ip:7000/", "$ip:7000"), action(7000, PortDetails(httpStatus = 403)))
        assertEquals(PortAction.Web("https://$ip:9001/", "$ip:9001"), action(9001, PortDetails(tlsSubject = "nas")))
        // HTTP-ответ на 443-м с TLS — https без порта.
        assertEquals(PortAction.Web("https://$ip/", "$ip:443"), action(443, PortDetails(httpStatus = 200, tlsSubject = "x")))
    }

    @Test
    fun `app schemes`() {
        assertEquals(PortAction.App("ssh://$ip:22", "ssh", "$ip:22"), action(22))
        assertEquals(PortAction.App("smb://$ip/", "smb", "$ip:445"), action(445))
        assertEquals(PortAction.App("rtsp://$ip:554/", "rtsp", "$ip:554"), action(554))
        assertEquals(PortAction.App("vnc://$ip:5900", "vnc", "$ip:5900"), action(5900))
    }

    @Test
    fun `http answer wins over app scheme`() {
        assertEquals(PortAction.Web("http://$ip:554/", "$ip:554"), action(554, PortDetails(httpStatus = 200)))
    }

    @Test
    fun `unknown port is copied`() {
        assertEquals(PortAction.Copy("$ip:1883"), action(1883))
        assertEquals(PortAction.Copy("$ip:6379"), action(6379))
    }
}
