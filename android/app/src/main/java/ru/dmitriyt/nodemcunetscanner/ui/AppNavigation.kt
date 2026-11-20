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
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import ru.dmitriyt.nodemcunetscanner.R
import ru.dmitriyt.nodemcunetscanner.ScannerApp
import ru.dmitriyt.nodemcunetscanner.session.ScanMode
import ru.dmitriyt.nodemcunetscanner.session.ScanStatus

@Serializable
object HomeRoute

@Serializable
object NetworksRoute

@Serializable
data class NetworkRoute(val networkId: Long)

@Serializable
data class DeviceRoute(val deviceId: Long)

@Serializable
data class PortsRoute(val deviceId: Long)

/** Главный экран, выбор Wi-Fi, экран сети (история и скан), карточка устройства и его порты. */
@Composable
fun AppNavigation(vm: MainViewModel = viewModel()) {
    val state by vm.session.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val profileError by vm.profileError.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as ScannerApp
    val nav = rememberNavController()
    // Плашка фонового скана портов ведёт на экран портов сканируемого устройства.
    val openPorts: (Long) -> Unit = { nav.navigate(PortsRoute(it)) }

    val axisOffsetPx = with(LocalDensity.current) { 30.dp.roundToPx() }
    val motion = remember(axisOffsetPx) { NavMotion(axisOffsetPx) }

    NavHost(
        navController = nav,
        startDestination = HomeRoute,
        enterTransition = { motion.enter(this) },
        exitTransition = { motion.exit(this) },
        popEnterTransition = { motion.popEnter(this) },
        popExitTransition = { motion.popExit(this) },
    ) {
        composable<HomeRoute> {
            HomeScreen(
                state = state,
                profileError = profileError,
                history = history,
                onGrantUsb = vm::requestUsbPermission,
                onRetryHandshake = vm::retryHandshake,
                onOpenAppSettings = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                onOpenNetworks = { nav.navigate(NetworksRoute) },
                onStartScan = { vm.startScan { nav.navigate(NetworkRoute(it)) } },
                onOpenNetwork = { nav.navigate(NetworkRoute(it)) },
                onOpenPorts = openPorts,
                onCancelOperation = vm::cancelOperation,
            )
        }

        composable<NetworksRoute> {
            val back: () -> Unit = {
                vm.stopWifiScan()
                nav.popBackStack()
            }
            BackHandler(onBack = back)
            // Без handshake выбирать сеть нечем — возвращаемся на главный экран.
            LaunchedEffect(state.board == null) { if (state.board == null) nav.popBackStack(HomeRoute, inclusive = false) }
            NetworksScreen(
                state = state,
                profiles = profiles,
                onBack = back,
                onRefresh = vm::scanWifi,
                onConnectProfile = {
                    vm.connect(it)
                    nav.popBackStack()
                },
                onDeleteProfile = vm::deleteProfile,
                onConnectNew = { ssid, password ->
                    vm.addAndConnect(ssid, password)
                    nav.popBackStack()
                },
            )
        }

        composable<NetworkRoute> { entry ->
            val route = entry.toRoute<NetworkRoute>()
            val nvm: NetworkViewModel = viewModel { NetworkViewModel(app, route.networkId) }
            val snapshot by nvm.snapshot.collectAsStateWithLifecycle()
            val boardVendor by nvm.boardVendor.collectAsStateWithLifecycle()
            var confirmStop by remember { mutableStateOf(false) }
            val running = state.scanOf(snapshot?.network)?.status == ScanStatus.RUNNING
            val back: () -> Unit = { if (running) confirmStop = true else nav.popBackStack() }
            BackHandler(enabled = running) { confirmStop = true }

            NetworkScreen(
                state = state,
                snapshot = snapshot,
                boardVendor = boardVendor,
                onBack = back,
                onCancel = vm::cancelOperation,
                onRescan = { vm.startScan {} },
                onFullScan = { vm.startScan(ScanMode.FULL) {} },
                onOpenDevice = { nav.navigate(DeviceRoute(it)) },
                onOpenPorts = openPorts,
            )

            if (confirmStop) {
                AlertDialog(
                    onDismissRequest = { confirmStop = false },
                    title = { Text(stringResource(R.string.scan_stop_title)) },
                    text = { Text(stringResource(R.string.scan_stop_text)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmStop = false
                            vm.cancelOperation()
                            nav.popBackStack()
                        }) { Text(stringResource(R.string.action_stop)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.action_continue_scan)) }
                    },
                )
            }
        }

        composable<DeviceRoute> { entry ->
            val route = entry.toRoute<DeviceRoute>()
            val dvm: DeviceViewModel = viewModel { DeviceViewModel(app, route.deviceId) }
            val ui by dvm.ui.collectAsStateWithLifecycle()
            DeviceScreen(
                state = state,
                ui = ui,
                onBack = { nav.popBackStack() },
                onSave = dvm::save,
                onUseName = dvm::useName,
                onPing = dvm::startPing,
                onCancelPing = dvm::cancelPing,
                onOpenPorts = { nav.navigate(PortsRoute(route.deviceId)) },
                onOpenPortsOf = openPorts,
                onCancelOperation = dvm::cancelOperation,
                loadCandidates = dvm::mergeCandidates,
                onMerge = { other ->
                    dvm.merge(other) { survivor ->
                        // Если выжила другая запись, открываем её вместо удалённой.
                        if (survivor != route.deviceId) {
                            nav.navigate(DeviceRoute(survivor)) {
                                popUpTo<DeviceRoute> { inclusive = true }
                            }
                        }
                    }
                },
            )
        }

        composable<PortsRoute> { entry ->
            val route = entry.toRoute<PortsRoute>()
            val pvm: PortsViewModel = viewModel { PortsViewModel(app, route.deviceId) }
            val ui by pvm.ui.collectAsStateWithLifecycle()
            // Уход во время своего скана портов: остановить или оставить идти в фоне.
            var confirmLeave by remember { mutableStateOf(false) }
            val scanningHere = state.ports?.let { it.running && it.deviceId == route.deviceId } == true
            BackHandler(enabled = scanningHere) { confirmLeave = true }
            PortsScreen(
                state = state,
                ui = ui,
                serviceRules = app.serviceRules,
                onBack = { if (scanningHere) confirmLeave = true else nav.popBackStack() },
                onStart = pvm::startPortScan,
                onCancelOperation = pvm::cancelOperation,
                onOpenPortsOf = openPorts,
            )
            if (confirmLeave) {
                AlertDialog(
                    onDismissRequest = { confirmLeave = false },
                    title = { Text(stringResource(R.string.ports_stop_title)) },
                    text = { Text(stringResource(R.string.ports_stop_text)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmLeave = false
                            pvm.cancelOperation()
                            nav.popBackStack()
                        }) { Text(stringResource(R.string.action_stop)) }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            confirmLeave = false
                            nav.popBackStack()
                        }) { Text(stringResource(R.string.action_continue_background)) }
                    },
                )
            }
        }
    }
}
