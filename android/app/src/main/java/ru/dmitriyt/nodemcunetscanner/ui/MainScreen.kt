package ru.dmitriyt.nodemcunetscanner.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.ScanState
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus
import ru.dmitriyt.nodemcunetscanner.session.ScannedDevice
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.UsbProblem
import ru.dmitriyt.nodemcunetscanner.session.WifiInfo
import ru.dmitriyt.nodemcunetscanner.wifi.WifiProfile

private const val LARGE_SUBNET_HOSTS = 1024L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    val state by vm.session.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val profileError by vm.profileError.collectAsStateWithLifecycle()
    var showNetworks by rememberSaveable { mutableStateOf(false) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var confirmLargeScan by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val handshakeOk = state.board != null
    val networksVisible = handshakeOk &&
        (state.phase == Phase.WIFI_PROFILE_REQUIRED || state.phase == Phase.WIFI_CONNECTING ||
            (showNetworks && state.phase == Phase.READY))
    val scan = state.scan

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
            item(key = "board") {
                BoardCard(
                    state,
                    onGrant = vm::requestUsbPermission,
                    onRetry = vm::retryHandshake,
                    onOpenSettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                )
            }
            if (handshakeOk) {
                item(key = "wifi") {
                    WifiCard(
                        state = state,
                        profiles = profiles,
                        showProfiles = networksVisible,
                        profileError = profileError,
                        onToggleProfiles = { showNetworks = !showNetworks },
                        onConnect = { showNetworks = false; vm.connect(it) },
                        onDelete = vm::deleteProfile,
                        onAdd = { showAddDialog = true },
                    )
                }
            }
            if (state.phase == Phase.READY || state.phase == Phase.SCANNING || scan != null) {
                item(key = "scan") {
                    ScanCard(
                        state = state,
                        onScan = {
                            val hosts = state.wifi?.hostCount ?: 0
                            if (hosts > LARGE_SUBNET_HOSTS) confirmLargeScan = true else vm.startScan()
                        },
                        onCancel = vm::cancelOperation,
                    )
                }
                state.wifi?.let { wifi -> item(key = "self") { SelfRow(wifi) } }
                if (scan != null) {
                    items(scan.devices, key = { it.mac ?: it.ip }) { DeviceRow(it) }
                }
            }
        }
    }

    if (showAddDialog) {
        AddNetworkDialog(
            onDismiss = { showAddDialog = false },
            onSave = { ssid, password ->
                showAddDialog = false
                showNetworks = false
                vm.addAndConnect(ssid, password)
            },
        )
    }
    if (confirmLargeScan) {
        AlertDialog(
            onDismissRequest = { confirmLargeScan = false },
            title = { Text(stringResource(R.string.scan_large_subnet_title)) },
            text = { Text(stringResource(R.string.scan_large_subnet_text, state.wifi?.hostCount?.toInt() ?: 0)) },
            confirmButton = {
                TextButton(onClick = { confirmLargeScan = false; vm.startScan() }) {
                    Text(stringResource(R.string.action_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLargeScan = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

// ---- Плата / USB ----------------------------------------------------------------------

@Composable
private fun BoardCard(state: SessionState, onGrant: () -> Unit, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    SectionCard(title = stringResource(R.string.board_title)) {
        val status = when (state.phase) {
            Phase.NO_USB -> stringResource(R.string.usb_no_device)
            Phase.USB_PERMISSION -> stringResource(R.string.usb_permission_wait)
            Phase.HANDSHAKE -> stringResource(R.string.usb_handshake)
            else -> stringResource(R.string.usb_ready)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.phase == Phase.HANDSHAKE && state.usbProblem !is UsbProblem.NoResponse &&
                state.usbProblem !is UsbProblem.ProtocolMismatch
            ) {
                CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp).width(18.dp), strokeWidth = 2.dp)
            }
            Text(status, style = MaterialTheme.typography.bodyLarge)
        }
        state.board?.let {
            Text(
                stringResource(R.string.firmware_info, it.firmware, it.protocol, it.board),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        state.usbProblem?.let { problem ->
            ProblemBox(
                prefix = stringResource(R.string.usb_error_prefix),
                text = usbProblemText(problem),
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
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
private fun usbProblemText(problem: UsbProblem): String = when (problem) {
    UsbProblem.PermissionDenied -> stringResource(R.string.usb_permission_denied)
    is UsbProblem.OpenFailed -> stringResource(R.string.usb_open_failed, problem.detail)
    UsbProblem.NoResponse -> stringResource(R.string.usb_no_response)
    is UsbProblem.ProtocolMismatch -> problem.firmware?.let { stringResource(R.string.usb_protocol_mismatch_fw, it) }
        ?: stringResource(R.string.usb_protocol_mismatch)
    UsbProblem.Disconnected -> stringResource(R.string.usb_disconnected)
    UsbProblem.Timeout -> stringResource(R.string.usb_timeout)
    UsbProblem.BoardRebooted -> stringResource(R.string.usb_rebooted)
}

// ---- Wi-Fi ------------------------------------------------------------------------------

@Composable
private fun WifiCard(
    state: SessionState,
    profiles: List<WifiProfile>,
    showProfiles: Boolean,
    profileError: Boolean,
    onToggleProfiles: () -> Unit,
    onConnect: (WifiProfile) -> Unit,
    onDelete: (WifiProfile) -> Unit,
    onAdd: () -> Unit,
) {
    SectionCard(title = stringResource(R.string.wifi_title)) {
        val wifi = state.wifi
        when {
            state.phase == Phase.WIFI_CONNECTING -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp).width(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.wifi_connecting, state.connectingSsid ?: ""))
            }
            wifi != null -> WifiDetails(wifi)
            else -> Text(stringResource(R.string.wifi_choose))
        }
        state.wifiProblem?.let { p ->
            ProblemBox(
                prefix = stringResource(R.string.wifi_error_prefix),
                text = protocolErrorText(p.code, p.message),
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (profileError) {
            ProblemBox(
                prefix = stringResource(R.string.wifi_error_prefix),
                text = stringResource(R.string.profile_decrypt_failed),
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (wifi != null && state.phase == Phase.READY) {
            TextButton(onClick = onToggleProfiles) {
                Text(stringResource(if (showProfiles) R.string.action_hide_networks else R.string.action_change_network))
            }
        }
        if (showProfiles) {
            val busy = state.phase == Phase.WIFI_CONNECTING
            if (profiles.isEmpty()) {
                Text(stringResource(R.string.wifi_no_profiles), style = MaterialTheme.typography.bodyMedium)
            }
            profiles.forEach { profile ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(profile.ssid, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    TextButton(onClick = { onDelete(profile) }, enabled = !busy) {
                        Text(stringResource(R.string.action_delete))
                    }
                    Button(onClick = { onConnect(profile) }, enabled = !busy) {
                        Text(stringResource(R.string.action_connect))
                    }
                }
            }
            OutlinedButton(onClick = onAdd, enabled = !busy) { Text(stringResource(R.string.action_add_network)) }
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
private fun AddNetworkDialog(onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var ssid by rememberSaveable { mutableStateOf("") }
    // Пароль не сохраняется в saved state (не переживает смерть процесса).
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_network_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ssid,
                    onValueChange = { ssid = it.take(32) },
                    label = { Text(stringResource(R.string.field_ssid)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it.take(64) },
                    label = { Text(stringResource(R.string.field_password)) },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = visible, onCheckedChange = { visible = it })
                    Text(stringResource(R.string.show_password))
                }
                Text(stringResource(R.string.profile_secret_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(ssid.trim(), password) }, enabled = ssid.isNotBlank()) {
                Text(stringResource(R.string.action_save_connect))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ---- Сканирование --------------------------------------------------------------------------

@Composable
private fun ScanCard(state: SessionState, onScan: () -> Unit, onCancel: () -> Unit) {
    val scan = state.scan
    SectionCard(title = stringResource(R.string.scan_title)) {
        val running = scan?.status == ScanStatus.RUNNING
        if (running) {
            ScanProgress(scan!!)
            OutlinedButton(onClick = onCancel, enabled = !scan.cancelRequested) {
                Text(stringResource(if (scan.cancelRequested) R.string.scan_cancelling else R.string.action_cancel_scan))
            }
        } else {
            scan?.let { ScanSummary(it) }
            Button(onClick = onScan, enabled = state.phase == Phase.READY) {
                Text(stringResource(if (scan == null) R.string.action_scan else R.string.action_scan_again))
            }
        }
        if (scan != null) {
            Text(
                stringResource(if (scan.partial) R.string.scan_partial_hint else R.string.scan_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ScanProgress(scan: ScanState) {
    val stage = when (scan.stage) {
        "discovery" -> stringResource(R.string.scan_stage_discovery)
        "discovery_retry" -> stringResource(R.string.scan_stage_retry)
        "rtt" -> stringResource(R.string.scan_stage_rtt)
        null -> stringResource(R.string.scan_running)
        else -> scan.stage
    }
    val completed = scan.completed
    val total = scan.total
    if (completed != null && total != null && total > 0) {
        Text(stringResource(R.string.scan_progress, stage, completed, total))
        LinearProgressIndicator(
            progress = { completed.toFloat() / total },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        Text(stage)
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ScanSummary(scan: ScanState) {
    val count = scan.devices.size
    when (scan.status) {
        ScanStatus.DONE -> Text(stringResource(R.string.scan_done, count), fontWeight = FontWeight.Medium)
        ScanStatus.CANCELLED -> ProblemBox(
            prefix = null,
            text = stringResource(R.string.scan_cancelled, count),
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        ScanStatus.FAILED -> ProblemBox(
            prefix = null,
            text = stringResource(
                R.string.scan_failed,
                protocolErrorText(scan.failureCode ?: "", scan.failureMessage ?: ""),
                count,
            ),
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer,
        )
        ScanStatus.RUNNING -> Unit
    }
}

@Composable
private fun SelfRow(wifi: WifiInfo) {
    DeviceLine(
        ip = wifi.ip,
        mac = wifi.boardMac?.lowercase(),
        secondary = stringResource(R.string.this_board),
        highlight = true,
    )
}

@Composable
private fun DeviceRow(device: ScannedDevice) {
    val rtt = device.rttMs?.let { stringResource(R.string.device_rtt, it) }
    DeviceLine(
        ip = device.ip,
        mac = device.mac,
        secondary = listOfNotNull(device.source.uppercase(), rtt).joinToString(" · "),
        highlight = false,
    )
}

@Composable
private fun DeviceLine(ip: String, mac: String?, secondary: String, highlight: Boolean) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (highlight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(ip, fontWeight = FontWeight.SemiBold)
                Text(
                    mac ?: stringResource(R.string.device_no_mac),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(secondary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- Общие элементы -----------------------------------------------------------------------

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun ProblemBox(prefix: String?, text: String, container: Color, content: Color) {
    Card(colors = CardDefaults.cardColors(containerColor = container, contentColor = content)) {
        Text(
            text = if (prefix != null) "$prefix: $text" else text,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun KeyValue(key: String, value: String) {
    Row {
        Text(key, modifier = Modifier.width(96.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun protocolErrorText(code: String, fallback: String): String = when (code) {
    "WIFI_NOT_FOUND" -> stringResource(R.string.err_WIFI_NOT_FOUND)
    "WIFI_AUTH_FAILED" -> stringResource(R.string.err_WIFI_AUTH_FAILED)
    "WIFI_DHCP_TIMEOUT" -> stringResource(R.string.err_WIFI_DHCP_TIMEOUT)
    "WIFI_ERROR" -> stringResource(R.string.err_WIFI_ERROR)
    "WIFI_LOST" -> stringResource(R.string.err_WIFI_LOST)
    "BUSY" -> stringResource(R.string.err_BUSY)
    "NOT_READY" -> stringResource(R.string.err_NOT_READY)
    "QUEUE_OVERFLOW" -> stringResource(R.string.err_QUEUE_OVERFLOW)
    "OUT_OF_MEMORY" -> stringResource(R.string.err_OUT_OF_MEMORY)
    "SUBNET_TOO_LARGE" -> stringResource(R.string.err_SUBNET_TOO_LARGE)
    "SUBNET_UNSUPPORTED" -> stringResource(R.string.err_SUBNET_UNSUPPORTED)
    "USB_TIMEOUT" -> stringResource(R.string.err_USB_TIMEOUT)
    "USB_DISCONNECTED" -> stringResource(R.string.err_USB_DISCONNECTED)
    "BOARD_REBOOTED" -> stringResource(R.string.err_BOARD_REBOOTED)
    else -> if (fallback.isNotBlank()) "$code: $fallback" else code
}
