package ru.dmitriyt.nodemcunetscanner.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.dmitriyt.nodemcunetscanner.ScannerApp
import ru.dmitriyt.nodemcunetscanner.data.NetworkSummary
import ru.dmitriyt.nodemcunetscanner.session.BoardSession
import ru.dmitriyt.nodemcunetscanner.session.ScanMode
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.WifiScanStatus
import ru.dmitriyt.nodemcunetscanner.wifi.WifiProfile

/** Состояние уровня приложения: сеанс с платой, профили Wi-Fi и список сетей с историей. */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ScannerApp

    val session: StateFlow<SessionState> = app.session.state

    val profiles: StateFlow<List<WifiProfile>> =
        app.profiles.profiles.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val history: StateFlow<List<NetworkSummary>> =
        app.history.summaries.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _profileError = MutableStateFlow(false)
    val profileError: StateFlow<Boolean> = _profileError.asStateFlow()

    fun requestUsbPermission() = app.connector.requestPermissionAgain()

    fun retryHandshake() = app.session.retryHandshake()

    fun addAndConnect(ssid: String, password: String) {
        viewModelScope.launch {
            val profile = app.profiles.add(ssid, password)
            connect(profile)
        }
    }

    fun connect(profile: WifiProfile) {
        viewModelScope.launch {
            val password = try {
                app.profiles.password(profile.id)
            } catch (e: Exception) {
                null
            }
            if (password == null) {
                _profileError.value = true
                return@launch
            }
            _profileError.value = false
            app.session.connectWifi(profile.ssid, password)
        }
    }

    fun deleteProfile(profile: WifiProfile) {
        viewModelScope.launch { app.profiles.delete(profile.id) }
    }

    /**
     * Запускает скан текущей сети и открывает её экран. Полный режим передаёт плате
     * известные устройства сети (hints) для повторной попытки их разбудить.
     */
    fun startScan(mode: ScanMode = ScanMode.QUICK, open: (networkId: Long) -> Unit) {
        val wifi = session.value.wifi ?: return
        viewModelScope.launch {
            val networkId = app.history.ensureNetwork(wifi.ssid, wifi.subnet)
            val hints = if (mode == ScanMode.FULL) app.history.hints(networkId, BoardSession.MAX_HINTS) else emptyList()
            if (app.session.startScan(mode, hints)) open(networkId)
        }
    }

    fun scanWifi() {
        app.session.scanWifi()
    }

    /** Уход с экрана выбора сети: поиск сетей больше не нужен. */
    fun stopWifiScan() {
        if (session.value.wifiScan?.status == WifiScanStatus.RUNNING) app.session.cancelOperation()
    }

    fun cancelOperation() = app.session.cancelOperation()
}
