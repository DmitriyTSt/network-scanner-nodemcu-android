package ru.dmitriyt.nodemcunetscanner.data

import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Локальная OUI-база IEEE (MA-L/MA-M/MA-S) из `assets/oui.tsv`: строки `PREFIX\tVendor`,
 * PREFIX — 6, 7 или 9 hex-символов. Генерируется `tools/oui_build.py`.
 * Загружается лениво при первом запросе. Для randomized MAC производитель не определяется.
 */
class OuiDatabase(private val open: () -> InputStream) {
    private val mutex = Mutex()
    private var table: OuiTable? = null

    suspend fun vendor(mac: String?): String? {
        if (mac == null || MacAddress.isRandom(mac)) return null
        return table()?.lookup(mac)
    }

    private suspend fun table(): OuiTable? {
        table?.let { return it }
        return mutex.withLock {
            table ?: withContext(Dispatchers.IO) {
                try {
                    open().bufferedReader(Charsets.UTF_8).useLines { OuiTable.parse(it) }
                } catch (e: Exception) {
                    // Без базы приложение работает: производитель просто не показывается.
                    OuiTable.parse(emptySequence())
                }
            }.also { table = it }
        }
    }
}

class OuiTable private constructor(
    private val ma9: Map<Long, String>,
    private val ma7: Map<Long, String>,
    private val ma6: Map<Long, String>,
) {
    val size: Int get() = ma9.size + ma7.size + ma6.size

    /** Поиск от самого длинного префикса к короткому (MA-S → MA-M → MA-L). */
    fun lookup(mac: String): String? {
        val hex = mac.filter { it.isLetterOrDigit() }
        if (hex.length != 12) return null
        val full = hex.toLongOrNull(16) ?: return null
        return ma9[full ushr 12] ?: ma7[full ushr 20] ?: ma6[full ushr 24]
    }

    companion object {
        fun parse(lines: Sequence<String>): OuiTable {
            val ma9 = HashMap<Long, String>()
            val ma7 = HashMap<Long, String>()
            val ma6 = HashMap<Long, String>()
            val names = HashMap<String, String>() // одна копия строки на производителя
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val prefix = line.substring(0, tab)
                val vendor = line.substring(tab + 1).trim().takeIf { it.isNotEmpty() } ?: continue
                val key = prefix.toLongOrNull(16) ?: continue
                val target = when (prefix.length) {
                    9 -> ma9
                    7 -> ma7
                    6 -> ma6
                    else -> continue
                }
                target[key] = names.getOrPut(vendor) { vendor }
            }
            return OuiTable(ma9, ma7, ma6)
        }
    }
}
