package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger.Presence
import ru.dmitriyt.nodemcunetscanner.session.ScanHint

/**
 * Устройство для UI: запись Room + производитель + статус относительно последнего скана,
 * сетевые имена/сервисы/атрибуты, автоматическое имя и распознавание.
 */
data class DeviceItem(
    val device: DeviceEntity,
    val vendor: String?,
    /** Null — у сети ещё нет сканов (не бывает для записанных устройств). */
    val presence: Presence?,
    val names: List<DeviceNameEntity> = emptyList(),
    val services: List<DeviceServiceEntity> = emptyList(),
    val attrs: List<DeviceAttrEntity> = emptyList(),
    val autoName: AutoName? = null,
    val recognition: Recognition? = null,
    /** IP из последнего скана, где устройство найдено, по возрастанию. Первый — [DeviceEntity.currentIp]. */
    val ips: List<String> = listOf(device.currentIp),
    /** Известные открытые TCP-порты по возрастанию. */
    val ports: List<DevicePortEntity> = emptyList(),
) {
    /** Сколько ещё IP у устройства кроме показываемого (провод + Wi-Fi и т.п.). */
    val extraIps: Int get() = (ips.size - 1).coerceAtLeast(0)

    val randomMac: Boolean get() = MacAddress.isRandom(device.mac)

    /** Имя для списка: пользовательское, иначе автоматическое. */
    val shownName: String? get() = device.userName?.takeIf { it.isNotBlank() } ?: autoName?.value

    /** Автотип для иконки: только при средней и высокой уверенности. */
    val confidentAutoType: String?
        get() = recognition?.takeIf { (it.confidence ?: Confidence.LOW) >= Confidence.MEDIUM }?.type
}

data class NetworkSnapshot(
    val network: NetworkEntity?,
    val lastScan: ScanEntity?,
    val items: List<DeviceItem>,
    val foundInLast: Set<Long>,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryRepository(
    private val dao: HistoryDao,
    private val oui: OuiDatabase,
    private val recognizer: () -> Recognizer,
) {

    val summaries: Flow<List<NetworkSummary>> = dao.observeSummaries()

    suspend fun ensureNetwork(ssid: String, subnet: String): Long = dao.ensureNetwork(ssid, subnet)

    fun network(networkId: Long): Flow<NetworkSnapshot> {
        val lastScan = dao.observeLastScan(networkId)
        val found = lastScan.flatMapLatest { scan -> scan?.let { dao.observeFoundIds(it.id) } ?: flowOf(emptyList()) }
        val base = combine(
            dao.observeNetwork(networkId),
            dao.observeDevices(networkId),
            lastScan,
            dao.observeScanCount(networkId),
            found,
        ) { network, devices, last, scanCount, foundIds ->
            Raw(network, devices, last, scanCount, foundIds.toSet())
        }
        val extra = combine(
            dao.observeNames(networkId),
            dao.observeServices(networkId),
            dao.observeAttrs(networkId),
            dao.observeCurrentIps(networkId),
            dao.observeNetworkPorts(networkId),
        ) { n, s, a, ips, ports ->
            Extra(
                n.groupBy { it.deviceId },
                s.groupBy { it.deviceId },
                a.groupBy { it.deviceId },
                ips.groupBy({ it.deviceId }, { it.ip }),
                ports.groupBy { it.deviceId }.mapValues { (_, v) -> v.sortedBy { it.port } },
            )
        }
        return combine(base, extra) { raw, ex ->
            val rec = recognizer()
            val items = raw.devices.map { d ->
                val presence = raw.lastScan?.let {
                    HistoryMerger.presence(d, it, d.id in raw.found, lastScanIsFirst = raw.scanCount <= 1)
                }
                val vendor = oui.vendor(d.mac)
                val names = ex.names[d.id].orEmpty()
                val services = ex.services[d.id].orEmpty()
                val attrs = ex.attrs[d.id].orEmpty()
                val ports = ex.ports[d.id].orEmpty()
                val facts = DeviceFacts(
                    vendor = vendor,
                    randomMac = MacAddress.isRandom(d.mac),
                    isGateway = raw.network?.gateway != null && raw.network.gateway == d.currentIp,
                    names = names,
                    services = services,
                    attrs = attrs,
                    ports = ports,
                )
                DeviceItem(
                    d, vendor, presence, names, services, attrs, NameChooser.pick(names, attrs), rec.recognize(facts),
                    ips = currentIps(d, ex.ips[d.id].orEmpty()),
                    ports = ports,
                )
            }
            NetworkSnapshot(raw.network, raw.lastScan, items, raw.found)
        }
    }

    /** Известные устройства сети для «пробуждения» в полном скане: самые свежие сначала. */
    suspend fun hints(networkId: Long, limit: Int): List<ScanHint> =
        dao.observeDevices(networkId).first()
            .sortedByDescending { it.lastSeenAt }
            .take(limit)
            .map { ScanHint(it.currentIp, it.mac) }

    fun ipHistory(deviceId: Long): Flow<List<IpHistoryEntity>> = dao.observeIpHistory(deviceId)

    fun macs(deviceId: Long): Flow<List<String>> = dao.observeMacs(deviceId)

    fun lastPortScan(deviceId: Long): Flow<PortScanEntity?> = dao.observeLastPortScan(deviceId)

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

    private data class Extra(
        val names: Map<Long, List<DeviceNameEntity>>,
        val services: Map<Long, List<DeviceServiceEntity>>,
        val attrs: Map<Long, List<DeviceAttrEntity>>,
        val ips: Map<Long, List<String>>,
        val ports: Map<Long, List<DevicePortEntity>>,
    )
}

/** Текущие IP по возрастанию; показываемый [DeviceEntity.currentIp] всегда первый. */
internal fun currentIps(device: DeviceEntity, observed: List<String>): List<String> =
    listOf(device.currentIp) + observed.distinct().filter { it != device.currentIp }.sortedWith(HistoryMerger.ipOrder)
