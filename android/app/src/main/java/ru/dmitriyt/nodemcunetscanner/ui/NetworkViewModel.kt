package ru.dmitriyt.nodemcunetscanner.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import ru.dmitriyt.nodemcunetscanner.ScannerApp
import ru.dmitriyt.nodemcunetscanner.data.NetworkSnapshot

class NetworkViewModel(app: ScannerApp, networkId: Long) : ViewModel() {

    val snapshot: StateFlow<NetworkSnapshot?> =
        app.history.network(networkId).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Производитель самой платы (Espressif) для её строки в списке. */
    val boardVendor: StateFlow<String?> = app.session.state
        .map { it.wifi?.boardMac?.lowercase() }
        .distinctUntilChanged()
        .map { app.history.vendor(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
