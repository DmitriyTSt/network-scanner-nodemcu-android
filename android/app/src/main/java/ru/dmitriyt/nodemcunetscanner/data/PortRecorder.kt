package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import ru.dmitriyt.nodemcunetscanner.session.BoardSession.PortEvent
import ru.dmitriyt.nodemcunetscanner.session.PortProfile
import ru.dmitriyt.nodemcunetscanner.session.PortScanStatus

/**
 * Пишет скан портов в историю сразу по каждому событию: при потере USB найденные открытые
 * порты остаются. Порт удаляется из истории только завершённым (`done`) сканом, который
 * его проверял и не нашёл открытым; отменённый или прерванный скан только добавляет.
 */
class PortRecorder(
    private val dao: HistoryDao,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private class Active(val scanId: Long, val deviceId: Long, val profile: PortProfile, val from: Int, val to: Int) {
        val open = HashSet<Int>()
    }

    private val active = HashMap<String, Active>()

    fun start(events: Flow<PortEvent>, now: () -> Long = System::currentTimeMillis) {
        scope.launch(Dispatchers.IO) {
            dao.failRunningPortScans(now())
            events.collect { ev ->
                try {
                    handle(ev)
                } catch (e: Exception) {
                    log("port history write failed: ${e.message}")
                }
            }
        }
    }

    private suspend fun handle(ev: PortEvent) {
        when (ev) {
            is PortEvent.Started -> {
                // Устройство могли удалить (объединение) — тогда скан не записывается.
                if (dao.getDevice(ev.deviceId) == null) return
                val id = dao.insertPortScan(
                    PortScanEntity(
                        deviceId = ev.deviceId,
                        requestId = ev.requestId,
                        startedAt = ev.at,
                        profile = ev.profile,
                        fromPort = ev.from,
                        toPort = ev.to,
                        status = ScanRecordStatus.RUNNING,
                    ),
                )
                active[ev.requestId] = Active(id, ev.deviceId, ev.profile, ev.from, ev.to)
            }
            is PortEvent.Open -> {
                val a = active[ev.requestId] ?: return
                a.open += ev.port
                dao.recordOpenPort(a.deviceId, ev.port, ev.serviceGuess, ev.at)
            }
            is PortEvent.Info -> {
                val a = active[ev.requestId] ?: return
                dao.recordPortDetails(a.deviceId, ev.port, ev.details, ev.at)
            }
            is PortEvent.Finished -> {
                val a = active.remove(ev.requestId) ?: return
                val status = when (ev.status) {
                    PortScanStatus.DONE -> ScanRecordStatus.DONE
                    PortScanStatus.CANCELLED -> ScanRecordStatus.CANCELLED
                    else -> ScanRecordStatus.FAILED
                }
                val c = ev.counts
                dao.finishPortScan(a.scanId, status, ev.at, ev.checked, c?.open, c?.closed, c?.timeouts, c?.errors, ev.failureCode)
                if (status == ScanRecordStatus.DONE) {
                    val gone = portsToRemove(dao.ports(a.deviceId).map { it.port }, a.profile, a.from, a.to, a.open)
                    if (gone.isNotEmpty()) dao.deletePorts(a.deviceId, gone)
                }
            }
        }
    }

    companion object {
        /** Порты истории, которые завершённый скан проверил и не нашёл открытыми. */
        fun portsToRemove(known: List<Int>, profile: PortProfile, from: Int, to: Int, open: Set<Int>): List<Int> {
            val checked: (Int) -> Boolean = when (profile) {
                PortProfile.POPULAR -> { p -> p in PopularPorts.PORTS }
                PortProfile.RANGE -> { p -> p in from..to }
                PortProfile.ALL -> { _ -> true }
            }
            return known.filter { checked(it) && it !in open }
        }
    }
}
