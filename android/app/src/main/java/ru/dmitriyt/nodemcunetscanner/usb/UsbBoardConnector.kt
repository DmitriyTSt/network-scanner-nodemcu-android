package ru.dmitriyt.nodemcunetscanner.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import ru.dmitriyt.nodemcunetscanner.session.BoardSession

/**
 * Обнаружение CH340, системное USB-разрешение, открытие порта 115200 8N1
 * и реакция на attach/detach. Сетевой смысл событий здесь не разбирается.
 */
class UsbBoardConnector(
    context: Context,
    private val session: BoardSession,
    private val log: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private var link: UsbSerialLink? = null
    private var linkDeviceName: String? = null
    private var permissionRequestedFor: String? = null
    private var started = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    log("USB permission result: granted=$granted")
                    if (granted) refresh() else session.onPermissionDenied()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    log("USB attached")
                    permissionRequestedFor = null
                    refresh()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = intent.usbDevice()
                    log("USB detached: ${device?.deviceName}")
                    if (device == null || device.deviceName == linkDeviceName) closeLink()
                    permissionRequestedFor = null
                    refresh()
                }
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    /** Переоценить состояние USB: найти плату, запросить разрешение или открыть порт. */
    fun refresh() {
        val current = link
        if (current != null) {
            if (usbManager.deviceList.values.any { it.deviceName == linkDeviceName }) return
            closeLink()
        }
        val driver = findDriver()
        if (driver == null) {
            session.onNoDevice()
            return
        }
        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            session.onPermissionRequired()
            if (permissionRequestedFor != device.deviceName) {
                permissionRequestedFor = device.deviceName
                requestPermission(device)
            }
            return
        }
        open(driver)
    }

    /** Повторный запрос разрешения по кнопке пользователя. */
    fun requestPermissionAgain() {
        val driver = findDriver() ?: return session.onNoDevice()
        permissionRequestedFor = driver.device.deviceName
        session.onPermissionRequired()
        requestPermission(driver.device)
    }

    private fun findDriver(): UsbSerialDriver? =
        UsbSerialProber.getDefaultProber().findAllDrivers(usbManager).firstOrNull()

    private fun requestPermission(device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        // FLAG_MUTABLE нужен, чтобы система добавила EXTRA_PERMISSION_GRANTED; intent явный (setPackage).
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(appContext, 0, intent, flags)
        log("requesting USB permission for ${device.deviceName}")
        usbManager.requestPermission(device, pi)
    }

    private fun open(driver: UsbSerialDriver) {
        val connection = usbManager.openDevice(driver.device)
        if (connection == null) {
            session.onOpenFailed("openDevice returned null")
            return
        }
        val port = driver.ports.first()
        try {
            port.open(connection)
            port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            // NodeMCU: RTS -> EN (reset), DTR -> GPIO0. Держим обе линии неактивными.
            port.rts = false
            port.dtr = false
        } catch (e: Exception) {
            try {
                port.close()
            } catch (_: Exception) {
            }
            connection.close()
            session.onOpenFailed(e.message ?: e.javaClass.simpleName)
            return
        }
        val newLink = UsbSerialLink(port, connection)
        link = newLink
        linkDeviceName = driver.device.deviceName
        log("USB port opened: ${driver.javaClass.simpleName} ${driver.device.deviceName}")
        newLink.start()
        session.attach(newLink)
    }

    private fun closeLink() {
        val l = link ?: return
        link = null
        linkDeviceName = null
        session.detach()
        l.close()
    }

    private fun Intent.usbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    companion object {
        const val ACTION_USB_PERMISSION = "ru.dmitriyt.nodemcunetscanner.USB_PERMISSION"
        const val BAUD_RATE = 115_200
    }
}
