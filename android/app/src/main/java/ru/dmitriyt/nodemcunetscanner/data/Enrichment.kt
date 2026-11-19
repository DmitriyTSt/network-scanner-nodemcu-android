package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Виды сетевых имён (колонка `device_name.kind`). */
object NameKind {
    /** Имя, которое устройство само показывает людям: UPnP/WSD friendlyName, TXT `fn`. */
    const val FRIENDLY = "friendly"

    /** Имя хоста: DNS PTR, mDNS `.local`. */
    const val HOSTNAME = "hostname"

    /** Имя NetBIOS (Windows/Samba). */
    const val NETBIOS = "netbios"

    /** Имя компьютера Windows из WS-Discovery (`pub:Computer`). */
    const val COMPUTER = "computer"

    /** Имя экземпляра сервиса DNS-SD («Living Room»). */
    const val SERVICE = "service"
}

/** Ключи атрибутов (`device_attr.key`), общие для разных источников. */
object AttrKey {
    const val MANUFACTURER = "manufacturer"
    const val MODEL = "model"
    const val MODEL_NUMBER = "model_number"
    const val MODEL_DESCRIPTION = "model_description"
    const val DEVICE_TYPE = "device_type"
    const val SERVER = "server"
    const val WORKGROUP = "workgroup"
    const val WSD_TYPES = "wsd_types"
}

data class Enrichment(
    val names: List<Name> = emptyList(),
    val services: List<Service> = emptyList(),
    val attrs: List<Attr> = emptyList(),
) {
    data class Name(val kind: String, val value: String)
    data class Service(val type: String, val name: String, val port: Int?)
    data class Attr(val key: String, val value: String)

    val isEmpty: Boolean get() = names.isEmpty() && services.isEmpty() && attrs.isEmpty()
}

/**
 * Поля `device_info` (docs/protocol.md §7) → нормализованные имена, сервисы и атрибуты.
 * Чистая функция: неизвестные поля игнорируются, пустые и мусорные значения отбрасываются.
 */
object EnrichmentParser {

    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".localdomain", ".home.arpa", ".internal")
    private val JUNK_NAMES = setOf("localhost", "unknown", "(none)", "none")

    fun parse(source: String, fields: JsonObject): Enrichment {
        val names = mutableListOf<Enrichment.Name>()
        val services = mutableListOf<Enrichment.Service>()
        val attrs = mutableListOf<Enrichment.Attr>()
        fun name(kind: String, raw: String?) {
            val v = if (kind == NameKind.HOSTNAME) hostname(raw) else clean(raw)
            if (v != null && v.lowercase() !in JUNK_NAMES && !isIpLike(v)) names += Enrichment.Name(kind, v)
        }
        fun attr(key: String, raw: String?) {
            clean(raw)?.let { attrs += Enrichment.Attr(key, it) }
        }
        when (source) {
            "dns" -> name(NameKind.HOSTNAME, fields.str("hostname"))
            "mdns" -> {
                name(NameKind.HOSTNAME, fields.str("hostname"))
                (fields["services"] as? JsonArray)?.forEach { el ->
                    val o = el as? JsonObject ?: return@forEach
                    val type = clean(o.str("type")) ?: return@forEach
                    val instance = clean(o.str("name")) ?: ""
                    val port = (o["port"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    services += Enrichment.Service(type, instance, port)
                    if (instance.isNotEmpty()) name(NameKind.SERVICE, instance)
                }
                (fields["txt"] as? JsonObject)?.forEach { (key, el) ->
                    val value = (el as? JsonPrimitive)?.contentOrNull
                    when (key.lowercase()) {
                        "fn" -> name(NameKind.FRIENDLY, value)
                        // У AirPlay `md` — список метаданных ("0,1,2"), а не модель.
                        "md" -> if (value != null && value.any { it.isLetter() }) attr(AttrKey.MODEL, value)
                        "model", "rpmd", "ty", "usb_mdl", "product" -> attr(AttrKey.MODEL, value?.trim('(', ')'))
                        "manufacturer", "usb_mfg" -> attr(AttrKey.MANUFACTURER, value)
                    }
                }
            }
            "netbios" -> {
                name(NameKind.NETBIOS, fields.str("netbios_name"))
                attr(AttrKey.WORKGROUP, fields.str("workgroup"))
            }
            "ssdp" -> attr(AttrKey.SERVER, fields.str("server"))
            "upnp" -> {
                name(NameKind.FRIENDLY, fields.str("friendly_name"))
                attr(AttrKey.MANUFACTURER, fields.str("manufacturer"))
                attr(AttrKey.MODEL, fields.str("model"))
                attr(AttrKey.MODEL_NUMBER, fields.str("model_number"))
                attr(AttrKey.MODEL_DESCRIPTION, fields.str("model_description"))
                attr(AttrKey.DEVICE_TYPE, fields.str("device_type"))
            }
            "wsd" -> {
                (fields["types"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { attrs += Enrichment.Attr(AttrKey.WSD_TYPES, it.joinToString(" ")) }
                name(NameKind.FRIENDLY, fields.str("friendly_name"))
                attr(AttrKey.MANUFACTURER, fields.str("manufacturer"))
                attr(AttrKey.MODEL, fields.str("model"))
                // Windows: "DESKTOP-AB12/Workgroup:WORKGROUP" или "PC/Domain:CORP".
                fields.str("computer")?.let { c ->
                    val computerName = c.substringBefore('/')
                    name(NameKind.COMPUTER, computerName)
                    val group = c.substringAfter('/', "").substringAfter(':', "")
                    attr(AttrKey.WORKGROUP, group)
                }
            }
        }
        return Enrichment(names.distinct(), services.distinct(), attrs.distinct())
    }

    /** Имя хоста без завершающей точки и локальных суффиксов: "lr-tv.local." → "lr-tv". */
    fun hostname(raw: String?): String? {
        var v = clean(raw)?.trimEnd('.') ?: return null
        LOCAL_SUFFIXES.firstOrNull { v.endsWith(it, ignoreCase = true) && v.length > it.length }?.let {
            v = v.dropLast(it.length)
        }
        return v.ifBlank { null }
    }

    private fun clean(raw: String?): String? = raw?.replace(Regex("\\s+"), " ")?.trim()?.ifEmpty { null }

    private fun isIpLike(v: String): Boolean = ipv4ToLong(v) != null || v.replace('-', '.').let { ipv4ToLong(it) != null }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
