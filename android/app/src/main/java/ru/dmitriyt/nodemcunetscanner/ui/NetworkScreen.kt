package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.data.DeviceItem
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger.Presence
import ru.dmitriyt.nodemcunetscanner.data.NetworkEntity
import ru.dmitriyt.nodemcunetscanner.data.NetworkSnapshot
import ru.dmitriyt.nodemcunetscanner.data.ScanRecordMode
import ru.dmitriyt.nodemcunetscanner.data.ScanRecordStatus
import ru.dmitriyt.nodemcunetscanner.session.DeviceMerger
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.ScanState
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.WifiInfo

/** Скан этой сети в текущем сеансе (идущий или завершённый), если он есть. */
fun SessionState.scanOf(network: NetworkEntity?): ScanState? =
    scan?.takeIf { network != null && it.ssid == network.ssid && it.subnet == network.subnet }

/** Плата сейчас подключена к этой сети. */
fun SessionState.isOn(network: NetworkEntity?): Boolean {
    val w = wifi ?: return false
    return network != null && w.ssid == network.ssid && w.subnet == network.subnet
}

/**
 * Экран сети: все известные устройства из истории. Найденные в последнем (или идущем) скане —
 * обычные, остальные — блёклые и идут после них; внутри каждой группы — по IP.
 * Ход и итог скана — в шапке, как на этапе 1.
 */
@Composable
fun NetworkScreen(
    state: SessionState,
    snapshot: NetworkSnapshot?,
    boardVendor: String?,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onRescan: () -> Unit,
    onFullScan: () -> Unit,
    onOpenDevice: (Long) -> Unit,
) {
    val network = snapshot?.network
    val scan = state.scanOf(network)
    val running = scan?.status == ScanStatus.RUNNING
    val here = state.isOn(network)
    val canFull = here && state.board?.canFullScan == true

    val rows = buildList {
        if (here) state.wifi?.let { add(ListRow.Self(it, boardVendor)) }
        snapshot?.items?.forEach { add(ListRow.Device(it)) }
    }.sortedWith(compareBy({ !it.active }, { DeviceMerger.ipSortKey(it.ip) }))

    val snackbar = remember { SnackbarHostState() }
    ScanEndSnackbar(scan, snackbar)

    Scaffold(
        topBar = {
            BackTopBar(
                title = network?.ssid ?: "",
                subtitle = networkSubtitle(scan, snapshot),
                onBack = onBack,
                actions = {
                    if (running) {
                        val cancelling = scan.cancelRequested
                        IconButton(onClick = onCancel, enabled = !cancelling) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(if (cancelling) R.string.scan_cancelling else R.string.action_cancel_scan),
                            )
                        }
                    } else if (here) {
                        if (canFull) {
                            IconButton(onClick = onFullScan, enabled = state.phase == Phase.READY) {
                                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.action_full_scan))
                            }
                        }
                        IconButton(onClick = onRescan, enabled = state.phase == Phase.READY) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_scan_again))
                        }
                    }
                },
                progress = { if (running) ScanProgressBar(scan) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            val usbProblem = state.usbProblem.takeIf { scan != null }
            val wifiProblem = state.wifiProblem.takeIf { scan != null }
            if (usbProblem != null || wifiProblem != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    usbProblem?.let { UsbProblemBox(it) }
                    wifiProblem?.let { WifiProblemBox(protocolErrorText(it.code, it.message)) }
                }
                HorizontalDivider()
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
            ) {
                itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                    val divider = index > 0
                    when (row) {
                        is ListRow.Self -> SelfRow(row.wifi, row.vendor, divider)
                        is ListRow.Device -> DeviceRow(row.item, divider, onClick = { onOpenDevice(row.item.device.id) })
                    }
                }
                // Подсказку — только после загрузки: иначе она одна в списке, LazyColumn запоминает её как
                // первый видимый элемент и после прихода устройств уезжает к ней, в конец списка.
                if (snapshot != null) item(key = "hint") {
                    val last = snapshot.lastScan
                    val hint = when {
                        last == null -> null
                        last.status.partial -> stringResource(R.string.scan_partial_hint)
                        else -> stringResource(R.string.scan_empty_hint)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                        // После быстрого скана предлагаем дополнить карточки полным.
                        if (canFull && !running && last != null && last.mode == ScanRecordMode.QUICK && last.status != ScanRecordStatus.RUNNING) {
                            TextButton(onClick = onFullScan, enabled = state.phase == Phase.READY, contentPadding = PaddingValues(0.dp)) {
                                Text(stringResource(R.string.full_scan_offer))
                            }
                            HintText(stringResource(R.string.full_scan_hint))
                        }
                        if (hint != null) HintText(hint)
                        if (!here && network != null) HintText(stringResource(R.string.network_offline_hint, network.ssid))
                    }
                }
            }
        }
    }
}

@Composable
private fun HintText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun networkSubtitle(scan: ScanState?, snapshot: NetworkSnapshot?): String {
    if (scan != null) return scanSubtitle(scan)
    val last = snapshot?.lastScan ?: return stringResource(R.string.network_never_scanned)
    val count = snapshot.foundInLast.size
    val time = formatTime(last.startedAt)
    val full = last.mode == ScanRecordMode.FULL
    return when {
        full && last.status.partial -> stringResource(R.string.network_last_full_scan_partial, time, count)
        full -> stringResource(R.string.network_last_full_scan, time, count)
        last.status.partial -> stringResource(R.string.network_last_scan_partial, time, count)
        else -> stringResource(R.string.network_last_scan, time, count)
    }
}

@Composable
private fun scanSubtitle(scan: ScanState): String {
    val count = scan.devices.size
    return when (scan.status) {
        ScanStatus.RUNNING -> {
            val stage = when (scan.stage) {
                "discovery" -> stringResource(R.string.scan_stage_discovery)
                "discovery_retry" -> if (scan.pass != null && scan.passes != null && scan.passes > 1) {
                    stringResource(R.string.scan_stage_retry_pass, scan.pass, scan.passes)
                } else {
                    stringResource(R.string.scan_stage_retry)
                }
                "rtt" -> stringResource(R.string.scan_stage_rtt)
                "wake" -> stringResource(R.string.scan_stage_wake)
                "rdns" -> stringResource(R.string.scan_stage_rdns)
                "mdns" -> stringResource(R.string.scan_stage_mdns)
                "netbios" -> stringResource(R.string.scan_stage_netbios)
                "ssdp" -> stringResource(R.string.scan_stage_ssdp)
                "upnp" -> stringResource(R.string.scan_stage_upnp)
                "wsd" -> stringResource(R.string.scan_stage_wsd)
                null -> stringResource(R.string.scan_running)
                else -> scan.stage
            }
            val completed = scan.completed
            val total = scan.total
            val progress = if (completed != null && total != null && total > 0) {
                stringResource(R.string.scan_progress, stage, completed, total)
            } else {
                stage
            }
            stringResource(R.string.scan_subtitle_running, progress, count)
        }
        ScanStatus.DONE -> stringResource(R.string.scan_subtitle_done, count)
        ScanStatus.CANCELLED -> stringResource(R.string.scan_subtitle_cancelled, count)
        ScanStatus.FAILED -> stringResource(R.string.scan_subtitle_failed, count)
    }
}

@Composable
private fun ScanProgressBar(scan: ScanState) {
    val completed = scan.completed
    val total = scan.total
    if (completed != null && total != null && total > 0) {
        LinearProgressIndicator(progress = { completed.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

/**
 * Снекбар об отмене/ошибке — только на переходе RUNNING → CANCELLED/FAILED, увиденном на этом экране.
 * Повторное открытие старых результатов снекбар не показывает.
 */
@Composable
private fun ScanEndSnackbar(scan: ScanState?, host: SnackbarHostState) {
    var seen by remember { mutableStateOf(scan?.requestId to scan?.status) }
    val cancelledText = stringResource(R.string.scan_snack_cancelled)
    val failedText = if (scan?.status == ScanStatus.FAILED) {
        stringResource(R.string.scan_snack_failed, protocolErrorText(scan.failureCode ?: "", scan.failureMessage ?: ""))
    } else {
        null
    }
    LaunchedEffect(scan?.requestId, scan?.status) {
        val (prevId, prevStatus) = seen
        seen = scan?.requestId to scan?.status
        if (scan == null) return@LaunchedEffect
        if (scan.status == ScanStatus.RUNNING) {
            host.currentSnackbarData?.dismiss()
            return@LaunchedEffect
        }
        if (prevId != scan.requestId || prevStatus != ScanStatus.RUNNING) return@LaunchedEffect
        when (scan.status) {
            ScanStatus.CANCELLED -> host.showSnackbar(cancelledText, duration = SnackbarDuration.Short)
            ScanStatus.FAILED -> host.showSnackbar(failedText ?: return@LaunchedEffect, withDismissAction = true, duration = SnackbarDuration.Long)
            else -> Unit
        }
    }
}

/** Устройство найдено в последнем (или идущем) скане; остальные показываются блёклыми и идут в конце списка. */
private val DeviceItem.active: Boolean
    get() = presence == Presence.FOUND || presence == Presence.NEW

private sealed interface ListRow {
    val ip: String
    val key: String
    val active: Boolean

    data class Self(val wifi: WifiInfo, val vendor: String?) : ListRow {
        override val ip: String get() = wifi.ip
        override val key: String get() = "self"
        override val active: Boolean get() = true
    }

    data class Device(val item: DeviceItem) : ListRow {
        override val ip: String get() = item.device.currentIp
        override val key: String get() = "d:" + item.device.id
        override val active: Boolean get() = item.active
    }
}

@Composable
private fun SelfRow(wifi: WifiInfo, vendor: String?, divider: Boolean) {
    DeviceListRow(
        divider = divider,
        icon = TypeIcons.board,
        ip = wifi.ip,
        extraIps = 0,
        isNew = false,
        mac = wifi.boardMac?.lowercase(),
        random = false,
        name = stringResource(R.string.this_board),
        vendor = vendor,
        dimmed = false,
        highlight = true,
        onClick = null,
    )
}

@Composable
private fun DeviceRow(item: DeviceItem, divider: Boolean, onClick: () -> Unit) {
    val d = item.device
    DeviceListRow(
        divider = divider,
        icon = item.listIcon(),
        ip = d.currentIp,
        extraIps = item.extraIps,
        isNew = item.presence == Presence.NEW,
        mac = d.mac,
        random = item.randomMac,
        name = item.shownName,
        vendor = item.vendor,
        dimmed = !item.active,
        highlight = false,
        onClick = onClick,
    )
}

/**
 * Строка плоского списка как в Fing: слева иконка типа; в центре IP (+N других IP, new) и MAC (+ random);
 * справа имя и производитель. Не найденные в последнем скане — блёклые; плата подсвечена фоном.
 */
@Composable
private fun DeviceListRow(
    divider: Boolean,
    icon: ImageVector,
    ip: String,
    extraIps: Int,
    isNew: Boolean,
    mac: String?,
    random: Boolean,
    name: String?,
    vendor: String?,
    dimmed: Boolean,
    highlight: Boolean,
    onClick: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val contentColor = if (highlight) scheme.onPrimaryContainer else scheme.onSurface
    // MAC и производитель — один приглушённый цвет, чтобы не спорить с IP и именем.
    val secondary = (if (highlight) scheme.onPrimaryContainer else scheme.onSurfaceVariant).copy(alpha = 0.75f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (highlight) Modifier.background(scheme.primaryContainer) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        // Разделитель начинается после иконки (16 отступ + 28 иконка + 12 зазор).
        if (divider) HorizontalDivider(modifier = Modifier.padding(start = 56.dp), color = scheme.outlineVariant)
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .alpha(if (dimmed) 0.45f else 1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                // Обе колонки — всегда две строки: отсутствующая остаётся пустой, остальные не сдвигаются.
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(ip, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        if (extraIps > 0) {
                            Text(stringResource(R.string.device_extra_ips, extraIps), style = MaterialTheme.typography.bodySmall, color = secondary)
                        }
                        if (isNew) Badge(stringResource(R.string.device_new))
                    }
                    val macText = mac ?: stringResource(R.string.device_no_mac)
                    Text(
                        if (random) macText + " " + stringResource(R.string.device_random) else macText,
                        style = MaterialTheme.typography.bodySmall,
                        color = secondary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text(
                        name?.takeIf { it.isNotBlank() } ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                    )
                    Text(
                        vendor ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}

@Composable
fun Badge(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary)) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
    }
}
