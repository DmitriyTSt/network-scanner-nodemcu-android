package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.session.DeviceMerger
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.ScanState
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus
import ru.dmitriyt.nodemcunetscanner.session.ScannedDevice
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.WifiInfo

/**
 * Экран сканирования. Ход и итог — в шапке: заголовок — SSID, подзаголовок — этап или итог,
 * справа — стоп/повтор, под шапкой — постоянный слот прогресс-бара. Отмена и ошибка — снекбаром.
 */
@Composable
fun ScanScreen(
    state: SessionState,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onRescan: () -> Unit,
) {
    val scan = state.scan
    // Плата — обычная строка общего списка, на своём месте по IP (свой IP прошивка в результаты не отдаёт).
    val rows = buildList {
        state.wifi?.let { add(ListRow.Self(it)) }
        scan?.devices?.forEach { add(ListRow.Device(it)) }
    }.sortedBy { DeviceMerger.ipSortKey(it.ip) }

    val snackbar = remember { SnackbarHostState() }
    ScanEndSnackbar(scan, snackbar)

    Scaffold(
        topBar = {
            BackTopBar(
                title = state.wifi?.ssid ?: stringResource(R.string.scan_screen_title),
                subtitle = scanSubtitle(scan),
                onBack = onBack,
                actions = {
                    if (scan == null || scan.status == ScanStatus.RUNNING) {
                        val cancelling = scan?.cancelRequested == true
                        IconButton(onClick = onCancel, enabled = scan != null && !cancelling) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(if (cancelling) R.string.scan_cancelling else R.string.action_cancel_scan),
                            )
                        }
                    } else {
                        IconButton(onClick = onRescan, enabled = state.phase == Phase.READY) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_scan_again))
                        }
                    }
                },
                progress = { ScanProgressBar(scan) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            val usbProblem = state.usbProblem
            val wifiProblem = state.wifiProblem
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
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { it.key }) { row ->
                    when (row) {
                        is ListRow.Self -> SelfRow(row.wifi)
                        is ListRow.Device -> DeviceRow(row.device)
                    }
                }
                if (scan != null) {
                    item(key = "hint") {
                        Text(
                            stringResource(if (scan.partial) R.string.scan_partial_hint else R.string.scan_empty_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun scanSubtitle(scan: ScanState?): String {
    if (scan == null) return stringResource(R.string.scan_running)
    val count = scan.devices.size
    return when (scan.status) {
        ScanStatus.RUNNING -> {
            val stage = when (scan.stage) {
                "discovery" -> stringResource(R.string.scan_stage_discovery)
                "discovery_retry" -> stringResource(R.string.scan_stage_retry)
                "rtt" -> stringResource(R.string.scan_stage_rtt)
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
private fun ScanProgressBar(scan: ScanState?) {
    if (scan != null && scan.status != ScanStatus.RUNNING) return
    val completed = scan?.completed
    val total = scan?.total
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

private sealed interface ListRow {
    val ip: String
    val key: String

    data class Self(val wifi: WifiInfo) : ListRow {
        override val ip: String get() = wifi.ip
        override val key: String get() = "self"
    }

    data class Device(val device: ScannedDevice) : ListRow {
        override val ip: String get() = device.ip
        override val key: String get() = device.mac ?: device.ip
    }
}

@Composable
private fun SelfRow(wifi: WifiInfo) {
    DeviceLine(ip = wifi.ip, mac = wifi.boardMac?.lowercase(), secondary = stringResource(R.string.this_board), highlight = true)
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
