package ru.dmitriyt.nodemcunetscanner.data

/** Что сделать по тапу на открытый порт. */
sealed interface PortAction {
    /** Адрес `ip:port` — на случай, если открыть нечем. */
    val address: String

    /** Веб-интерфейс: открыть в браузере. */
    data class Web(val url: String, override val address: String) : PortAction

    /** Известный протокол со своей схемой (ssh://, smb://…): открыть приложением, если оно есть. */
    data class App(val uri: String, val scheme: String, override val address: String) : PortAction

    /** Открыть нечем — скопировать адрес. */
    data class Copy(override val address: String) : PortAction
}

/**
 * Как открыть открытый порт: веб — по HTTP/TLS-ответу или номеру, известные протоколы — своей
 * схемой, остальное — копированием адреса. Только по уже собранным наблюдениям, без новых запросов.
 */
object PortLinks {

    private val HTTP_PORTS = setOf(80, 81, 591, 5000, 7080, 8000, 8008, 8080, 8081, 8088, 8090, 8096, 8123, 8888, 9000, 9091)
    private val HTTPS_PORTS = setOf(443, 5001, 7443, 8443, 9443)

    private val APP_SCHEMES = mapOf(
        21 to "ftp",
        22 to "ssh",
        23 to "telnet",
        139 to "smb",
        445 to "smb",
        554 to "rtsp",
        8554 to "rtsp",
        5900 to "vnc",
        5901 to "vnc",
    )

    fun actionFor(ip: String, port: Int, details: PortDetails): PortAction {
        val address = "$ip:$port"
        val web = details.hasHttp || details.hasTls || port in HTTP_PORTS || port in HTTPS_PORTS
        // На известном порту другого протокола TLS-сертификат не делает его веб-интерфейсом.
        val scheme = APP_SCHEMES[port]
        if (scheme != null && !details.hasHttp) {
            val uri = when (scheme) {
                "smb" -> "smb://$ip/"
                "rtsp" -> "rtsp://$address/"
                else -> "$scheme://$address"
            }
            return PortAction.App(uri, scheme, address)
        }
        if (web) {
            val https = details.hasTls || port in HTTPS_PORTS
            val defaultPort = if (https) 443 else 80
            val host = if (port == defaultPort) ip else address
            return PortAction.Web(if (https) "https://$host/" else "http://$host/", address)
        }
        return PortAction.Copy(address)
    }
}
