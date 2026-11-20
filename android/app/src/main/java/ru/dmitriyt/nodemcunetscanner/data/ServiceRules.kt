package ru.dmitriyt.nodemcunetscanner.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream

/**
 * Подписи сервисов для открытых портов (`assets/service_rules.json`): по номеру порта и по
 * HTTP/TLS-наблюдениям (продукт). Только локальные правила; это предположение, а не доказательство.
 */
@Serializable
data class ServiceRuleSet(
    val version: Int,
    val ports: Map<String, String> = emptyMap(),
    val products: List<ProductRule> = emptyList(),
)

/** [match] — регулярное выражение без учёта регистра по Server, title, realm, CN и O сертификата. */
@Serializable
data class ProductRule(val match: String, val label: String)

class ServiceRules(private val set: ServiceRuleSet) {

    private val products = set.products.map { Regex(it.match, RegexOption.IGNORE_CASE) to it.label }

    /** Сервис порта: продукт по ответу, иначе подпись по номеру, иначе `service_guess` прошивки. */
    fun label(port: Int, guess: String?, details: PortDetails?): String? =
        details?.let(::product) ?: set.ports[port.toString()] ?: guess ?: PopularPorts.GUESS[port]

    fun product(d: PortDetails): String? {
        val texts = listOfNotNull(d.httpServer, d.httpTitle, d.httpRealm, d.tlsSubject, d.tlsOrg)
        return products.firstOrNull { (rx, _) -> texts.any { rx.containsMatchIn(it) } }?.second
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): ServiceRules = ServiceRules(json.decodeFromString(ServiceRuleSet.serializer(), text))

        fun load(input: InputStream): ServiceRules = input.use { parse(it.readBytes().decodeToString()) }
    }
}
