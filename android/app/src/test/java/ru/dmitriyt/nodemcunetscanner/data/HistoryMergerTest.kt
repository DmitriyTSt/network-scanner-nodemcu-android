package ru.dmitriyt.nodemcunetscanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger.Presence

class HistoryMergerTest {

    private fun device(
        id: Long,
        mac: String?,
        ip: String,
        firstScan: Long = 1,
        firstSeen: Long = 100,
        lastSeen: Long = firstSeen,
        name: String? = null,
        type: String? = null,
        note: String? = null,
    ) = DeviceEntity(
        id = id,
        networkId = 1,
        currentIp = ip,
        mac = mac,
        userName = name,
        userType = type,
        note = note,
        firstSeenAt = firstSeen,
        lastSeenAt = lastSeen,
        firstScanId = firstScan,
    )

    private fun scan(id: Long, status: ScanRecordStatus) = ScanEntity(id = id, networkId = 1, requestId = "r$id", startedAt = id, status = status)

    @Test
    fun `seen updates ip and keeps user fields`() {
        val d = device(1, "aa:bb:cc:00:00:01", "192.168.1.10", name = "Ноутбук", type = "LAPTOP", note = "мой")
        val updated = HistoryMerger.seen(d, "aa:bb:cc:00:00:01", "192.168.1.20", now = 500)
        assertEquals("192.168.1.20", updated.currentIp)
        assertEquals(500, updated.lastSeenAt)
        assertEquals("Ноутбук", updated.userName)
        assertEquals("LAPTOP", updated.userType)
        assertEquals("мой", updated.note)
        assertEquals(100, updated.firstSeenAt)
    }

    @Test
    fun `seen without mac keeps known mac`() {
        val d = device(1, "aa:bb:cc:00:00:01", "192.168.1.10")
        assertEquals("aa:bb:cc:00:00:01", HistoryMerger.seen(d, null, "192.168.1.10", 200).mac)
    }

    @Test
    fun `presence relative to last scan`() {
        val done = scan(2, ScanRecordStatus.DONE)
        val old = device(1, "aa", "1", firstScan = 1)
        val fresh = device(2, "bb", "2", firstScan = 2)
        assertEquals(Presence.FOUND, HistoryMerger.presence(old, done, foundInLast = true, lastScanIsFirst = false))
        assertEquals(Presence.NEW, HistoryMerger.presence(fresh, done, foundInLast = true, lastScanIsFirst = false))
        assertEquals(Presence.NOT_DETECTED, HistoryMerger.presence(old, done, foundInLast = false, lastScanIsFirst = false))
    }

    @Test
    fun `first scan of network marks nobody as new`() {
        val first = scan(1, ScanRecordStatus.DONE)
        val d = device(1, "aa", "1", firstScan = 1)
        assertEquals(Presence.FOUND, HistoryMerger.presence(d, first, foundInLast = true, lastScanIsFirst = true))
    }

    @Test
    fun `partial scan does not prove absence`() {
        val d = device(1, "aa", "1", firstScan = 1)
        assertEquals(Presence.UNCHECKED, HistoryMerger.presence(d, scan(2, ScanRecordStatus.CANCELLED), false, false))
        assertEquals(Presence.UNCHECKED, HistoryMerger.presence(d, scan(2, ScanRecordStatus.FAILED), false, false))
        assertEquals(Presence.PENDING, HistoryMerger.presence(d, scan(2, ScanRecordStatus.RUNNING), false, false))
    }

    @Test
    fun `new device in partial scan is still new`() {
        val d = device(3, "cc", "3", firstScan = 2)
        assertEquals(Presence.NEW, HistoryMerger.presence(d, scan(2, ScanRecordStatus.CANCELLED), true, false))
    }

    @Test
    fun `merge keeps older record and its user fields, fills blanks`() {
        val older = device(1, "da:11:00:00:00:01", "192.168.1.77", firstScan = 1, firstSeen = 100, lastSeen = 300, name = "iPhone Димы", type = "PHONE")
        val newer = device(2, "6e:42:00:00:00:02", "192.168.1.78", firstScan = 5, firstSeen = 900, lastSeen = 900, name = "другое", note = "заметка")
        val (keep, gone) = HistoryMerger.merge(newer, older)
        assertEquals(1, keep.id)
        assertEquals(2, gone.id)
        assertEquals("iPhone Димы", keep.userName)
        assertEquals("PHONE", keep.userType)
        assertEquals("заметка", keep.note)
        assertEquals(100, keep.firstSeenAt)
        assertEquals(900, keep.lastSeenAt)
        assertEquals(1, keep.firstScanId)
        // Текущие IP/MAC — у записи, увиденной позже.
        assertEquals("192.168.1.78", keep.currentIp)
        assertEquals("6e:42:00:00:00:02", keep.mac)
    }

    @Test
    fun `random mac detection`() {
        assertTrue(MacAddress.isRandom("da:11:22:33:44:55"))
        assertTrue(MacAddress.isRandom("02:00:00:00:00:00"))
        assertFalse(MacAddress.isRandom("60:01:94:aa:bb:cc"))
        assertFalse(MacAddress.isRandom(null))
    }

    @Test
    fun `suggestion by same ip for random macs`() {
        val lost = device(1, "da:11:00:00:00:01", "192.168.1.77", firstScan = 1, lastSeen = 300)
        val appeared = device(2, "6e:42:00:00:00:02", "192.168.1.77", firstScan = 5, firstSeen = 900)
        val other = device(3, "60:01:94:00:00:03", "192.168.1.77", firstScan = 1)
        val all = listOf(lost, appeared, other)
        assertEquals(lost, HistoryMerger.mergeSuggestion(appeared, all, lastScanId = 5, foundInLast = setOf(2)))
        // Старое устройство тоже найдено в этом скане — это не оно.
        assertNull(HistoryMerger.mergeSuggestion(appeared, all, lastScanId = 5, foundInLast = setOf(1, 2)))
        // Не новое — подсказки нет.
        assertNull(HistoryMerger.mergeSuggestion(appeared, all, lastScanId = 6, foundInLast = setOf(2)))
        // Обычный MAC — подсказки нет.
        assertNull(HistoryMerger.mergeSuggestion(other.copy(firstScanId = 5), all, lastScanId = 5, foundInLast = setOf(3)))
    }

    @Test
    fun `merge candidates exclude devices seen together`() {
        val a = device(1, "da", "1")
        val b = device(2, "6e", "2")
        val c = device(3, "aa", "3")
        val result = HistoryMerger.mergeCandidates(a, listOf(a, b, c), seenTogether = setOf(1, 3))
        assertEquals(listOf(b), result)
    }

    @Test
    fun `subnet from ip and mask`() {
        assertEquals("192.168.1.0/24", subnetOf("192.168.1.42", "255.255.255.0"))
        assertEquals("10.0.0.0/22", subnetOf("10.0.3.7", "255.255.252.0"))
        assertNull(subnetOf("bad", "255.255.255.0"))
    }

    @Test
    fun `orphan without mac is adopted or absorbed only when seen in this scan`() {
        assertEquals(HistoryMerger.OrphanAction.ADOPT, HistoryMerger.orphanAction(null, 5, true))
        assertEquals(HistoryMerger.OrphanAction.ABSORB, HistoryMerger.orphanAction(3, 5, true))
        assertEquals(HistoryMerger.OrphanAction.NONE, HistoryMerger.orphanAction(3, 5, false))
        assertEquals(HistoryMerger.OrphanAction.NONE, HistoryMerger.orphanAction(5, 5, true))
        assertEquals(HistoryMerger.OrphanAction.NONE, HistoryMerger.orphanAction(null, null, false))
    }

    @Test
    fun `simultaneous ips extend their periods`() {
        // Провод .6 и Wi-Fi .155 одного узла: в каждом скане оба IP.
        assertTrue(HistoryMerger.extendIpPeriod("192.168.0.155", inScan = listOf("192.168.0.6"), inReference = listOf("192.168.0.6", "192.168.0.155")))
        assertTrue(HistoryMerger.extendIpPeriod("192.168.0.6", inScan = emptyList(), inReference = listOf("192.168.0.6", "192.168.0.155")))
        // Повторное наблюдение того же IP в этом же скане (ICMP после ARP).
        assertTrue(HistoryMerger.extendIpPeriod("192.168.0.6", inScan = listOf("192.168.0.6"), inReference = emptyList()))
    }

    @Test
    fun `real ip change opens a new period`() {
        // A → B: B новый.
        assertFalse(HistoryMerger.extendIpPeriod("192.168.0.20", inScan = emptyList(), inReference = listOf("192.168.0.10")))
        // B → A: A снова новый период, хоть строка с A и есть.
        assertFalse(HistoryMerger.extendIpPeriod("192.168.0.10", inScan = emptyList(), inReference = listOf("192.168.0.20")))
    }

    @Test
    fun `min ip compares numerically`() {
        assertEquals("192.168.0.6", HistoryMerger.minIp(listOf("192.168.0.155", "192.168.0.6", "192.168.0.20")))
        assertEquals("10.0.0.9", HistoryMerger.minIp(listOf("bad", "10.0.0.9")))
    }

    @Test
    fun `current ips start with shown ip and are sorted`() {
        val d = device(1, "aa:bb:cc:00:00:01", "192.168.0.6")
        assertEquals(
            listOf("192.168.0.6", "192.168.0.20", "192.168.0.155"),
            currentIps(d, listOf("192.168.0.155", "192.168.0.6", "192.168.0.20", "192.168.0.155")),
        )
        // Устройство ещё не наблюдалось (нет строк observation) — только currentIp.
        assertEquals(listOf("192.168.0.6"), currentIps(d, emptyList()))
    }
}
