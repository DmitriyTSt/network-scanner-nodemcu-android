package ru.dmitriyt.nodemcunetscanner.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus

enum class Screen { HOME, NETWORKS, SCAN }

/** Три экрана без отдельной навигационной библиотеки: главный, выбор сети, сканирование. */
@Composable
fun AppNavigation(vm: MainViewModel = viewModel()) {
    val state by vm.session.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val profileError by vm.profileError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var confirmStop by remember { mutableStateOf(false) }

    val scanRunning = state.scan?.status == ScanStatus.RUNNING
    val goBack: () -> Unit = {
        when (screen) {
            Screen.SCAN -> if (scanRunning) confirmStop = true else screen = Screen.HOME
            Screen.NETWORKS -> {
                vm.stopWifiScan()
                screen = Screen.HOME
            }
            Screen.HOME -> Unit
        }
    }
    BackHandler(enabled = screen != Screen.HOME, onBack = goBack)

    // Без handshake выбирать сеть нечем — возвращаемся на главный экран.
    LaunchedEffect(state.board == null) {
        if (state.board == null && screen == Screen.NETWORKS) screen = Screen.HOME
    }

    when (screen) {
        Screen.HOME -> HomeScreen(
            state = state,
            profileError = profileError,
            onGrantUsb = vm::requestUsbPermission,
            onRetryHandshake = vm::retryHandshake,
            onOpenAppSettings = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
            onOpenNetworks = { screen = Screen.NETWORKS },
            onStartScan = { if (vm.startScan()) screen = Screen.SCAN },
            onOpenResults = { screen = Screen.SCAN },
        )
        Screen.NETWORKS -> NetworksScreen(
            state = state,
            profiles = profiles,
            onBack = goBack,
            onRefresh = vm::scanWifi,
            onConnectProfile = {
                vm.connect(it)
                screen = Screen.HOME
            },
            onDeleteProfile = vm::deleteProfile,
            onConnectNew = { ssid, password ->
                vm.addAndConnect(ssid, password)
                screen = Screen.HOME
            },
        )
        Screen.SCAN -> ScanScreen(
            state = state,
            onBack = goBack,
            onCancel = vm::cancelOperation,
            onRescan = { vm.startScan() },
        )
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.scan_stop_title)) },
            text = { Text(stringResource(R.string.scan_stop_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    vm.cancelOperation()
                    screen = Screen.HOME
                }) { Text(stringResource(R.string.action_stop)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.action_continue_scan)) }
            },
        )
    }
}
