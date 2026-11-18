package ru.dmitriyt.nodemcunetscanner.usb

import java.io.ByteArrayOutputStream
import ru.dmitriyt.nodemcunetscanner.protocol.Protocol

/**
 * Собирает JSON Lines из произвольных фрагментов USB-чтения.
 * '\r' перед '\n' отбрасывается, пустые строки пропускаются.
 * Строка длиннее [maxBytes] отбрасывается целиком до следующего '\n',
 * а вместо неё возвращается [Frame.Overflow].
 */
class LineFramer(private val maxBytes: Int = Protocol.MAX_LINE_BYTES) {

    sealed interface Frame {
        data class Line(val text: String) : Frame
        data object Overflow : Frame
    }

    private val buffer = ByteArrayOutputStream(512)
    private var discarding = false

    fun feed(bytes: ByteArray, length: Int = bytes.size): List<Frame> {
        var out: MutableList<Frame>? = null
        for (i in 0 until length) {
            val b = bytes[i]
            if (b == '\n'.code.toByte()) {
                val frame = finishLine()
                if (frame != null) {
                    if (out == null) out = ArrayList(4)
                    out.add(frame)
                }
                continue
            }
            if (discarding) continue
            if (buffer.size() >= maxBytes) {
                discarding = true
                buffer.reset()
                continue
            }
            buffer.write(b.toInt())
        }
        return out ?: emptyList()
    }

    fun reset() {
        buffer.reset()
        discarding = false
    }

    private fun finishLine(): Frame? {
        if (discarding) {
            discarding = false
            buffer.reset()
            return Frame.Overflow
        }
        var bytes = buffer.toByteArray()
        buffer.reset()
        if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes = bytes.copyOf(bytes.size - 1)
        if (bytes.isEmpty()) return null
        return Frame.Line(String(bytes, Charsets.UTF_8))
    }
}
