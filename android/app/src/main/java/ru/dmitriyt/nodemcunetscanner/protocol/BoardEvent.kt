package ru.dmitriyt.nodemcunetscanner.protocol

import kotlinx.serialization.json.JsonObject

/** События платы (docs/protocol.md). Неизвестные необязательные поля игнорируются. */
sealed interface BoardEvent {
    val id: String?

    data class Result(override val id: String?, val data: JsonObject) : BoardEvent

    data class Error(
        override val id: String?,
        val code: String,
        val message: String,
        val retryable: Boolean,
    ) : BoardEvent

    data class WifiState(override val id: String?, val state: String) : BoardEvent

    data class Progress(
        override val id: String?,
        val stage: String,
        val completed: Int?,
        val total: Int?,
        val pass: Int? = null,
        val passes: Int? = null,
    ) : BoardEvent

    data class DeviceFound(
        override val id: String?,
        val mac: String?,
        val ip: String,
        val source: String,
        val rttMs: Double?,
    ) : BoardEvent

    data class DeviceInfo(
        override val id: String?,
        val mac: String?,
        val ip: String,
        val source: String,
        val fields: JsonObject,
    ) : BoardEvent

    /** Сеть, которую видит плата (ответ на wifi_scan). */
    data class WifiNetwork(
        override val id: String?,
        val ssid: String,
        val bssid: String?,
        val rssi: Int,
        val channel: Int?,
        val auth: String,
    ) : BoardEvent

    /** Ответ или таймаут одного пакета ping: [rttMs] = null при `timeout`. */
    data class PingSample(override val id: String?, val seq: Int, val status: String, val rttMs: Double?) : BoardEvent

    /** Результат проверки порта: прошивка шлёт только `open` и `error`, остальное — счётчиками в итоге. */
    data class PortResult(override val id: String?, val port: Int, val state: String, val serviceGuess: String?) : BoardEvent

    /** HTTP/TLS-наблюдение на открытом порту (`source` = `http` или `tls`). */
    data class PortInfo(override val id: String?, val port: Int, val source: String, val fields: JsonObject) : BoardEvent

    data class Heartbeat(override val id: String?) : BoardEvent

    data class Done(override val id: String?, val data: JsonObject) : BoardEvent

    data class Cancelled(override val id: String?, val data: JsonObject) : BoardEvent

    /** Асинхронная потеря Wi-Fi (без id). */
    data object WifiLost : BoardEvent {
        override val id: String? = null
    }

    /** Асинхронное событие старта прошивки: плата перезагрузилась. */
    data class Boot(val firmware: String?, val resetReason: String?) : BoardEvent {
        override val id: String? = null
    }

    /** Событие, которое этот клиент не знает; не приводит к падению. */
    data class Unknown(override val id: String?, val name: String) : BoardEvent
}
