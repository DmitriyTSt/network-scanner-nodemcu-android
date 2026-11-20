package ru.dmitriyt.nodemcunetscanner.session

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import ru.dmitriyt.nodemcunetscanner.protocol.BoardEvent

/**
 * Объединение наблюдений текущего сканирования: по MAC, если он есть, иначе по IP.
 * Долговременная идентичность (история, Room) — этап 2; здесь только текущий результат.
 */
object DeviceMerger {

    fun found(devices: List<ScannedDevice>, ev: BoardEvent.DeviceFound): List<ScannedDevice> {
        val index = indexOf(devices, ev.mac, ev.ip)
        val updated = if (index >= 0) {
            val old = devices[index]
            devices.toMutableList().also {
                it[index] = old.copy(
                    // Тот же MAC с другим IP — второй интерфейс узла (провод + Wi-Fi): остаётся меньший.
                    ip = if (old.mac != null && old.mac == ev.mac) minOf(old.ip, ev.ip, compareBy(::ipSortKey)) else ev.ip,
                    mac = ev.mac ?: old.mac,
                    rttMs = ev.rttMs ?: old.rttMs,
                )
            }
        } else {
            devices + ScannedDevice(ip = ev.ip, mac = ev.mac, source = ev.source, rttMs = ev.rttMs)
        }
        return updated.sortedBy { ipSortKey(it.ip) }
    }

    fun info(devices: List<ScannedDevice>, ev: BoardEvent.DeviceInfo): List<ScannedDevice> {
        val index = indexOf(devices, ev.mac, ev.ip)
        if (index < 0) {
            // Наблюдение пришло раньше device_found — заводим запись по IP.
            return found(devices, BoardEvent.DeviceFound(ev.id, ev.mac, ev.ip, ev.source, rttOf(ev)))
        }
        val old = devices[index]
        val rtt = rttOf(ev) ?: old.rttMs
        return devices.toMutableList().also { it[index] = old.copy(mac = ev.mac ?: old.mac, rttMs = rtt) }
    }

    private fun rttOf(ev: BoardEvent.DeviceInfo): Double? = (ev.fields["rtt_ms"] as? JsonPrimitive)?.doubleOrNull

    private fun indexOf(devices: List<ScannedDevice>, mac: String?, ip: String): Int {
        if (mac != null) {
            val byMac = devices.indexOfFirst { it.mac == mac }
            if (byMac >= 0) return byMac
        }
        return devices.indexOfFirst { it.ip == ip && (it.mac == null || mac == null || it.mac == mac) }
    }

    fun ipSortKey(ip: String): Long =
        ip.split('.').fold(0L) { acc, part -> (acc shl 8) or (part.toLongOrNull() ?: 0L) }
}
