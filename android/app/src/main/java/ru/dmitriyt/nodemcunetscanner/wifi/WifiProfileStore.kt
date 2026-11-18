package ru.dmitriyt.nodemcunetscanner.wifi

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import ru.dmitriyt.nodemcunetscanner.data.ProfileDao
import ru.dmitriyt.nodemcunetscanner.data.WifiProfileEntity

/** Профиль сети: SSID открыто, пароль — только в зашифрованном виде. */
data class WifiProfile(val id: String, val ssid: String, internal val encryptedPassword: String) {
    override fun toString(): String = "WifiProfile(id=$id, ssid=$ssid)"
}

/**
 * Хранилище Wi-Fi-профилей в Room. Пароль расшифровывается только в момент подключения.
 * Удаление профиля удаляет и историю сетей с этим SSID.
 */
class WifiProfileStore(private val dao: ProfileDao, private val cipher: SecretCipher = SecretCipher()) {

    val profiles: Flow<List<WifiProfile>> = dao.observe().map { list -> list.map { WifiProfile(it.id, it.ssid, it.secret) } }

    suspend fun add(ssid: String, password: String): WifiProfile = withContext(Dispatchers.IO) {
        val profile = WifiProfile(UUID.randomUUID().toString(), ssid, cipher.encrypt(password))
        dao.upsert(WifiProfileEntity(profile.id, profile.ssid, profile.encryptedPassword))
        profile
    }

    suspend fun delete(id: String) = dao.deleteWithHistory(id)

    suspend fun password(id: String): String? = withContext(Dispatchers.IO) {
        val profile = dao.get(id) ?: return@withContext null
        cipher.decrypt(profile.secret)
    }

    companion object {
        /** Профили этапа 1 жили в DataStore; по решению этапа 2 они не переносятся, файл удаляется. */
        fun deleteLegacyDataStore(context: Context) {
            File(context.filesDir, "datastore/wifi_profiles.preferences_pb").delete()
        }
    }
}
