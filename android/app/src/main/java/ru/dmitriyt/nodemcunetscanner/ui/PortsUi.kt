package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.data.DevicePortEntity
import ru.dmitriyt.nodemcunetscanner.data.PopularPorts
import ru.dmitriyt.nodemcunetscanner.data.PortDetails
import ru.dmitriyt.nodemcunetscanner.data.PortScanEntity
import ru.dmitriyt.nodemcunetscanner.data.ScanRecordStatus
import ru.dmitriyt.nodemcunetscanner.data.ServiceRules
import ru.dmitriyt.nodemcunetscanner.session.BoardBusy
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.PortProfile
import ru.dmitriyt.nodemcunetscanner.session.PortScanState
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import java.text.NumberFormat

/** Чем занята плата — для блокеров рядом с действиями. */
@Composable
fun busyText(busy: BoardBusy): String {
    val what = when (busy) {
        BoardBusy.Connecting -> stringResource(R.string.busy_connecting)
        is BoardBusy.NetworkScan -> stringResource(R.string.busy_network_scan, busy.ssid)
        is BoardBusy.Ping -> stringResource(R.string.busy_ping, busy.ip)
        is BoardBusy.Ports -> stringResource(R.string.busy_ports, busy.ip)
    }
    return stringResource(R.string.busy_board, what)
}

/** Длительность «≈ 3 мин», «≈ 1 ч 20 мин». */
@Composable
fun durationText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(1)
    return when {
        s < 60 -> stringResource(R.string.duration_sec, s.toInt())
        s < 3600 -> stringResource(R.string.duration_min, ((s + 30) / 60).toInt())
        else -> stringResource(R.string.duration_hour, (s / 3600).toInt(), ((s % 3600) / 60).toInt())
    }
}

/** Оценка оставшегося времени по фактической скорости; null — пока данных мало. */
fun portScanEtaMs(p: PortScanState, now: Long): Long? {
    val done = p.completed ?: return null
    val total = p.total ?: return null
    val elapsed = now - p.startedAt
    if (p.stage != "ports" || done < 40 || elapsed < 3_000 || done >= total) return null
    return elapsed * (total - done) / done
}

/** Процент скана портов для плашки: проверка портов — до 100, пробы сервисов — без процента. */
fun portScanPercent(p: PortScanState): Int? {
    val done = p.completed ?: return null
    val total = p.total?.takeIf { it > 0 } ?: return null
    return if (p.stage == "ports") (done * 100L / total).toInt() else null
}

/**
 * Плашка скана портов, оставленного идти в фоне: видна на главном экране и в списке сети,
 * тап — в карточку устройства, крестик — отмена.
 */
@Composable
fun PortScanBanner(state: SessionState, onOpen: (deviceId: Long) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val p = state.ports?.takeIf { it.running } ?: return
    Card(
        modifier = modifier.fillMaxWidth().clickable { onOpen(p.deviceId) },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Row(modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val percent = portScanPercent(p)
                val text = when {
                    p.stage == "service_probe" -> stringResource(R.string.busy_banner_probe, p.ip)
                    percent != null -> stringResource(R.string.busy_banner_ports_progress, p.ip, percent)
                    else -> stringResource(R.string.busy_banner_ports, p.ip)
                }
                Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                if (percent != null) {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            IconButton(onClick = onCancel, enabled = !p.cancelRequested) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel_scan))
            }
        }
    }
}

/**
 * Карточка TCP-портов устройства: профиль, запуск/отмена, ход, открытые порты из истории
 * с HTTP/TLS-наблюдениями и итог последней проверки.
 */
@Composable
fun PortsCard(
    state: SessionState,
    ui: DeviceUi,
    rules: ServiceRules,
    onStart: (PortProfile, Int, Int) -> Unit,
    onCancel: () -> Unit,
) {
    val device = ui.item.device
    val live = state.ports?.takeIf { it.deviceId == device.id }
    val running = live?.running == true
    var profile by rememberSaveable { mutableStateOf(PortProfile.POPULAR) }
    var fromText by rememberSaveable { mutableStateOf("1") }
    var toText by rememberSaveable { mutableStateOf("1024") }
    var confirmAll by remember { mutableStateOf(false) }
    val from = fromText.toIntOrNull()
    val to = toText.toIntOrNull()
    val rangeValid = from != null && to != null && from in 1..65535 && to in 1..65535 && from <= to

    SectionCard(title = stringResource(R.string.ports_title)) {
        val network = ui.network
        val busy = state.busy
        val blocker = when {
            running -> null
            !state.isOn(network) -> stringResource(R.string.ports_unavailable_network, network?.ssid ?: "")
            state.board?.canScanPorts != true -> stringResource(R.string.ports_unsupported)
            busy != null -> busyText(busy)
            state.phase != Phase.READY -> stringResource(R.string.ping_busy)
            else -> null
        }

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            val options = PortProfile.entries
            options.forEachIndexed { i, p ->
                // Без галочки и с шириной по длине подписи: иначе «Популярные» переносится на узком экране.
                val weight = when (p) {
                    PortProfile.POPULAR -> 1.3f
                    PortProfile.RANGE -> 1.1f
                    PortProfile.ALL -> 0.8f
                }
                SegmentedButton(
                    selected = profile == p,
                    onClick = { profile = p },
                    enabled = !running,
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    icon = {},
                    modifier = Modifier.weight(weight),
                ) {
                    val label = when (p) {
                        PortProfile.POPULAR -> R.string.ports_profile_popular
                        PortProfile.RANGE -> R.string.ports_profile_range
                        PortProfile.ALL -> R.string.ports_profile_all
                    }
                    Text(stringResource(label), maxLines = 1, softWrap = false)
                }
            }
        }
        Hint(
            when (profile) {
                PortProfile.POPULAR -> stringResource(R.string.ports_profile_popular_hint, PopularPorts.PORTS.size)
                PortProfile.RANGE -> stringResource(R.string.ports_profile_range_hint)
                PortProfile.ALL -> stringResource(R.string.ports_profile_all_hint)
            },
        )
        if (profile == PortProfile.RANGE) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
                OutlinedTextField(
                    value = fromText,
                    onValueChange = { fromText = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.ports_from)) },
                    singleLine = true,
                    enabled = !running,
                    isError = !rangeValid,
                    keyboardOptions = numbers,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = toText,
                    onValueChange = { toText = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.ports_to)) },
                    singleLine = true,
                    enabled = !running,
                    isError = !rangeValid,
                    keyboardOptions = numbers,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!rangeValid) Text(stringResource(R.string.ports_range_invalid), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (blocker != null) Text(blocker, style = MaterialTheme.typography.bodyMedium)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val buttonModifier = Modifier.widthIn(min = 140.dp)
            when {
                running -> {
                    OutlinedButton(onClick = onCancel, enabled = !live.cancelRequested, modifier = buttonModifier) {
                        Text(stringResource(if (live.cancelRequested) R.string.scan_cancelling else R.string.action_cancel))
                    }
                    SmallSpinner()
                }
                else -> {
                    val canStart = blocker == null && (profile != PortProfile.RANGE || rangeValid)
                    Button(
                        onClick = { if (profile == PortProfile.ALL) confirmAll = true else onStart(profile, from ?: 1, to ?: 65535) },
                        enabled = canStart,
                        modifier = buttonModifier,
                    ) { Text(stringResource(R.string.action_scan_ports)) }
                    // Плата занята чужой операцией: предлагаем отменить её, а не ждать молча.
                    if (busy != null && blocker != null && busy !is BoardBusy.Connecting) {
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel_operation)) }
                    }
                }
            }
        }

        if (running) PortProgress(live)

        // Открытые порты — из истории: они пишутся по мере нахождения и остаются после выхода.
        val ports = ui.item.ports
        val last = ui.lastPortScan
        if (ports.isNotEmpty()) {
            HorizontalDivider()
            ports.forEach { PortRow(it, rules) }
            Hint(stringResource(R.string.ports_guess_hint))
        }
        if (!running) LastPortScan(last, ports.isEmpty())
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text(stringResource(R.string.ports_all_confirm_title)) },
            text = { Text(stringResource(R.string.ports_all_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    onStart(PortProfile.ALL, 1, 65535)
                }) { Text(stringResource(R.string.action_start)) }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun PortProgress(p: PortScanState) {
    val nf = remember { NumberFormat.getIntegerInstance() }
    val done = p.completed ?: 0
    val total = p.total ?: 0
    if (p.stage == "service_probe") {
        Text(stringResource(R.string.ports_probe_progress, done, total), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        return
    }
    val base = stringResource(R.string.ports_progress, nf.format(done), nf.format(total), p.open.size)
    val eta = portScanEtaMs(p, System.currentTimeMillis())?.let { stringResource(R.string.ports_eta, durationText(it)) }
    Text(if (eta != null) "$base · $eta" else base, style = MaterialTheme.typography.bodyMedium)
    if (total > 0) {
        LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PortRow(row: DevicePortEntity, rules: ServiceRules) {
    val d = row.details
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.ports_port, row.port),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.widthIn(min = 88.dp),
            )
            Text(rules.label(row.port, row.serviceGuess, d) ?: "", style = MaterialTheme.typography.bodyMedium)
        }
        httpLine(d)?.let { Detail(it) }
        tlsLine(d)?.let { Detail(it) }
        if (d.tlsSan.isNotEmpty()) Detail(stringResource(R.string.ports_tls_san, d.tlsSan.joinToString(", ")))
    }
}

@Composable
private fun httpLine(d: PortDetails): String? {
    val status = d.httpStatus ?: return null
    return buildList {
        add(stringResource(R.string.ports_http, status))
        d.httpServer?.let { add(it) }
        d.httpTitle?.let { add("«$it»") }
        d.httpRealm?.let { add(stringResource(R.string.ports_realm, it)) }
        d.httpLocation?.let { add(stringResource(R.string.ports_redirect, it)) }
    }.joinToString(" · ")
}

@Composable
private fun tlsLine(d: PortDetails): String? {
    if (!d.hasTls) return null
    val name = listOfNotNull(d.tlsSubject, d.tlsOrg).joinToString(", ").ifEmpty { "?" }
    return buildList {
        add(stringResource(R.string.ports_tls, name))
        when {
            d.tlsSelfSigned == true -> add(stringResource(R.string.ports_tls_self_signed))
            d.tlsIssuer != null -> add(stringResource(R.string.ports_tls_issuer, d.tlsIssuer))
        }
        d.tlsNotAfter?.let { add(stringResource(R.string.ports_tls_until, it)) }
    }.joinToString(" · ")
}

/** Итог последней проверки: когда, что проверялось, счётчики и полнота. */
@Composable
private fun LastPortScan(last: PortScanEntity?, noOpenPorts: Boolean) {
    if (last == null) {
        Hint(stringResource(R.string.ports_never))
        return
    }
    if (last.status == ScanRecordStatus.RUNNING) return
    val what = when (last.profile) {
        PortProfile.POPULAR -> stringResource(R.string.ports_last_popular)
        PortProfile.ALL -> stringResource(R.string.ports_last_all)
        PortProfile.RANGE -> stringResource(R.string.ports_last_range, last.fromPort, last.toPort)
    }
    Text(stringResource(R.string.ports_last, what, formatTime(last.startedAt)), style = MaterialTheme.typography.bodySmall)
    val nf = remember { NumberFormat.getIntegerInstance() }
    val checked = last.checked
    val total = when (last.profile) {
        PortProfile.POPULAR -> PopularPorts.PORTS.size
        PortProfile.ALL -> 65535
        PortProfile.RANGE -> last.toPort - last.fromPort + 1
    }
    // Счётчики есть только в итоге платы; при обрыве USB известно лишь, сколько проверено.
    if (last.closedCount != null) {
        val summary = stringResource(
            R.string.ports_summary,
            nf.format(last.openCount ?: 0),
            nf.format(last.closedCount ?: 0),
            nf.format(last.timeouts ?: 0),
        )
        val errors = last.errors ?: 0
        Text(
            if (errors > 0) stringResource(R.string.ports_summary_errors, summary, nf.format(errors)) else summary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
    if (last.status == ScanRecordStatus.DONE && noOpenPorts && checked != null && checked > 0 && last.timeouts != checked) {
        Text(stringResource(R.string.ports_open_none), style = MaterialTheme.typography.bodyMedium)
    }
    when (last.status) {
        ScanRecordStatus.CANCELLED -> Text(
            stringResource(R.string.ports_partial_cancelled, nf.format(checked ?: 0), nf.format(total)),
            style = MaterialTheme.typography.bodySmall,
        )
        ScanRecordStatus.FAILED -> Text(
            if (checked != null) {
                stringResource(R.string.ports_partial_failed, protocolErrorText(last.failureCode ?: "", ""), nf.format(checked), nf.format(total))
            } else {
                stringResource(R.string.ports_partial_failed_unknown, protocolErrorText(last.failureCode ?: "", ""))
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        else -> Unit
    }
    val timeouts = last.timeouts ?: 0
    if (checked != null && checked > 0 && timeouts == checked) {
        Hint(stringResource(R.string.ports_all_timeouts))
    } else if (timeouts > 0) {
        Hint(stringResource(R.string.ports_timeout_hint))
    }
}

@Composable
private fun Detail(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 96.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
