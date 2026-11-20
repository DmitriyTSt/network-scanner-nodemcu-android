package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.data.ServiceRules
import ru.dmitriyt.nodemcunetscanner.session.PortProfile
import ru.dmitriyt.nodemcunetscanner.session.SessionState

/**
 * Экран TCP-портов устройства: управление сканом сверху, ниже — открытые порты из истории
 * плоским списком (тап — открыть порт) и итог последней проверки.
 */
@Composable
fun PortsScreen(
    state: SessionState,
    ui: DeviceUi?,
    serviceRules: ServiceRules,
    onBack: () -> Unit,
    onStart: (PortProfile, Int, Int) -> Unit,
    onCancelOperation: () -> Unit,
    onOpenPortsOf: (deviceId: Long) -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val ip = ui?.item?.device?.currentIp
    val openPort = rememberPortOpener(ip, snackbar)

    Scaffold(
        topBar = {
            BackTopBar(
                title = stringResource(R.string.ports_title),
                subtitle = ui?.item?.let { "${it.displayName()} · ${it.device.currentIp}" },
                onBack = onBack,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (ui == null) return@Scaffold
        val device = ui.item.device
        val running = state.ports?.takeIf { it.running }
        Column(modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            // Скан другого устройства — плашкой над списком; свой ход виден в блоке управления.
            if (running != null && running.deviceId != device.id) {
                PortScanBanner(state, onOpenPortsOf, onCancelOperation, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
            ) {
                item(key = "controls") {
                    PortControls(state, ui, onStart, onCancelOperation, modifier = Modifier.padding(horizontal = 16.dp))
                }
                val ports = ui.item.ports
                if (ports.isNotEmpty()) {
                    item(key = "header") {
                        Text(
                            stringResource(R.string.ports_open_title, ports.size),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp),
                        )
                    }
                    itemsIndexed(ports, key = { _, row -> "port-${row.port}" }) { index, row ->
                        // Разделитель — вне кликабельной строки, чтобы ripple закрашивал только её.
                        if (index > 0) HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        PortRow(row, device.currentIp, serviceRules, onOpen = { openPort(row) })
                    }
                }
                item(key = "summary") {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (ports.isNotEmpty()) Hint(stringResource(R.string.ports_guess_hint))
                        if (running?.deviceId != device.id) LastPortScan(ui.lastPortScan, ports.isEmpty())
                    }
                }
            }
        }
    }
}
