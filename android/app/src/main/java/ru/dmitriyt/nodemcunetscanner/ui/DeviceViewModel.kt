package ru.dmitriyt.nodemcunetscanner.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.dmitriyt.nodemcunetscanner.ScannerApp
import ru.dmitriyt.nodemcunetscanner.data.DeviceItem
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger
import ru.dmitriyt.nodemcunetscanner.data.IpHistoryEntity
import ru.dmitriyt.nodemcunetscanner.data.NetworkEntity
import ru.dmitriyt.nodemcunetscanner.data.PortScanEntity
import ru.dmitriyt.nodemcunetscanner.session.DeviceMerger
import ru.dmitriyt.nodemcunetscanner.session.PortProfile
import ru.dmitriyt.nodemcunetscanner.session.SessionState

data class DeviceUi(
    val item: DeviceItem,
    val network: NetworkEntity?,
    val suggestion: DeviceItem?,
    val ipHistory: List<IpHistoryEntity>,
    /** MAC устройства, кроме текущего (после объединения). */
    val oldMacs: List<String>,
    /** Последний скан портов из истории (с итогом и полнотой). */
    val lastPortScan: PortScanEntity? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceViewModel(private val app: ScannerApp, private val deviceId: Long) : ViewModel() {

    val session: StateFlow<SessionState> = app.session.state

    private val networkId = app.db.history().observeDevice(deviceId).map { it?.networkId }.distinctUntilChanged()

    private val snapshot = networkId.flatMapLatest { id -> id?.let { app.history.network(it) } ?: flowOf(null) }

    /** Null — устройство ещё загружается или удалено (объединено с другим). */
    val ui: StateFlow<DeviceUi?> = combine(
        snapshot,
        app.history.ipHistory(deviceId),
        app.history.macs(deviceId),
        app.history.lastPortScan(deviceId),
    ) { snap, ips, macs, lastPorts ->
        val item = snap?.items?.firstOrNull { it.device.id == deviceId } ?: return@combine null
        val suggestion = snap.lastScan?.let { last ->
            HistoryMerger.mergeSuggestion(item.device, snap.items.map { it.device }, last.id, snap.foundInLast)
        }?.let { s -> snap.items.firstOrNull { it.device.id == s.id } }
        DeviceUi(
            item = item,
            network = snap.network,
            suggestion = suggestion,
            ipHistory = ips,
            oldMacs = macs.filter { it != item.device.mac },
            lastPortScan = lastPorts,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun startPing() {
        val ip = ui.value?.item?.device?.currentIp ?: return
        app.session.startPing(ip)
    }

    fun cancelPing() = app.session.cancelOperation()

    fun startPortScan(profile: PortProfile, from: Int, to: Int) {
        val d = ui.value?.item?.device ?: return
        app.session.startPortScan(deviceId, d.currentIp, d.mac, profile, from, to)
    }

    /** Отмена текущей операции платы (своего скана портов или чужой, которая блокирует запуск). */
    fun cancelOperation() = app.session.cancelOperation()

    fun save(name: String?, type: DeviceType?, note: String?) {
        viewModelScope.launch { app.history.saveUserFields(deviceId, name, type?.name, note) }
    }

    /** Обнаруженное сетевое имя становится пользовательским; тип и заметка не меняются. */
    fun useName(name: String) {
        val d = ui.value?.item?.device ?: return
        viewModelScope.launch { app.history.saveUserFields(deviceId, name, d.userType, d.note) }
    }

    /** С кем можно объединить: устройства этой сети, ни разу не найденные в одном скане с этим. */
    suspend fun mergeCandidates(): List<DeviceItem> {
        val current = ui.value ?: return emptyList()
        val items = app.history.network(current.item.device.networkId).first().items
        val ids = app.history.mergeCandidates(current.item.device, items.map { it.device }).map { it.id }.toSet()
        return items.filter { it.device.id in ids }.sortedBy { DeviceMerger.ipSortKey(it.device.currentIp) }
    }

    fun merge(otherId: Long, onMerged: (survivorId: Long) -> Unit) {
        viewModelScope.launch {
            val survivor = app.history.merge(deviceId, otherId) ?: return@launch
            onMerged(survivor)
        }
    }

    /** Уход с карточки: ping больше не нужен. Скан портов решает диалог при уходе (может идти в фоне). */
    override fun onCleared() {
        app.session.dismissPing()
    }
}
