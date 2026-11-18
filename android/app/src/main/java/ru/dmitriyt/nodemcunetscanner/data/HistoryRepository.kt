package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger.Presence

/** Устройство для UI: запись Room + производитель + статус относительно последнего скана. */
data class DeviceItem(
    val device: DeviceEntity,
    val vendor: String?,
    /** Null — у сети ещё нет сканов (не бывает для записанных устройств). */
    val presence: Presence?,
) {
    val randomMac: Boolean get() = MacAddress.isRandom(device.mac)
}

data class NetworkSnapshot(
    val network: NetworkEntity?,
    val lastScan: ScanEntity?,
    val items: List<DeviceItem>,
    val foundInLast: Set<Long>,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryRepository(private val dao: HistoryDao, private val oui: OuiDatabase) {

    val summaries: Flow<List<NetworkSummary>> = dao.observeSummaries()

    suspend fun ensureNetwork(ssid: String, subnet: String): Long = dao.ensureNetwork(ssid, subnet)

    fun network(networkId: Long): Flow<NetworkSnapshot> {
        val lastScan = dao.observeLastScan(networkId)
        val found = lastScan.flatMapLatest { scan -> scan?.let { dao.observeFoundIds(it.id) } ?: flowOf(emptyList()) }
        return combine(
            dao.observeNetwork(networkId),
            dao.observeDevices(networkId),
            lastScan,
            dao.observeScanCount(networkId),
            found,
        ) { network, devices, last, scanCount, foundIds ->
            Raw(network, devices, last, scanCount, foundIds.toSet())
        }.map { raw ->
            val items = raw.devices.map { d ->
                val presence = raw.lastScan?.let {
                    HistoryMerger.presence(d, it, d.id in raw.found, lastScanIsFirst = raw.scanCount <= 1)
                }
                DeviceItem(d, oui.vendor(d.mac), presence)
            }
            NetworkSnapshot(raw.network, raw.lastScan, items, raw.found)
        }
    }

    fun ipHistory(deviceId: Long): Flow<List<IpHistoryEntity>> = dao.observeIpHistory(deviceId)

    fun macs(deviceId: Long): Flow<List<String>> = dao.observeMacs(deviceId)

    suspend fun vendor(mac: String?): String? = oui.vendor(mac)

    suspend fun saveUserFields(deviceId: Long, name: String?, type: String?, note: String?) =
        dao.updateUserFields(deviceId, name?.trim()?.ifEmpty { null }, type, note?.trim()?.ifEmpty { null })

    suspend fun mergeCandidates(device: DeviceEntity, all: List<DeviceEntity>): List<DeviceEntity> =
        HistoryMerger.mergeCandidates(device, all, dao.seenTogether(device.id).toSet())

    suspend fun merge(aId: Long, bId: Long): Long? = dao.merge(aId, bId)

    private data class Raw(
        val network: NetworkEntity?,
        val devices: List<DeviceEntity>,
        val lastScan: ScanEntity?,
        val scanCount: Int,
        val found: Set<Long>,
    )
}
