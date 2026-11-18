package ru.dmitriyt.nodemcunetscanner.wifi

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Профиль сети: SSID открыто, пароль — только в зашифрованном виде. */
data class WifiProfile(val id: String, val ssid: String, internal val encryptedPassword: String) {
    override fun toString(): String = "WifiProfile(id=$id, ssid=$ssid)"
}

private val Context.wifiDataStore by preferencesDataStore(name = "wifi_profiles")

/**
 * Хранилище Wi-Fi-профилей (этап 1: DataStore; перенос в Room — этап 2).
 * Пароль расшифровывается только в момент подключения.
 */
class WifiProfileStore(context: Context, private val cipher: SecretCipher = SecretCipher()) {
    private val dataStore = context.applicationContext.wifiDataStore
    private val key = stringPreferencesKey("profiles")

    val profiles: Flow<List<WifiProfile>> = dataStore.data.map { prefs -> decode(prefs[key]) }

    suspend fun add(ssid: String, password: String): WifiProfile = withContext(Dispatchers.IO) {
        val profile = WifiProfile(UUID.randomUUID().toString(), ssid, cipher.encrypt(password))
        dataStore.edit { prefs ->
            // Один профиль на SSID: повторное добавление заменяет пароль.
            val list = decode(prefs[key]).filterNot { it.ssid == ssid } + profile
            prefs[key] = encode(list)
        }
        profile
    }

    suspend fun delete(id: String) {
        dataStore.edit { prefs -> prefs[key] = encode(decode(prefs[key]).filterNot { it.id == id }) }
    }

    suspend fun password(id: String): String? = withContext(Dispatchers.IO) {
        val profile = profiles.first().firstOrNull { it.id == id } ?: return@withContext null
        cipher.decrypt(profile.encryptedPassword)
    }

    private fun encode(list: List<WifiProfile>): String = buildJsonArray {
        list.forEach { p ->
            add(
                buildJsonObject {
                    put("id", p.id)
                    put("ssid", p.ssid)
                    put("secret", p.encryptedPassword)
                },
            )
        }
    }.toString()

    private fun decode(raw: String?): List<WifiProfile> {
        if (raw.isNullOrEmpty()) return emptyList()
        val array = try {
            Json.parseToJsonElement(raw) as? JsonArray
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        return array.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val ssid = (o["ssid"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val secret = (o["secret"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            WifiProfile(id, ssid, secret)
        }
    }
}
