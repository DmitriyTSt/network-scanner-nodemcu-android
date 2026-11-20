package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream

enum class Confidence { LOW, MEDIUM, HIGH }

/** Итог распознавания: тип (имя `DeviceType`), модель и признаки, которые к нему привели. */
data class Recognition(
    val type: String?,
    val model: String?,
    val confidence: Confidence?,
    val reasons: List<String>,
)

/** Отображаемое автоматическое имя и его источник. */
data class AutoName(val value: String, val source: String, val kind: String)

/** Все сетевые наблюдения устройства: вход для имени и распознавания. */
data class DeviceFacts(
    val vendor: String?,
    val randomMac: Boolean,
    val isGateway: Boolean,
    val names: List<DeviceNameEntity>,
    val services: List<DeviceServiceEntity>,
    val attrs: List<DeviceAttrEntity>,
    /** Открытые TCP-порты из истории (этап 4) с HTTP/TLS-наблюдениями. */
    val ports: List<DevicePortEntity> = emptyList(),
) {
    /** Тексты HTTP/TLS-проб: Server, title, realm, CN и O сертификата. */
    val webTexts: List<String>
        get() = ports.flatMap { listOfNotNull(it.httpServer, it.httpTitle, it.httpRealm, it.tlsSubject, it.tlsOrg) }

    fun attrValues(key: String): List<String> = attrs.filter { it.key == key }.map { it.value }
}

object NameChooser {
    /**
     * Приоритет (docs/scanning.md §7): имя, которое устройство показывает людям (UPnP → WSD → TXT fn),
     * затем имя хоста (mDNS → NetBIOS → имя компьютера WSD → DNS), затем имя экземпляра сервиса.
     * Внутри одного уровня — более свежее наблюдение.
     */
    private val ORDER = listOf(
        NameKind.FRIENDLY to "upnp",
        NameKind.FRIENDLY to "wsd",
        NameKind.FRIENDLY to "mdns",
        NameKind.HOSTNAME to "mdns",
        NameKind.NETBIOS to "netbios",
        NameKind.COMPUTER to "wsd",
        NameKind.HOSTNAME to "dns",
        NameKind.SERVICE to "mdns",
    )

    /**
     * [attrs] уточняют приоритет: friendlyName UPnP-медиасервера (DLNA-программа на ПК или NAS)
     * называет сервис, а не устройство, поэтому идёт после имён хоста.
     */
    /** Имена по умолчанию, которые ничего не говорят об устройстве: уступают любым другим. */
    private val GENERIC = setOf("android", "iphone", "ipad", "samsung", "macbookpro", "macbook", "localhost", "espressif", "esp", "linux")

    private fun generic(value: String): Boolean = value.lowercase().trimEnd { it.isDigit() || it == '-' } in GENERIC

    /** Подряд ≥ 16 hex-символов (дефисы UUID не считаются). */
    private val OPAQUE = Regex("[0-9a-f]{16,}")

    /**
     * Машинный идентификатор вместо имени: UUID или хэш. Например, Home Assistant анонсирует
     * `_home-assistant._tcp` с целью SRV `<uuid>.local`, и этот «hostname» mDNS был бы свежее
     * настоящего `home-rpi`. MAC вида `dc:a6:32:…` сюда не попадает — двоеточия разрывают серию.
     */
    internal fun opaque(value: String): Boolean = OPAQUE.containsMatchIn(value.lowercase().replace("-", ""))

    /** Сначала конкретные человекочитаемые имена, затем общие («Android»), в последнюю очередь UUID/хэши. */
    fun pick(names: List<DeviceNameEntity>, attrs: List<DeviceAttrEntity> = emptyList()): AutoName? {
        val readable = names.filterNot { opaque(it.value) }
        val specific = readable.filterNot { generic(it.value) }
        return pickOrdered(specific, attrs) ?: pickOrdered(readable, attrs) ?: pickOrdered(names, attrs)
    }

    private fun pickOrdered(names: List<DeviceNameEntity>, attrs: List<DeviceAttrEntity>): AutoName? {
        if (names.isEmpty()) return null
        val mediaServer = attrs.any { it.source == "upnp" && it.key == AttrKey.DEVICE_TYPE && it.value.contains("MediaServer", ignoreCase = true) }
        val order = if (mediaServer) {
            ORDER.filterNot { it == NameKind.FRIENDLY to "upnp" }.let { o ->
                val i = o.indexOf(NameKind.SERVICE to "mdns")
                o.subList(0, i) + (NameKind.FRIENDLY to "upnp") + o.subList(i, o.size)
            }
        } else {
            ORDER
        }
        for ((kind, source) in order) {
            val best = names.filter { it.kind == kind && it.source == source }.maxByOrNull { it.lastSeenAt } ?: continue
            return AutoName(best.value, best.source, best.kind)
        }
        return names.maxByOrNull { it.lastSeenAt }?.let { AutoName(it.value, it.source, it.kind) }
    }
}

/** Файл правил `assets/recognition_rules.json`; версионируется отдельно от приложения. */
@Serializable
data class RuleSet(val version: Int, val rules: List<Rule>)

/**
 * Правило срабатывает, если выполнены все заданные условия; внутри списка — любое значение.
 * Регулярные выражения не зависят от регистра и ищут вхождение.
 */
@Serializable
data class Rule(
    val id: String,
    val type: String,
    val confidence: Confidence,
    val reason: String,
    /** Модель, если правило её однозначно задаёт (например, «Raspberry Pi»). */
    val model: String? = null,
    val service: List<String>? = null,
    val vendor: String? = null,
    val name: String? = null,
    val modelMatch: String? = null,
    val manufacturer: String? = null,
    val deviceType: String? = null,
    val wsdType: String? = null,
    val server: String? = null,
    val gateway: Boolean? = null,
    val netbios: Boolean? = null,
    /** Открыт любой из портов (только подсказка: порт можно открыть на чём угодно). */
    val port: List<Int>? = null,
    /** Регулярное выражение по HTTP Server/title/realm и CN/O TLS-сертификата. */
    val http: String? = null,
)

class Recognizer(private val rules: RuleSet) {

    private val compiled = HashMap<String, Regex>()

    private fun rx(pattern: String): Regex = compiled.getOrPut(pattern) { Regex(pattern, RegexOption.IGNORE_CASE) }

    private fun anyMatch(pattern: String?, values: List<String>): Boolean =
        pattern == null || values.any { rx(pattern).containsMatchIn(it) }

    fun matches(rule: Rule, f: DeviceFacts): Boolean {
        val types = f.services.map { it.type.lowercase() }.toSet()
        if (rule.service != null && rule.service.none { it.lowercase() in types }) return false
        if (rule.vendor != null && (f.vendor == null || !rx(rule.vendor).containsMatchIn(f.vendor))) return false
        if (!anyMatch(rule.name, f.names.map { it.value })) return false
        if (!anyMatch(rule.modelMatch, f.attrValues(AttrKey.MODEL) + f.attrValues(AttrKey.MODEL_DESCRIPTION))) return false
        if (!anyMatch(rule.manufacturer, f.attrValues(AttrKey.MANUFACTURER))) return false
        if (!anyMatch(rule.deviceType, f.attrValues(AttrKey.DEVICE_TYPE))) return false
        if (!anyMatch(rule.wsdType, f.attrValues(AttrKey.WSD_TYPES))) return false
        if (!anyMatch(rule.server, f.attrValues(AttrKey.SERVER))) return false
        if (rule.gateway != null && rule.gateway != f.isGateway) return false
        if (rule.netbios != null && rule.netbios != f.names.any { it.source == "netbios" }) return false
        if (rule.port != null && f.ports.none { it.port in rule.port }) return false
        if (!anyMatch(rule.http, f.webTexts)) return false
        // Пустое правило ни с чем не совпадает.
        return listOf(
            rule.service, rule.vendor, rule.name, rule.modelMatch, rule.manufacturer, rule.deviceType,
            rule.wsdType, rule.server, rule.gateway, rule.netbios, rule.port, rule.http,
        ).any { it != null }
    }

    /**
     * Лучшее совпадение — максимальная уверенность, затем порядок правил в файле. Признаки —
     * причины всех сработавших правил того же типа. Модель — из правила или из наблюдений.
     */
    fun recognize(f: DeviceFacts): Recognition {
        val hits = rules.rules.filter { matches(it, f) }
        val best = hits.withIndex().maxWithOrNull(compareBy({ it.value.confidence }, { -it.index }))?.value
        if (best == null) return Recognition(null, observedModel(f), null, emptyList())
        val same = hits.filter { it.type == best.type }
        val model = best.model ?: same.firstNotNullOfOrNull { it.model } ?: observedModel(f)
        val reasons = same.map { it.reason }.distinct()
        return Recognition(best.type, model, best.confidence, reasons)
    }

    /** Модель из наблюдений: UPnP/WSD (с номером модели), затем TXT mDNS. */
    private fun observedModel(f: DeviceFacts): String? {
        val order = listOf("upnp", "wsd", "mdns")
        for (source in order) {
            val model = f.attrs.firstOrNull { it.source == source && it.key == AttrKey.MODEL }?.value ?: continue
            val number = f.attrs.firstOrNull { it.source == source && it.key == AttrKey.MODEL_NUMBER }?.value
            // Номер модели нужен, только если «модель» — описание ("ASUS Wireless Router" / "RT-AX58U");
            // версии вида "1.0" или "AllShare1.0" к коду модели не приклеиваются.
            return when {
                number == null || model.contains(number, ignoreCase = true) || number.contains(model, ignoreCase = true) -> model
                model.contains(' ') && number.any { it.isLetter() } && number.any { it.isDigit() } -> number
                else -> model
            }
        }
        return null
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun load(input: InputStream): Recognizer = Recognizer(input.use { json.decodeFromString(RuleSet.serializer(), it.readBytes().decodeToString()) })

        fun parse(text: String): Recognizer = Recognizer(json.decodeFromString(RuleSet.serializer(), text))
    }
}
