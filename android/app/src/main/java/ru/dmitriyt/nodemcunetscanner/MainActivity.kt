package ru.dmitriyt.nodemcunetscanner

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import ru.dmitriyt.nodemcunetscanner.ui.AppTheme
import ru.dmitriyt.nodemcunetscanner.ui.AppNavigation

class MainActivity : ComponentActivity() {
    private val app get() = application as ScannerApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                // Подложка цвета темы под анимациями переходов вместо фона окна.
                Surface(color = MaterialTheme.colorScheme.background) {
                    AppNavigation()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        app.connector.refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // USB_DEVICE_ATTACHED при уже открытом экране.
        app.connector.refresh()
    }
}
