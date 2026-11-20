package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * HTTP/TLS-наблюдения на открытом порту (`port_info`, docs/protocol.md §9). Поля — как их
 * сообщила плата: строки уже нормализованы и не длиннее 64 байт.
 */
data class PortDetails(
    val httpStatus: Int? = null,
    val httpServer: String? = null,
    val httpTitle: String? = null,
    val httpLocation: String? = null,
    val httpRealm: String? = null,
    val tlsSubject: String? = null,
    val tlsOrg: String? = null,
    val tlsIssuer: String? = null,
    val tlsNotAfter: String? = null,
    val tlsSan: List<String> = emptyList(),
    val tlsSelfSigned: Boolean? = null,
) {
    val hasHttp: Boolean get() = httpStatus != null
    val hasTls: Boolean get() = tlsSubject != null || tlsOrg != null || tlsIssuer != null || tlsSan.isNotEmpty()

    /** Новое наблюдение дополняет прежнее: заменяется только часть своего источника. */
    fun mergedWith(other: PortDetails): PortDetails = PortDetails(
        httpStatus = other.httpStatus ?: httpStatus,
        httpServer = if (other.hasHttp) other.httpServer else httpServer,
        httpTitle = if (other.hasHttp) other.httpTitle else httpTitle,
        httpLocation = if (other.hasHttp) other.httpLocation else httpLocation,
        httpRealm = if (other.hasHttp) other.httpRealm else httpRealm,
        tlsSubject = if (other.hasTls) other.tlsSubject else tlsSubject,
        tlsOrg = if (other.hasTls) other.tlsOrg else tlsOrg,
        tlsIssuer = if (other.hasTls) other.tlsIssuer else tlsIssuer,
        tlsNotAfter = if (other.hasTls) other.tlsNotAfter else tlsNotAfter,
        tlsSan = if (other.hasTls) other.tlsSan else tlsSan,
        tlsSelfSigned = if (other.hasTls) other.tlsSelfSigned else tlsSelfSigned,
    )

    companion object {
        fun parse(source: String, f: JsonObject): PortDetails? = when (source) {
            "http" -> f.int("status")?.let { status ->
                PortDetails(
                    httpStatus = status,
                    httpServer = f.text("server"),
                    httpTitle = f.text("title"),
                    httpLocation = f.text("location"),
                    httpRealm = f.text("realm"),
                )
            }
            "tls" -> PortDetails(
                tlsSubject = f.text("subject_cn"),
                tlsOrg = f.text("subject_o"),
                tlsIssuer = f.text("issuer_cn"),
                tlsNotAfter = f.text("not_after"),
                tlsSan = (f["san"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                    ?.filter { it.isNotBlank() }?.take(4) ?: emptyList(),
                tlsSelfSigned = (f["self_signed"] as? JsonPrimitive)?.booleanOrNull,
            ).takeIf { it.hasTls }
            else -> null
        }

        private fun JsonObject.text(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    }
}
