package ru.dmitriyt.nodemcunetscanner

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.dmitriyt.nodemcunetscanner.data.AppDatabase
import ru.dmitriyt.nodemcunetscanner.data.HistoryRepository
import ru.dmitriyt.nodemcunetscanner.data.OuiDatabase
import ru.dmitriyt.nodemcunetscanner.data.PortRecorder
import ru.dmitriyt.nodemcunetscanner.data.Recognizer
import ru.dmitriyt.nodemcunetscanner.data.ScanRecorder
import ru.dmitriyt.nodemcunetscanner.data.ServiceRules
import ru.dmitriyt.nodemcunetscanner.session.BoardSession
import ru.dmitriyt.nodemcunetscanner.usb.UsbBoardConnector
import ru.dmitriyt.nodemcunetscanner.wifi.WifiProfileStore

/** Сеанс с платой живёт на уровне процесса, а не экрана: поворот экрана его не рвёт. */
class ScannerApp : Application() {
    lateinit var session: BoardSession
        private set
    lateinit var connector: UsbBoardConnector
        private set
    lateinit var profiles: WifiProfileStore
        private set
    lateinit var db: AppDatabase
        private set
    lateinit var oui: OuiDatabase
        private set
    lateinit var history: HistoryRepository
        private set

    /** Подписи сервисов открытых портов (assets/service_rules.json). */
    val serviceRules: ServiceRules by lazy { ServiceRules.load(assets.open("service_rules.json")) }

    override fun onCreate() {
        super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // Строки протокола логируются только в debug и всегда через ProtocolCodec.redact.
        val log: (String) -> Unit = { if (BuildConfig.DEBUG) Log.d(TAG, it) }
        db = AppDatabase.create(this)
        oui = OuiDatabase { assets.open("oui.tsv") }
        val rules = lazy { Recognizer.load(assets.open("recognition_rules.json")) }
        history = HistoryRepository(db.history(), oui) { rules.value }
        session = BoardSession(scope, appVersion = BuildConfig.VERSION_NAME, log = log)
        ScanRecorder(db.history(), scope, log).start(session.scanEvents)
        PortRecorder(db.history(), scope, log).start(session.portEvents)
        connector = UsbBoardConnector(this, session, log)
        profiles = WifiProfileStore(db.profiles())
        scope.launch(Dispatchers.IO) { WifiProfileStore.deleteLegacyDataStore(this@ScannerApp) }
        connector.start()
    }

    companion object {
        const val TAG = "NodeMcuBoard"
    }
}
