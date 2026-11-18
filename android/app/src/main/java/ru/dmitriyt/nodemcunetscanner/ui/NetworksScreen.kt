package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.VisibleNetwork
import ru.dmitriyt.nodemcunetscanner.session.WifiScanStatus
import ru.dmitriyt.nodemcunetscanner.wifi.WifiProfile

/** Выбор сети для платы: сохранённые профили и сети, которые видит сама плата. */
@Composable
fun NetworksScreen(
    state: SessionState,
    profiles: List<WifiProfile>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onConnectProfile: (WifiProfile) -> Unit,
    onDeleteProfile: (WifiProfile) -> Unit,
    onConnectNew: (ssid: String, password: String) -> Unit,
) {
    val canScan = state.board?.canScanWifi == true
    // При открытии экрана сразу ищем сети.
    LaunchedEffect(canScan) { if (canScan) onRefresh() }

    var passwordFor by rememberSaveable { mutableStateOf<String?>(null) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var deleteFor by remember { mutableStateOf<WifiProfile?>(null) }
    val idle = state.phase == Phase.WIFI_PROFILE_REQUIRED || state.phase == Phase.READY
    val scan = state.wifiScan

    val onPick: (VisibleNetwork) -> Unit = { net ->
        val saved = profiles.firstOrNull { it.ssid == net.ssid }
        when {
            saved != null -> onConnectProfile(saved)
            !net.secure -> onConnectNew(net.ssid, "")
            else -> passwordFor = net.ssid
        }
    }

    deleteFor?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text(stringResource(R.string.profile_delete_title, profile.ssid)) },
            text = { Text(stringResource(R.string.profile_delete_text, profile.ssid)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteFor = null
                    onDeleteProfile(profile)
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    Scaffold(topBar = { BackTopBar(title = stringResource(R.string.networks_title), onBack = onBack) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (profiles.isNotEmpty()) {
                item(key = "saved_header") { SectionHeader(stringResource(R.string.networks_saved)) }
                items(profiles, key = { "p:" + it.id }) { profile ->
                    SavedRow(profile, enabled = idle, onConnect = { onConnectProfile(profile) }, onDelete = { deleteFor = profile })
                }
            }

            item(key = "visible_header") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SectionHeader(stringResource(R.string.networks_visible), modifier = Modifier.weight(1f))
                    if (scan?.status == WifiScanStatus.RUNNING) {
                        SmallSpinner(modifier = Modifier.padding(end = 12.dp))
                    } else if (canScan) {
                        TextButton(onClick = onRefresh, enabled = idle) { Text(stringResource(R.string.action_refresh)) }
                    }
                }
            }
            item(key = "visible_status") {
                val text = when {
                    !canScan || scan?.status == WifiScanStatus.UNSUPPORTED -> stringResource(R.string.networks_unsupported)
                    scan == null || (scan.status == WifiScanStatus.RUNNING && scan.networks.isEmpty()) ->
                        stringResource(R.string.networks_searching)
                    scan.status == WifiScanStatus.FAILED -> stringResource(R.string.networks_failed)
                    scan.networks.isEmpty() -> stringResource(R.string.networks_empty)
                    else -> null
                }
                if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(scan?.networks.orEmpty(), key = { "v:" + it.ssid }) { net ->
                VisibleRow(net, saved = profiles.any { it.ssid == net.ssid }, enabled = idle, onClick = { onPick(net) })
            }

            item(key = "manual") {
                OutlinedButton(onClick = { manual = true }, enabled = idle, modifier = Modifier.padding(top = 8.dp)) {
                    Text(stringResource(R.string.action_manual_network))
                }
            }
            item(key = "note") {
                Text(stringResource(R.string.profile_secret_note), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    passwordFor?.let { ssid ->
        NetworkDialog(
            initialSsid = ssid,
            ssidEditable = false,
            onDismiss = { passwordFor = null },
            onSave = { s, p ->
                passwordFor = null
                onConnectNew(s, p)
            },
        )
    }
    if (manual) {
        NetworkDialog(
            initialSsid = "",
            ssidEditable = true,
            onDismiss = { manual = false },
            onSave = { s, p ->
                manual = false
                onConnectNew(s, p)
            },
        )
    }
}

@Composable
private fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

@Composable
private fun SavedRow(profile: WifiProfile, enabled: Boolean, onConnect: () -> Unit, onDelete: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Text(profile.ssid, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
            TextButton(onClick = onDelete, enabled = enabled) { Text(stringResource(R.string.action_delete)) }
            Button(onClick = onConnect, enabled = enabled) { Text(stringResource(R.string.action_connect)) }
        }
    }
}

@Composable
private fun VisibleRow(net: VisibleNetwork, saved: Boolean, enabled: Boolean, onClick: () -> Unit) {
    // Card(onClick) клипует рипл формой карточки; в неактивном состоянии вид прежний.
    Card(
        onClick = onClick,
        enabled = enabled,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(net.ssid, fontWeight = FontWeight.Medium)
                val details = buildList {
                    add(stringResource(R.string.wifi_rssi_value, net.rssi))
                    net.channel?.let { add(stringResource(R.string.networks_channel, it)) }
                    if (saved) add(stringResource(R.string.networks_saved_mark))
                }.joinToString(" · ")
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            if (net.secure) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.networks_secured),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NetworkDialog(
    initialSsid: String,
    ssidEditable: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var ssid by rememberSaveable { mutableStateOf(initialSsid) }
    // Пароль не сохраняется в saved state (не переживает смерть процесса).
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (ssidEditable) stringResource(R.string.add_network_title) else ssid) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ssidEditable) {
                    OutlinedTextField(
                        value = ssid,
                        onValueChange = { ssid = it.take(32) },
                        label = { Text(stringResource(R.string.field_ssid)) },
                        singleLine = true,
                    )
                }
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
