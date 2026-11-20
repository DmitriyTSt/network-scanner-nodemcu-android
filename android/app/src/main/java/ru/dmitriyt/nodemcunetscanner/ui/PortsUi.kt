package ru.dmitriyt.nodemcunetscanner.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.data.DevicePortEntity
import ru.dmitriyt.nodemcunetscanner.data.PopularPorts
import ru.dmitriyt.nodemcunetscanner.data.PortAction
import ru.dmitriyt.nodemcunetscanner.data.PortDetails
import ru.dmitriyt.nodemcunetscanner.data.PortLinks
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
 * Плашка скана портов, оставленного идти в фоне: видна на главном экране, в списке сети и в карточках
 * устройств, тап — на экран портов сканируемого устройства, крестик — отмена.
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
 * Управление сканом портов на экране портов: профиль, диапазон, запуск/отмена, причина блокировки и ход.
 */
@Composable
fun PortControls(
    state: SessionState,
    ui: DeviceUi,
    onStart: (PortProfile, Int, Int) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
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

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

/**
 * Сводка портов в карточке устройства: чипы открытых портов (тап — открыть порт), когда
 * проверялись, и переход на экран портов. Порты пишутся в историю потоком — чипы растут во время скана.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortsSummaryCard(ui: DeviceUi, onOpenPort: (DevicePortEntity) -> Unit, onOpenPorts: () -> Unit) {
    val ports = ui.item.ports
    val last = ui.lastPortScan?.takeIf { it.status != ScanRecordStatus.RUNNING }
    SectionCard(title = stringResource(R.string.ports_title)) {
        if (ports.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ports.take(SUMMARY_CHIPS).forEach { row ->
                    SuggestionChip(
                        onClick = { onOpenPort(row) },
                        label = { Text(row.port.toString(), fontFamily = FontFamily.Monospace) },
                    )
                }
                val more = ports.size - SUMMARY_CHIPS
                if (more > 0) {
                    SuggestionChip(onClick = onOpenPorts, label = { Text(stringResource(R.string.ports_chip_more, more)) })
                }
            }
        } else if (ui.lastPortScan == null) {
            Hint(stringResource(R.string.ports_never))
        } else if (last?.status == ScanRecordStatus.DONE) {
            Text(stringResource(R.string.ports_open_none), style = MaterialTheme.typography.bodyMedium)
        }
        if (last != null) Hint(stringResource(R.string.ports_last, lastScanWhat(last), formatTime(last.startedAt)))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onOpenPorts, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                Text(stringResource(R.string.ports_more))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.padding(start = 4.dp).size(ButtonDefaults.IconSize),
                )
            }
        }
    }
}

private const val SUMMARY_CHIPS = 8

@Composable
private fun lastScanWhat(last: PortScanEntity): String = when (last.profile) {
    PortProfile.POPULAR -> stringResource(R.string.ports_last_popular)
    PortProfile.ALL -> stringResource(R.string.ports_last_all)
    PortProfile.RANGE -> stringResource(R.string.ports_last_range, last.fromPort, last.toPort)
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

/**
 * Строка открытого порта на экране портов: на всю ширину, ripple — до краёв строки, а не впритык
 * к тексту. Слева номер, в центре сервис и HTTP/TLS-наблюдения, справа — что произойдёт по тапу.
 */
@Composable
fun PortRow(row: DevicePortEntity, ip: String, rules: ServiceRules, onOpen: () -> Unit) {
    val d = row.details
    val action = remember(ip, row) { PortLinks.actionFor(ip, row.port, d) }
    val copy = action is PortAction.Copy
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(if (copy) R.string.action_copy_address else R.string.action_open_port), onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            row.port.toString(),
            style = MaterialTheme.typography.bodyLarge,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.widthIn(min = 64.dp).alignByBaseline(),
        )
        Column(modifier = Modifier.weight(1f).alignByBaseline(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val label = rules.label(row.port, row.serviceGuess, d)
            Text(
                label ?: stringResource(R.string.ports_service_unknown),
                style = MaterialTheme.typography.bodyLarge,
                color = if (label != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            httpLine(d)?.let { Detail(it) }
            tlsLine(d)?.let { Detail(it) }
            if (d.tlsSan.isNotEmpty()) Detail(stringResource(R.string.ports_tls_san, d.tlsSan.joinToString(", ")))
        }
        Icon(
            if (copy) PortIcons.copy else PortIcons.openInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp).size(20.dp).align(Alignment.CenterVertically),
        )
    }
}

/**
 * Открытие порта по [PortLinks]: веб — в браузере, известные протоколы — приложением, остальное
 * (и когда приложения нет) — копирование `ip:port` с подсказкой в [snackbar].
 */
@Composable
fun rememberPortOpener(ip: String?, snackbar: SnackbarHostState): (DevicePortEntity) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val copiedText = stringResource(R.string.ports_copied)
    val noAppText = stringResource(R.string.ports_no_app)
    return remember(ip, context, snackbar) {
        { row ->
            if (ip != null) {
                fun copy(message: String?) {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("$ip:${row.port}", "$ip:${row.port}"))
                    // С Android 13 система сама показывает, что скопировано.
                    val text = message ?: copiedText.takeIf { Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU }
                    if (text != null) scope.launch { snackbar.showSnackbar(text.format("$ip:${row.port}")) }
                }
                when (val action = PortLinks.actionFor(ip, row.port, row.details)) {
                    is PortAction.Copy -> copy(null)
                    is PortAction.Web, is PortAction.App -> {
                        val uri = if (action is PortAction.Web) action.url else (action as PortAction.App).uri
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                        } catch (_: ActivityNotFoundException) {
                            val scheme = if (action is PortAction.App) action.scheme else uri.substringBefore(':')
                            copy(noAppText.format(scheme, action.address))
                        }
                    }
                }
            }
        }
    }
}

/** Иконки Material Icons (Apache 2.0), которых нет в `material-icons-core`. */
object PortIcons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
            .build()

    val openInNew = icon(
        "open_in_new",
        "M19,19H5V5h7V3H5c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2v-7h-2v7z" +
            "M14,3v2h3.59l-9.83,9.83 1.41,1.41L19,6.41V10h2V3h-7z",
    )
    val copy = icon(
        "content_copy",
        "M16,1L4,1c-1.1,0 -2,0.9 -2,2v14h2L4,3h12L16,1z" +
            "M19,5L8,5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2L21,7c0,-1.1 -0.9,-2 -2,-2z" +
            "M19,21L8,21L8,7h11v14z",
    )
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
fun LastPortScan(last: PortScanEntity?, noOpenPorts: Boolean) {
    if (last == null) {
        Hint(stringResource(R.string.ports_never))
        return
    }
    if (last.status == ScanRecordStatus.RUNNING) return
    Text(stringResource(R.string.ports_last, lastScanWhat(last), formatTime(last.startedAt)), style = MaterialTheme.typography.bodySmall)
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
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}
