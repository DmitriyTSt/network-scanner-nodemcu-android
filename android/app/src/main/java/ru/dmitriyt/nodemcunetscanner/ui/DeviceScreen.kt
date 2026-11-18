package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.data.DeviceItem
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger.Presence
import ru.dmitriyt.nodemcunetscanner.data.IpHistoryEntity
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.PingState
import ru.dmitriyt.nodemcunetscanner.session.PingStatus
import ru.dmitriyt.nodemcunetscanner.session.SessionState

/** Имя для заголовков: пользовательское → производитель → «Неизвестное устройство». */
@Composable
fun DeviceItem.displayName(): String =
    device.userName?.takeIf { it.isNotBlank() } ?: vendor ?: stringResource(R.string.device_unknown_name)

@Composable
fun DeviceScreen(
    state: SessionState,
    ui: DeviceUi?,
    onBack: () -> Unit,
    onSave: (name: String?, type: DeviceType?, note: String?) -> Unit,
    onPing: () -> Unit,
    onCancelPing: () -> Unit,
    loadCandidates: suspend () -> List<DeviceItem>,
    onMerge: (otherId: Long) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var confirmMerge by remember { mutableStateOf<DeviceItem?>(null) }

    Scaffold(
        topBar = {
            BackTopBar(
                title = ui?.item?.displayName() ?: "",
                subtitle = ui?.item?.device?.currentIp,
                onBack = onBack,
                actions = {
                    if (ui != null) {
                        IconButton(onClick = { editing = true }) {
                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (ui == null) return@Scaffold
        val item = ui.item
        val d = item.device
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
            ui.suggestion?.let { s ->
                item(key = "suggestion") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.merge_suggestion, s.displayName(), s.device.currentIp))
                            Button(onClick = { confirmMerge = s }) { Text(stringResource(R.string.action_merge)) }
                        }
                    }
                }
            }
            item(key = "info") { InfoCard(item) }
            item(key = "ping") { PingCard(state, ui, onPing, onCancelPing) }
            val ips = collapseIpHistory(ui.ipHistory)
            if (ips.size > 1) {
                item(key = "ips") {
                    SectionCard(title = stringResource(R.string.ip_history_title)) {
                        ips.forEach { h ->
                            KeyValueWide(h.ip, stringResource(R.string.ip_history_row, formatTime(h.firstSeenAt), formatTime(h.lastSeenAt)))
                        }
                    }
                }
            }
            if (ui.oldMacs.isNotEmpty()) {
                item(key = "macs") {
                    SectionCard(title = stringResource(R.string.macs_title)) {
                        ui.oldMacs.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
                    }
                }
            }
            if (item.randomMac) {
                item(key = "merge") {
                    OutlinedButton(onClick = { picking = true }) { Text(stringResource(R.string.action_merge_with)) }
                }
            }
        }

        if (editing) {
            EditDialog(
                initialName = d.userName ?: "",
                initialType = DeviceType.of(d.userType),
                initialNote = d.note ?: "",
                onDismiss = { editing = false },
                onSave = { name, type, note ->
                    editing = false
                    onSave(name, type, note)
                },
            )
        }
        if (picking) {
            MergePickDialog(
                load = loadCandidates,
                onDismiss = { picking = false },
                onPick = {
                    picking = false
                    confirmMerge = it
                },
            )
        }
        confirmMerge?.let { other ->
            AlertDialog(
                onDismissRequest = { confirmMerge = null },
                title = { Text(stringResource(R.string.merge_confirm_title)) },
                text = { Text(stringResource(R.string.merge_confirm_text, item.labelWithMac(), other.labelWithMac())) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmMerge = null
                        onMerge(other.device.id)
                    }) { Text(stringResource(R.string.action_merge)) }
                },
                dismissButton = { TextButton(onClick = { confirmMerge = null }) { Text(stringResource(R.string.action_cancel)) } },
            )
        }
    }
}

/** Имя с MAC: у двух «неизвестных» устройств иначе не отличить, что с чем объединяется. */
@Composable
private fun DeviceItem.labelWithMac(): String = device.mac?.let { "${displayName()} ($it)" } ?: displayName()

/**
 * Подряд идущие периоды с одним IP склеиваются (после объединения записей они дублируются),
 * новые сверху. A → B → A остаётся тремя строками.
 */
private fun collapseIpHistory(entries: List<IpHistoryEntity>): List<IpHistoryEntity> {
    val result = mutableListOf<IpHistoryEntity>()
    for (e in entries.sortedBy { it.firstSeenAt }) {
        val last = result.lastOrNull()
        if (last != null && last.ip == e.ip) {
            result[result.lastIndex] = last.copy(
                firstSeenAt = minOf(last.firstSeenAt, e.firstSeenAt),
                lastSeenAt = maxOf(last.lastSeenAt, e.lastSeenAt),
            )
        } else {
            result += e
        }
    }
    return result.reversed()
}

@Composable
private fun InfoCard(item: DeviceItem) {
    val d = item.device
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val type = DeviceType.of(d.userType)
                Icon(type?.icon ?: TypeIcons.unknown, contentDescription = null)
                Text(
                    type?.let { stringResource(it.label) } ?: stringResource(R.string.type_none),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (item.presence == Presence.NEW) Badge(stringResource(R.string.device_new))
            }
            HorizontalDivider()
            KeyValueWide(stringResource(R.string.field_ip), d.currentIp, mono = true)
            KeyValueWide(
                stringResource(R.string.field_mac),
                (d.mac ?: stringResource(R.string.device_no_mac)) + if (item.randomMac) " " + stringResource(R.string.device_random) else "",
                mono = true,
            )
            KeyValueWide(
                stringResource(R.string.field_vendor),
                item.vendor ?: stringResource(if (item.randomMac) R.string.vendor_random else R.string.vendor_unknown),
            )
            d.userName?.takeIf { it.isNotBlank() }?.let { KeyValueWide(stringResource(R.string.field_name), it) }
            d.note?.takeIf { it.isNotBlank() }?.let { KeyValueWide(stringResource(R.string.field_note), it) }
            item.presence?.let { KeyValueWide(stringResource(R.string.field_status), presenceText(it)) }
            KeyValueWide(stringResource(R.string.field_first_seen), formatTime(d.firstSeenAt))
            KeyValueWide(stringResource(R.string.field_last_seen), formatTime(d.lastSeenAt))
            if (item.randomMac) {
                Text(
                    stringResource(R.string.random_mac_explain),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun presenceText(p: Presence): String = stringResource(
    when (p) {
        Presence.FOUND -> R.string.presence_found
        Presence.NEW -> R.string.presence_new
        Presence.PENDING -> R.string.presence_pending
        Presence.NOT_DETECTED -> R.string.presence_not_detected
        Presence.UNCHECKED -> R.string.presence_unchecked
    },
)

@Composable
private fun PingCard(state: SessionState, ui: DeviceUi, onPing: () -> Unit, onCancel: () -> Unit) {
    val ip = ui.item.device.currentIp
    val ping: PingState? = state.ping?.takeIf { it.ip == ip }
    val running = ping?.status == PingStatus.RUNNING
    SectionCard(title = stringResource(R.string.ping_title)) {
        val network = ui.network
        val onNetwork = state.isOn(network)
        val blocker = when {
            running -> null
            !onNetwork -> stringResource(R.string.ping_unavailable_network, network?.ssid ?: "")
            state.board?.canPing != true -> stringResource(R.string.ping_unsupported)
            state.phase != Phase.READY -> stringResource(R.string.ping_busy)
            else -> null
        }
        Text(stringResource(R.string.ping_params), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (blocker != null) Text(blocker, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // Кнопка всегда на одном месте и одной ширины, лоадер — справа от неё.
            val buttonModifier = Modifier.widthIn(min = 140.dp)
            if (running) {
                OutlinedButton(onClick = onCancel, enabled = !ping.cancelRequested, modifier = buttonModifier) {
                    Text(stringResource(if (ping.cancelRequested) R.string.scan_cancelling else R.string.action_cancel))
                }
                SmallSpinner()
            } else {
                Button(onClick = onPing, enabled = blocker == null, modifier = buttonModifier) { Text(stringResource(R.string.action_ping)) }
            }
        }
        if (ping != null) {
            ping.samples.forEach { s ->
                Text(
                    if (s.rttMs != null) stringResource(R.string.ping_reply, s.seq, s.rttMs) else stringResource(R.string.ping_timeout, s.seq),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            ping.summary?.let { sum ->
                Text(stringResource(R.string.ping_summary, sum.received, sum.sent, sum.lossPercent), fontWeight = FontWeight.Medium)
            }
            when (ping.status) {
                PingStatus.CANCELLED -> Text(stringResource(R.string.ping_cancelled))
                PingStatus.FAILED -> Text(
                    stringResource(R.string.ping_failed, protocolErrorText(ping.failureCode ?: "", ping.failureMessage ?: "")),
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Unit
            }
        }
    }
}

@Composable
private fun KeyValueWide(key: String, value: String, mono: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val style = MaterialTheme.typography.bodyMedium
        Text(key, modifier = Modifier.weight(0.4f), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.weight(0.6f), style = style, fontFamily = if (mono) FontFamily.Monospace else null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditDialog(
    initialName: String,
    initialType: DeviceType?,
    initialNote: String,
    onDismiss: () -> Unit,
    onSave: (String?, DeviceType?, String?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var type by rememberSaveable { mutableStateOf(initialType) }
    var note by rememberSaveable { mutableStateOf(initialNote) }
    var expanded by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_device_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                    OutlinedTextField(
                        value = type?.let { stringResource(it.label) } ?: stringResource(R.string.type_none),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.field_type)) },
                        leadingIcon = { Icon(type?.icon ?: TypeIcons.unknown, contentDescription = null) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    )
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.type_none)) },
                            leadingIcon = { Icon(TypeIcons.unknown, contentDescription = null) },
                            onClick = {
                                type = null
                                expanded = false
                            },
                        )
                        DeviceType.entries.forEach { t ->
                            DropdownMenuItem(
                                text = { Text(stringResource(t.label)) },
                                leadingIcon = { Icon(t.icon, contentDescription = null) },
                                onClick = {
                                    type = t
                                    expanded = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.field_note)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, type, note) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun MergePickDialog(load: suspend () -> List<DeviceItem>, onDismiss: () -> Unit, onPick: (DeviceItem) -> Unit) {
    var candidates by remember { mutableStateOf<List<DeviceItem>?>(null) }
    LaunchedEffect(Unit) { candidates = load() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.merge_pick_title)) },
        text = {
            val list = candidates
            when {
                list == null -> SmallSpinner()
                list.isEmpty() -> Text(stringResource(R.string.merge_empty))
                else -> LazyColumn(modifier = Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(list, key = { it.device.id }) { c ->
                        Column(modifier = Modifier.fillMaxWidth().clickable { onPick(c) }.padding(vertical = 8.dp)) {
                            Text(c.displayName(), fontWeight = FontWeight.Medium)
                            Text(
                                c.device.currentIp + " · " + (c.device.mac ?: "") + " · " + formatTime(c.device.lastSeenAt),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
