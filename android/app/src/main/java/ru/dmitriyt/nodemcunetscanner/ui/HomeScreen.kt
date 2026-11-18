package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.data.NetworkSummary
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.ScanState
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.UsbProblem
import ru.dmitriyt.nodemcunetscanner.session.WifiInfo

private const val LARGE_SUBNET_HOSTS = 1024L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: SessionState,
    profileError: Boolean,
    history: List<NetworkSummary>,
    onGrantUsb: () -> Unit,
    onRetryHandshake: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenNetworks: () -> Unit,
    onStartScan: () -> Unit,
    onOpenResults: () -> Unit,
    onOpenNetwork: (Long) -> Unit,
) {
    var confirmLargeScan by remember { mutableStateOf(false) }
    val startScan = {
        val hosts = state.wifi?.hostCount ?: 0
        if (hosts > LARGE_SUBNET_HOSTS) confirmLargeScan = true else onStartScan()
    }

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "board") { BoardCard(state, onGrantUsb, onRetryHandshake, onOpenAppSettings) }
            if (state.board != null) {
                item(key = "wifi") { WifiCard(state, profileError, onOpenNetworks) }
            }
            if (state.wifi != null || state.scan != null) {
                item(key = "scan") { ScanEntryCard(state, startScan, onOpenResults) }
            }
            if (history.isNotEmpty()) {
                item(key = "history") { HistoryCard(history, onOpenNetwork) }
            }
        }
    }

    if (confirmLargeScan) {
        AlertDialog(
            onDismissRequest = { confirmLargeScan = false },
            title = { Text(stringResource(R.string.scan_large_subnet_title)) },
            text = { Text(stringResource(R.string.scan_large_subnet_text, state.wifi?.hostCount?.toInt() ?: 0)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLargeScan = false
                    onStartScan()
                }) { Text(stringResource(R.string.action_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLargeScan = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun BoardCard(state: SessionState, onGrant: () -> Unit, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    SectionCard(title = stringResource(R.string.board_title)) {
        val status = when (state.phase) {
            Phase.NO_USB -> stringResource(R.string.usb_no_device)
            Phase.USB_PERMISSION -> stringResource(R.string.usb_permission_wait)
            Phase.HANDSHAKE -> stringResource(R.string.usb_handshake)
            else -> stringResource(R.string.usb_ready)
        }
        val handshaking = state.phase == Phase.HANDSHAKE &&
            state.usbProblem !is UsbProblem.NoResponse && state.usbProblem !is UsbProblem.ProtocolMismatch
        if (handshaking) SpinnerText(status) else Text(status, style = MaterialTheme.typography.bodyLarge)
        state.board?.let {
            Text(
                stringResource(R.string.firmware_info, it.firmware, it.protocol, it.board),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        state.usbProblem?.let { UsbProblemBox(it) }
        if (state.phase == Phase.USB_PERMISSION && state.usbProblem == UsbProblem.PermissionDenied) {
            Text(stringResource(R.string.usb_permission_hint), style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.phase == Phase.USB_PERMISSION) {
                Button(onClick = onGrant) { Text(stringResource(R.string.action_grant_usb)) }
                if (state.usbProblem == UsbProblem.PermissionDenied) {
                    OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.action_app_settings)) }
                }
            }
            if (state.phase == Phase.HANDSHAKE && state.usbProblem is UsbProblem.NoResponse) {
                OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
            }
        }
    }
}

@Composable
private fun WifiCard(state: SessionState, profileError: Boolean, onOpenNetworks: () -> Unit) {
    SectionCard(title = stringResource(R.string.wifi_title)) {
        val wifi = state.wifi
        when {
            state.phase == Phase.WIFI_CONNECTING -> SpinnerText(stringResource(R.string.wifi_connecting, state.connectingSsid ?: ""))
            wifi != null -> WifiDetails(wifi)
            else -> Text(stringResource(R.string.wifi_not_connected), style = MaterialTheme.typography.bodyLarge)
        }
        state.wifiProblem?.let { WifiProblemBox(protocolErrorText(it.code, it.message)) }
        if (profileError) WifiProblemBox(stringResource(R.string.profile_decrypt_failed))
        val canChoose = state.phase == Phase.WIFI_PROFILE_REQUIRED || state.phase == Phase.READY
        if (wifi == null) {
            Button(onClick = onOpenNetworks, enabled = canChoose) { Text(stringResource(R.string.action_choose_network)) }
        } else {
            OutlinedButton(onClick = onOpenNetworks, enabled = canChoose) { Text(stringResource(R.string.action_change_network)) }
        }
    }
}

@Composable
private fun WifiDetails(wifi: WifiInfo) {
    Text(stringResource(R.string.wifi_connected, wifi.ssid), style = MaterialTheme.typography.bodyLarge)
    KeyValue(stringResource(R.string.wifi_ip), wifi.ip)
    KeyValue(stringResource(R.string.wifi_mask), wifi.mask)
    KeyValue(stringResource(R.string.wifi_gateway), wifi.gateway)
    if (wifi.dns.isNotEmpty()) KeyValue(stringResource(R.string.wifi_dns), wifi.dns.joinToString(", "))
    wifi.rssi?.let { KeyValue(stringResource(R.string.wifi_rssi), stringResource(R.string.wifi_rssi_value, it)) }
}

@Composable
private fun ScanEntryCard(state: SessionState, onStartScan: () -> Unit, onOpenResults: () -> Unit) {
    SectionCard(title = stringResource(R.string.scan_title)) {
        val scan = state.scan
        if (scan != null) Text(lastResultText(scan), fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onStartScan, enabled = state.phase == Phase.READY) {
                Text(stringResource(R.string.action_scan_network))
            }
            if (scan != null) {
                OutlinedButton(onClick = onOpenResults) { Text(stringResource(R.string.action_open_results)) }
            }
        }
        if (state.wifi == null && scan != null) {
            Text(stringResource(R.string.scan_needs_wifi), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun lastResultText(scan: ScanState): String {
    val count = scan.devices.size
    return when (scan.status) {
        ScanStatus.RUNNING -> stringResource(R.string.scan_running)
        ScanStatus.DONE -> stringResource(R.string.scan_last_result, count)
        ScanStatus.CANCELLED, ScanStatus.FAILED -> stringResource(R.string.scan_last_result_partial, count)
    }
}

/** Сети, у которых есть история сканирований; открываются и без платы. */
@Composable
private fun HistoryCard(history: List<NetworkSummary>, onOpen: (Long) -> Unit) {
    SectionCard(title = stringResource(R.string.history_title)) {
        history.forEach { n ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(n.id) }
                    .padding(vertical = 6.dp),
            ) {
                Text(n.ssid, fontWeight = FontWeight.Medium)
                val time = n.lastScanAt?.let { formatTime(it) } ?: ""
                Text(
                    stringResource(
                        if (n.lastScanStatus?.partial == true) R.string.history_row_partial else R.string.history_row,
                        n.subnet,
                        n.deviceCount,
                        time,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
