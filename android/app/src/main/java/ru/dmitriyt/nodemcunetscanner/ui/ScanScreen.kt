package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.session.DeviceMerger
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.ScanState
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus
import ru.dmitriyt.nodemcunetscanner.session.ScannedDevice
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.WifiInfo

/** Экран сканирования: фиксированная шапка с ходом/итогом и отдельно прокручиваемый список. */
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
    Scaffold(
        topBar = {
            BackTopBar(
                title = stringResource(R.string.scan_screen_title),
                subtitle = state.wifi?.ssid,
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.usbProblem?.let { UsbProblemBox(it) }
                state.wifiProblem?.let { WifiProblemBox(protocolErrorText(it.code, it.message)) }
                if (scan == null) {
                    Text(stringResource(R.string.scan_running))
                } else if (scan.status == ScanStatus.RUNNING) {
                    ScanProgress(scan)
                    OutlinedButton(onClick = onCancel, enabled = !scan.cancelRequested) {
                        Text(stringResource(if (scan.cancelRequested) R.string.scan_cancelling else R.string.action_cancel_scan))
                    }
                } else {
                    ScanSummary(scan)
                    Button(onClick = onRescan, enabled = state.phase == Phase.READY) {
                        Text(stringResource(R.string.action_scan_again))
                    }
                }
            }
            HorizontalDivider()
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
    Text(stringResource(R.string.scan_found_so_far, scan.devices.size), fontWeight = FontWeight.Medium)
    if (completed != null && total != null && total > 0) {
        Text(stringResource(R.string.scan_progress, stage, completed, total), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { completed.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    } else {
        Text(stage, style = MaterialTheme.typography.bodyMedium)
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
            text = stringResource(R.string.scan_failed, protocolErrorText(scan.failureCode ?: "", scan.failureMessage ?: ""), count),
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer,
        )
        ScanStatus.RUNNING -> Unit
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
