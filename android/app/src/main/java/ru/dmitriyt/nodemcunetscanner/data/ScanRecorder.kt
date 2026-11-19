package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import ru.dmitriyt.nodemcunetscanner.session.BoardSession.ScanEvent
import ru.dmitriyt.nodemcunetscanner.session.ScanMode
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus

/**
 * Пишет ход сканирования в историю сразу по каждому событию: при потере USB уже найденные
 * устройства остаются в Room. События обрабатываются строго по порядку.
 */
class ScanRecorder(
    private val dao: HistoryDao,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private class Active(val scanId: Long, val networkId: Long)

    private val active = HashMap<String, Active>()

    fun start(events: Flow<ScanEvent>, now: () -> Long = System::currentTimeMillis) {
        scope.launch(Dispatchers.IO) {
            dao.failRunning(now())
            events.collect { ev ->
                try {
                    handle(ev)
                } catch (e: Exception) {
                    log("history write failed: ${e.message}")
                }
            }
        }
    }

    private suspend fun handle(ev: ScanEvent) {
        when (ev) {
            is ScanEvent.Started -> {
                val networkId = dao.ensureNetwork(ev.ssid, ev.subnet)
                if (ev.gateway != null) dao.setGateway(networkId, ev.gateway)
                val mode = if (ev.mode == ScanMode.FULL) ScanRecordMode.FULL else ScanRecordMode.QUICK
                val scanId = dao.insertScan(
                    ScanEntity(
                        networkId = networkId,
                        requestId = ev.requestId,
                        startedAt = ev.at,
                        status = ScanRecordStatus.RUNNING,
                        mode = mode,
                    ),
                )
                active[ev.requestId] = Active(scanId, networkId)
            }
            is ScanEvent.Device -> {
                val a = active[ev.requestId] ?: return
                dao.recordFound(a.networkId, a.scanId, ev.mac, ev.ip, ev.rttMs, ev.at)
            }
            is ScanEvent.Info -> {
                val a = active[ev.requestId] ?: return
                val e = EnrichmentParser.parse(ev.source, ev.fields)
                if (e.isEmpty) {
                    dao.recordFound(a.networkId, a.scanId, ev.mac, ev.ip, null, ev.at)
                } else {
                    dao.recordInfo(a.networkId, a.scanId, ev.mac, ev.ip, ev.source, e, ev.at)
                }
            }
            is ScanEvent.Finished -> {
                val a = active.remove(ev.requestId) ?: return
                val status = when (ev.status) {
                    ScanStatus.DONE -> ScanRecordStatus.DONE
                    ScanStatus.CANCELLED -> ScanRecordStatus.CANCELLED
                    ScanStatus.FAILED, ScanStatus.RUNNING -> ScanRecordStatus.FAILED
                }
                dao.finishScan(a.scanId, status, ev.at, ev.failureCode)
            }
        }
    }
}
