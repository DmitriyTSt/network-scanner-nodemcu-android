package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.session.UsbProblem

/** Маленький круглый индикатор. Размер задаётся квадратом, иначе дуга рисуется по эллипсу. */
@Composable
fun SmallSpinner(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier = modifier.size(18.dp), strokeWidth = 2.dp)
}

@Composable
fun SpinnerText(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SmallSpinner()
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * Шапка со стрелкой «назад». Если передан [progress], под шапкой всегда резервируется слот
 * под линейный индикатор, чтобы высота шапки не менялась при его появлении.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    progress: (@Composable () -> Unit)? = null,
) {
    val bar = @Composable {
        TopAppBar(
            title = {
                Column {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            },
            actions = actions,
        )
    }
    if (progress == null) {
        bar()
    } else {
        Column {
            bar()
            Box(modifier = Modifier.fillMaxWidth().height(4.dp)) { progress() }
        }
    }
}

@Composable
fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
fun ProblemBox(prefix: String?, text: String, container: Color, content: Color, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = container, contentColor = content)) {
        Text(
            text = if (prefix != null) "$prefix: $text" else text,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun UsbProblemBox(problem: UsbProblem, modifier: Modifier = Modifier) {
    ProblemBox(
        prefix = stringResource(R.string.usb_error_prefix),
        text = usbProblemText(problem),
        container = MaterialTheme.colorScheme.errorContainer,
        content = MaterialTheme.colorScheme.onErrorContainer,
        modifier = modifier,
    )
}

@Composable
fun WifiProblemBox(text: String, modifier: Modifier = Modifier) {
    ProblemBox(
        prefix = stringResource(R.string.wifi_error_prefix),
        text = text,
        container = MaterialTheme.colorScheme.tertiaryContainer,
        content = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = modifier,
    )
}

@Composable
fun KeyValue(key: String, value: String) {
    Row {
        Text(key, modifier = Modifier.width(96.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontFamily = FontFamily.Monospace)
    }
}

@Composable
fun DeviceLine(ip: String, mac: String?, secondary: String, highlight: Boolean) {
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

@Composable
fun usbProblemText(problem: UsbProblem): String = when (problem) {
    UsbProblem.PermissionDenied -> stringResource(R.string.usb_permission_denied)
    is UsbProblem.OpenFailed -> stringResource(R.string.usb_open_failed, problem.detail)
    UsbProblem.NoResponse -> stringResource(R.string.usb_no_response)
    is UsbProblem.ProtocolMismatch -> problem.firmware?.let { stringResource(R.string.usb_protocol_mismatch_fw, it) }
        ?: stringResource(R.string.usb_protocol_mismatch)
    UsbProblem.Disconnected -> stringResource(R.string.usb_disconnected)
    UsbProblem.Timeout -> stringResource(R.string.usb_timeout)
    UsbProblem.BoardRebooted -> stringResource(R.string.usb_rebooted)
}

@Composable
fun protocolErrorText(code: String, fallback: String): String = when (code) {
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
