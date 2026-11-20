package ru.dmitriyt.nodemcunetscanner.session

import ru.dmitriyt.nodemcunetscanner.data.PortDetails
import ru.dmitriyt.nodemcunetscanner.data.subnetOf

/** Фаза сеанса (docs/architecture.md, раздел 5). */
enum class Phase {
    NO_USB,
    USB_PERMISSION,
    HANDSHAKE,
    WIFI_PROFILE_REQUIRED,
    WIFI_CONNECTING,
    READY,
    SCANNING,
    PINGING,
    PORT_SCANNING,
}

/** Проблема на уровне USB/связи с платой — отображается отдельно от ошибок Wi-Fi. */
sealed interface UsbProblem {
    data object PermissionDenied : UsbProblem
    data class OpenFailed(val detail: String) : UsbProblem
    data object NoResponse : UsbProblem
    data class ProtocolMismatch(val firmware: String?) : UsbProblem
    data object Disconnected : UsbProblem
    data object Timeout : UsbProblem
    data object BoardRebooted : UsbProblem
}

data class BoardInfo(
    val firmware: String,
    val protocol: Int,
    val board: String,
    val mac: String?,
    val capabilities: Set<String> = emptySet(),
) {
    val canScanWifi: Boolean get() = CAP_WIFI_SCAN in capabilities
    val canPing: Boolean get() = CAP_PING in capabilities
    val canFullScan: Boolean get() = CAP_SCAN_FULL in capabilities
    val canHints: Boolean get() = CAP_SCAN_HINTS in capabilities
    val canScanPorts: Boolean get() = CAP_PORTS in capabilities

    companion object {
        const val CAP_WIFI_SCAN = "wifi_scan"
        const val CAP_PING = "ping"
        const val CAP_SCAN_FULL = "scan_full"
        const val CAP_SCAN_HINTS = "scan_hints"
        const val CAP_PORTS = "ports"
    }
}

/** Сеть, которую видит плата. Одна запись на SSID — с самым сильным сигналом. */
data class VisibleNetwork(
    val ssid: String,
    val rssi: Int,
    val channel: Int?,
    val auth: String,
) {
    val secure: Boolean get() = auth != "open"
}

enum class WifiScanStatus { RUNNING, DONE, FAILED, UNSUPPORTED }

data class WifiScanState(
    val status: WifiScanStatus,
    val networks: List<VisibleNetwork> = emptyList(),
    val errorCode: String? = null,
)

data class WifiInfo(
    val ssid: String,
    val ip: String,
    val mask: String,
    val gateway: String,
    val dns: List<String>,
    val rssi: Int?,
    val bssid: String?,
    val boardMac: String?,
) {
    /** Подсеть платы, `192.168.1.0/24`: вместе с SSID определяет сеть для истории. */
    val subnet: String get() = subnetOf(ip, mask) ?: ip

    /** Число адресов узлов в подсети (без network/broadcast). */
    val hostCount: Long
        get() {
            val bits = mask.split('.').mapNotNull { it.toIntOrNull() }.sumOf { Integer.bitCount(it) }
            val hostBits = 32 - bits
            return if (hostBits < 2) 0 else (1L shl hostBits) - 2
        }
}

/** Ошибка Wi-Fi от платы (код протокола) — отображается отдельно от USB. */
data class WifiProblem(val code: String, val message: String)

enum class ScanStatus { RUNNING, DONE, CANCELLED, FAILED }

/** Быстрый режим: ARP, ICMP, reverse DNS. Полный: повторные проходы и все источники имён. */
enum class ScanMode(val wire: String) { QUICK("quick"), FULL("full") }

/** Известное устройство сети, которое плата дополнительно «будит» в полном режиме. */
data class ScanHint(val ip: String, val mac: String?)

data class ScannedDevice(
    val ip: String,
    val mac: String?,
    val source: String,
    val rttMs: Double?,
)

data class ScanState(
    val requestId: String,
    /** Сеть, в которой идёт скан (SSID + подсеть). */
    val ssid: String,
    val subnet: String,
    val status: ScanStatus,
    val stage: String?,
    val completed: Int?,
    val total: Int?,
    val devices: List<ScannedDevice>,
    val mode: ScanMode = ScanMode.QUICK,
    /** Номер повторного прохода и их число (этап `discovery_retry`). */
    val pass: Int? = null,
    val passes: Int? = null,
    val cancelRequested: Boolean = false,
    /** Код причины незавершённости: ошибка платы, USB, тайм-аут. */
    val failureCode: String? = null,
    val failureMessage: String? = null,
    val reportedDevices: Int? = null,
) {
    /** Результат неполный: отменён или прерван ошибкой. */
    val partial: Boolean get() = status == ScanStatus.CANCELLED || status == ScanStatus.FAILED
}

enum class PingStatus { RUNNING, DONE, CANCELLED, FAILED }

/** Ответ на один пакет: [rttMs] = null — таймаут. */
data class PingSample(val seq: Int, val rttMs: Double?)

data class PingSummary(
    val sent: Int,
    val received: Int,
    val lossPercent: Int,
    /** RTT нет, если не пришло ни одного ответа. */
    val rttMinMs: Double?,
    val rttAvgMs: Double?,
    val rttMaxMs: Double?,
)

data class PingState(
    val requestId: String,
    val ip: String,
    val status: PingStatus,
    val count: Int,
    val samples: List<PingSample> = emptyList(),
    val summary: PingSummary? = null,
    val cancelRequested: Boolean = false,
    val failureCode: String? = null,
    val failureMessage: String? = null,
)

/** Профиль TCP-скана: набор популярных портов (версионируется в прошивке), диапазон, все 1–65535. */
enum class PortProfile(val wire: String) { POPULAR("popular"), RANGE("range"), ALL("all") }

enum class PortScanStatus { RUNNING, DONE, CANCELLED, FAILED }

data class OpenPort(val port: Int, val serviceGuess: String?, val details: PortDetails? = null)

/** Счётчики проверенных портов: сумма равна [checked]. `timeouts` — нет ответа, а не доказанная фильтрация. */
data class PortCounts(val checked: Int, val open: Int, val closed: Int, val timeouts: Int, val errors: Int)

data class PortScanState(
    val requestId: String,
    val deviceId: Long,
    val ip: String,
    val profile: PortProfile,
    val from: Int,
    val to: Int,
    val status: PortScanStatus,
    val startedAt: Long,
    /** `ports` — проверка портов, `service_probe` — HTTP/TLS-пробы открытых. */
    val stage: String? = null,
    val completed: Int? = null,
    val total: Int? = null,
    val open: List<OpenPort> = emptyList(),
    /** Порты, на которых connect завершился ошибкой (не таймаут и не RST). */
    val errorPorts: List<Int> = emptyList(),
    val counts: PortCounts? = null,
    val cancelRequested: Boolean = false,
    val failureCode: String? = null,
    val failureMessage: String? = null,
) {
    val running: Boolean get() = status == PortScanStatus.RUNNING
    val partial: Boolean get() = status == PortScanStatus.CANCELLED || status == PortScanStatus.FAILED
}

/** Чем сейчас занята плата: показывается рядом с заблокированными действиями. */
sealed interface BoardBusy {
    data object Connecting : BoardBusy
    data class NetworkScan(val ssid: String) : BoardBusy
    data class Ping(val ip: String) : BoardBusy
    data class Ports(val ip: String, val deviceId: Long) : BoardBusy
}

data class SessionState(
    val phase: Phase = Phase.NO_USB,
    val usbProblem: UsbProblem? = null,
    val board: BoardInfo? = null,
    val wifi: WifiInfo? = null,
    val wifiProblem: WifiProblem? = null,
    val connectingSsid: String? = null,
    val scan: ScanState? = null,
    val wifiScan: WifiScanState? = null,
    val ping: PingState? = null,
    val ports: PortScanState? = null,
) {
    /** Идёт длительная операция платы; null — плата свободна (или не готова). */
    val busy: BoardBusy?
        get() = when (phase) {
            Phase.WIFI_CONNECTING -> BoardBusy.Connecting
            Phase.SCANNING -> BoardBusy.NetworkScan(scan?.ssid ?: "")
            Phase.PINGING -> BoardBusy.Ping(ping?.ip ?: "")
            Phase.PORT_SCANNING -> ports?.let { BoardBusy.Ports(it.ip, it.deviceId) } ?: BoardBusy.Ports("", 0)
            else -> null
        }
}
