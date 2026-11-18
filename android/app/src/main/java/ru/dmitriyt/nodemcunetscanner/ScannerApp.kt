package ru.dmitriyt.nodemcunetscanner

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    override fun onCreate() {
        super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // Строки протокола логируются только в debug и всегда через ProtocolCodec.redact.
        val log: (String) -> Unit = { if (BuildConfig.DEBUG) Log.d(TAG, it) }
        session = BoardSession(scope, appVersion = BuildConfig.VERSION_NAME, log = log)
        connector = UsbBoardConnector(this, session, log)
        profiles = WifiProfileStore(this)
        connector.start()
    }

    companion object {
        const val TAG = "NodeMcuBoard"
    }
}
