package ru.dmitriyt.nodemcunetscanner.usb

import android.hardware.usb.UsbDeviceConnection
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.dmitriyt.nodemcunetscanner.session.BoardLink
import ru.dmitriyt.nodemcunetscanner.session.LinkFrame

/** Открытый порт CH340: непрерывное чтение в фоне, запись строками. */
class UsbSerialLink(
    private val port: UsbSerialPort,
    private val connection: UsbDeviceConnection,
) : BoardLink {

    private val channel = Channel<LinkFrame>(Channel.UNLIMITED)
    private val framer = LineFramer()
    private val writeMutex = Mutex()
    @Volatile private var closed = false

    private val ioManager = SerialInputOutputManager(
        port,
        object : SerialInputOutputManager.Listener {
            override fun onNewData(data: ByteArray) {
                // Вызывается из потока ioManager; framer используется только здесь.
                for (frame in framer.feed(data)) {
                    channel.trySend(
                        when (frame) {
                            is LineFramer.Frame.Line -> LinkFrame.Line(frame.text)
                            LineFramer.Frame.Overflow -> LinkFrame.Overflow
                        },
                    )
                }
            }

            override fun onRunError(e: Exception) {
                if (!closed) channel.close(IOException("USB read error: ${e.message}", e))
            }
        },
    )

    override val frames: Flow<LinkFrame> = channel.receiveAsFlow()

    fun start() {
        ioManager.start()
    }

    override suspend fun send(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        writeMutex.withLock {
            withContext(Dispatchers.IO) {
                if (closed) throw IOException("port closed")
                port.write(bytes, WRITE_TIMEOUT_MS)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            ioManager.listener = null
            ioManager.stop()
        } catch (_: Exception) {
        }
        try {
            port.close()
        } catch (_: Exception) {
        }
        try {
            connection.close()
        } catch (_: Exception) {
        }
        channel.close()
    }

    private companion object {
        const val WRITE_TIMEOUT_MS = 2_000
    }
}
