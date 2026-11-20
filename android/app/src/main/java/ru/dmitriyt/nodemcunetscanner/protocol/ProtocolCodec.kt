package ru.dmitriyt.nodemcunetscanner.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

object Protocol {
    const val VERSION = 1
    const val MAX_LINE_BYTES = 4096
    const val REDACTED = "***"
}

/** Результат разбора одной полной строки от платы. */
sealed interface Decoded {
    data class Event(val event: BoardEvent) : Decoded

    /** Не JSON (например, загрузочный шум ESP8266). */
    data class Noise(val line: String) : Decoded

    /** JSON, но не соответствует конверту протокола. */
    data class Invalid(val reason: String, val protocolMismatch: Boolean = false) : Decoded
}

object ProtocolCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeCommand(name: String, id: String, data: JsonObject = JsonObject(emptyMap())): String =
        buildJsonObject {
            put("v", Protocol.VERSION)
            put("type", "cmd")
            put("name", name)
            put("id", id)
            put("data", data)
        }.toString()

    fun decode(line: String): Decoded {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return Decoded.Noise(line)
        val root: JsonObject = try {
            json.parseToJsonElement(trimmed) as? JsonObject ?: return Decoded.Noise(line)
        } catch (e: Exception) {
            return Decoded.Noise(line)
        }
        val v = root.int("v") ?: return Decoded.Invalid("missing v")
        if (v != Protocol.VERSION) return Decoded.Invalid("unsupported envelope v=$v", protocolMismatch = true)
        if (root.string("type") != "event") return Decoded.Invalid("type is not event")
        val name = root.string("name") ?: return Decoded.Invalid("missing name")
        val id = root.string("id")
        val data = root["data"] as? JsonObject ?: return Decoded.Invalid("missing data object")
        return try {
            Decoded.Event(parseEvent(name, id, data))
        } catch (e: IllegalArgumentException) {
            Decoded.Invalid("bad $name: ${e.message}")
        }
    }

    private fun parseEvent(name: String, id: String?, d: JsonObject): BoardEvent = when (name) {
        "result" -> BoardEvent.Result(id, d)
        "error" -> BoardEvent.Error(
            id = id,
            code = d.string("code") ?: "INTERNAL_ERROR",
            message = d.string("message") ?: "",
            retryable = d.bool("retryable") ?: false,
        )
        "wifi_state" -> BoardEvent.WifiState(id, d.string("state") ?: "")
        "progress" -> BoardEvent.Progress(
            id = id,
            stage = d.string("stage") ?: "",
            completed = d.int("completed"),
            total = d.int("total"),
            pass = d.int("pass"),
            passes = d.int("passes"),
        )
        "device_found" -> BoardEvent.DeviceFound(
            id = id,
            mac = d.string("mac")?.lowercase(),
            ip = requireNotNull(d.string("ip")) { "ip is required" },
            source = d.string("source") ?: "unknown",
            rttMs = d.double("rtt_ms"),
        )
        "device_info" -> BoardEvent.DeviceInfo(
            id = id,
            mac = d.string("mac")?.lowercase(),
            ip = requireNotNull(d.string("ip")) { "ip is required" },
            source = d.string("source") ?: "unknown",
            fields = d["fields"] as? JsonObject ?: JsonObject(emptyMap()),
        )
        "wifi_network" -> BoardEvent.WifiNetwork(
            id = id,
            ssid = requireNotNull(d.string("ssid")) { "ssid is required" },
            bssid = d.string("bssid"),
            rssi = d.int("rssi") ?: -100,
            channel = d.int("channel"),
            auth = d.string("auth") ?: "unknown",
        )
        "ping_sample" -> BoardEvent.PingSample(
            id = id,
            seq = requireNotNull(d.int("seq")) { "seq is required" },
            status = d.string("status") ?: "unknown",
            rttMs = d.double("rtt_ms"),
        )
        "port_result" -> BoardEvent.PortResult(
            id = id,
            port = requireNotNull(d.int("port")?.takeIf { it in 1..65535 }) { "port is required" },
            state = d.string("state") ?: "unknown",
            serviceGuess = d.string("service_guess"),
        )
        "port_info" -> BoardEvent.PortInfo(
            id = id,
            port = requireNotNull(d.int("port")?.takeIf { it in 1..65535 }) { "port is required" },
            source = d.string("source") ?: "unknown",
            fields = d["fields"] as? JsonObject ?: JsonObject(emptyMap()),
        )
        "heartbeat" -> BoardEvent.Heartbeat(id)
        "done" -> BoardEvent.Done(id, d)
        "cancelled" -> BoardEvent.Cancelled(id, d)
        "wifi_lost" -> BoardEvent.WifiLost
        "boot" -> BoardEvent.Boot(d.string("firmware"), d.string("reset_reason"))
        else -> BoardEvent.Unknown(id, name)
    }

    /** Строка для логов: значение поля password (на любом уровне data) заменяется. */
    fun redact(line: String): String {
        if (!line.contains("password")) return line
        return try {
            val root = json.parseToJsonElement(line.trim())
            redactElement(root).toString()
        } catch (e: Exception) {
            "<unparseable line with password field redacted>"
        }
    }

    private fun redactElement(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { (k, v) -> if (k == "password") JsonPrimitive(Protocol.REDACTED) else redactElement(v) })
        else -> e
    }
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
