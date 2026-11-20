package ru.dmitriyt.nodemcunetscanner.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import ru.dmitriyt.nodemcunetscanner.ScannerApp
import ru.dmitriyt.nodemcunetscanner.session.PortProfile

/**
 * Экран портов устройства. Отдельно от [DeviceViewModel]: та при уходе сбрасывает ping, а уход
 * с экрана портов обратно в карточку не должен стирать его результат.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PortsViewModel(private val app: ScannerApp, private val deviceId: Long) : ViewModel() {

    private val snapshot = app.db.history().observeDevice(deviceId)
        .map { it?.networkId }
        .distinctUntilChanged()
        .flatMapLatest { id -> id?.let { app.history.network(it) } ?: flowOf(null) }

    /** Null — устройство ещё загружается или удалено (объединено с другим). */
    val ui: StateFlow<DeviceUi?> = combine(snapshot, app.history.lastPortScan(deviceId)) { snap, lastPorts ->
        val item = snap?.items?.firstOrNull { it.device.id == deviceId } ?: return@combine null
        DeviceUi(
            item = item,
            network = snap.network,
            suggestion = null,
            ipHistory = emptyList(),
            oldMacs = emptyList(),
            lastPortScan = lastPorts,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun startPortScan(profile: PortProfile, from: Int, to: Int) {
        val d = ui.value?.item?.device ?: return
        app.session.startPortScan(deviceId, d.currentIp, d.mac, profile, from, to)
    }

    /** Отмена текущей операции платы (своего скана портов или чужой, которая блокирует запуск). */
    fun cancelOperation() = app.session.cancelOperation()
}
