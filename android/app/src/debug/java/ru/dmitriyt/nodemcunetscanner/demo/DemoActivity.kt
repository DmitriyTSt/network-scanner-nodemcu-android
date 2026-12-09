package ru.dmitriyt.nodemcunetscanner.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import ru.dmitriyt.nodemcunetscanner.data.AppDatabase
import ru.dmitriyt.nodemcunetscanner.data.HistoryMerger
import ru.dmitriyt.nodemcunetscanner.data.HistoryRepository
import ru.dmitriyt.nodemcunetscanner.data.NetworkSnapshot
import ru.dmitriyt.nodemcunetscanner.data.NetworkSummary
import ru.dmitriyt.nodemcunetscanner.data.OuiDatabase
import ru.dmitriyt.nodemcunetscanner.data.Recognizer
import ru.dmitriyt.nodemcunetscanner.session.BoardInfo
import ru.dmitriyt.nodemcunetscanner.session.Phase
import ru.dmitriyt.nodemcunetscanner.session.PingSample
import ru.dmitriyt.nodemcunetscanner.session.PingState
import ru.dmitriyt.nodemcunetscanner.session.PingStatus
import ru.dmitriyt.nodemcunetscanner.session.PingSummary
import ru.dmitriyt.nodemcunetscanner.session.SessionState
import ru.dmitriyt.nodemcunetscanner.session.WifiInfo
import ru.dmitriyt.nodemcunetscanner.ui.AppTheme
import ru.dmitriyt.nodemcunetscanner.ui.DeviceScreen
import ru.dmitriyt.nodemcunetscanner.ui.DeviceUi
import ru.dmitriyt.nodemcunetscanner.ui.HomeScreen
import ru.dmitriyt.nodemcunetscanner.ui.NetworkScreen

/**
 * Демо-экран для скриншотов README (только debug-сборка). Без платы и без основной базы:
 * история [DemoData] пишется в Room в памяти, а экраны получают снимки от настоящего
 * [HistoryRepository] — с OUI-базой и правилами распознавания из assets.
 *
 * `adb shell am start -n ru.dmitriyt.nodemcunetscanner/.demo.DemoActivity --es screen home|network|device`
 */
class DemoActivity : ComponentActivity() {

    private class Demo(
        val state: SessionState,
        val history: List<NetworkSummary>,
        val snapshot: NetworkSnapshot,
        val boardVendor: String?,
        val device: DeviceUi?,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = intent.getStringExtra(EXTRA_SCREEN) ?: "home"
        setContent {
            AppTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    var demo by remember { mutableStateOf<Demo?>(null) }
                    LaunchedEffect(Unit) { demo = withContext(Dispatchers.IO) { load() } }
                    demo?.let { Render(screen, it) }
                }
            }
        }
    }

    private suspend fun load(): Demo {
        val db = Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java).build()
        val dao = db.history()
        val oui = OuiDatabase { assets.open("oui.tsv") }
        val recognizer = Recognizer.load(assets.open("recognition_rules.json"))
        val history = HistoryRepository(dao, oui) { recognizer }

        val (networkId, ids) = DemoData.seed(dao)
        val snapshot = history.network(networkId).first()
        val deviceId = ids.getValue(DemoData.CARD_IP)
        val item = snapshot.items.first { it.device.id == deviceId }
        val suggestion = snapshot.lastScan?.let { last ->
            HistoryMerger.mergeSuggestion(item.device, snapshot.items.map { it.device }, last.id, snapshot.foundInLast)
        }?.let { s -> snapshot.items.firstOrNull { it.device.id == s.id } }
        val device = DeviceUi(
            item = item,
            network = snapshot.network,
            suggestion = suggestion,
            ipHistory = history.ipHistory(deviceId).first(),
            oldMacs = history.macs(deviceId).first().filter { it != item.device.mac },
            lastPortScan = history.lastPortScan(deviceId).first(),
        )
        return Demo(
            state = sessionState(),
            history = history.summaries.first(),
            snapshot = snapshot,
            boardVendor = oui.vendor(DemoData.BOARD_MAC),
            device = device,
        )
    }

    /** Плата подключена к демо-сети и свободна; у карточки — завершённый ping. */
    private fun sessionState(): SessionState {
        val samples = listOf(6.1, 5.4, 9.8, 5.9)
        return SessionState(
            phase = Phase.READY,
            board = BoardInfo(
                firmware = "0.5.0",
                protocol = 1,
                board = "esp8266",
                mac = DemoData.BOARD_MAC,
                capabilities = setOf(
                    BoardInfo.CAP_WIFI_SCAN,
                    BoardInfo.CAP_PING,
                    BoardInfo.CAP_SCAN_FULL,
                    BoardInfo.CAP_SCAN_HINTS,
                    BoardInfo.CAP_PORTS,
                ),
            ),
            wifi = WifiInfo(
                ssid = DemoData.SSID,
                ip = DemoData.BOARD_IP,
                mask = DemoData.MASK,
                gateway = DemoData.GATEWAY,
                dns = listOf(DemoData.GATEWAY),
                rssi = -54,
                bssid = DemoData.ROUTER_BSSID,
                boardMac = DemoData.BOARD_MAC,
            ),
            ping = PingState(
                requestId = "demo-ping",
                ip = DemoData.CARD_IP,
                status = PingStatus.DONE,
                count = samples.size,
                samples = samples.mapIndexed { i, rtt -> PingSample(i + 1, rtt) },
                summary = PingSummary(
                    sent = samples.size,
                    received = samples.size,
                    lossPercent = 0,
                    rttMinMs = samples.min(),
                    rttAvgMs = samples.average(),
                    rttMaxMs = samples.max(),
                ),
            ),
        )
    }

    @Composable
    private fun Render(screen: String, demo: Demo) {
        when (screen) {
            "network" -> NetworkScreen(
                state = demo.state,
                snapshot = demo.snapshot,
                boardVendor = demo.boardVendor,
                onBack = {},
                onCancel = {},
                onRescan = {},
                onFullScan = {},
                onOpenDevice = {},
                onOpenPorts = {},
            )
            "device" -> DeviceScreen(
                state = demo.state,
                ui = demo.device,
                onBack = {},
                onSave = { _, _, _ -> },
                onUseName = {},
                onPing = {},
                onCancelPing = {},
                onOpenPorts = {},
                onOpenPortsOf = {},
                onCancelOperation = {},
                loadCandidates = { emptyList() },
                onMerge = {},
            )
            else -> HomeScreen(
                state = demo.state,
                profileError = false,
                history = demo.history,
                onGrantUsb = {},
                onRetryHandshake = {},
                onOpenAppSettings = {},
                onOpenNetworks = {},
                onStartScan = {},
                onOpenNetwork = {},
                onOpenPorts = {},
                onCancelOperation = {},
            )
        }
    }

    private companion object {
        const val EXTRA_SCREEN = "screen"
    }
}
