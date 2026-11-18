package ru.dmitriyt.nodemcunetscanner.session

/** Фаза сеанса (docs/architecture.md, раздел 5). */
enum class Phase {
    NO_USB,
    USB_PERMISSION,
    HANDSHAKE,
    WIFI_PROFILE_REQUIRED,
    WIFI_CONNECTING,
    READY,
    SCANNING,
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

    companion object {
        const val CAP_WIFI_SCAN = "wifi_scan"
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

data class ScannedDevice(
    val ip: String,
    val mac: String?,
    val source: String,
    val rttMs: Double?,
)

data class ScanState(
    val requestId: String,
    val status: ScanStatus,
    val stage: String?,
    val completed: Int?,
    val total: Int?,
    val devices: List<ScannedDevice>,
    val cancelRequested: Boolean = false,
    /** Код причины незавершённости: ошибка платы, USB, тайм-аут. */
    val failureCode: String? = null,
    val failureMessage: String? = null,
    val reportedDevices: Int? = null,
) {
    /** Результат неполный: отменён или прерван ошибкой. */
    val partial: Boolean get() = status == ScanStatus.CANCELLED || status == ScanStatus.FAILED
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
)
