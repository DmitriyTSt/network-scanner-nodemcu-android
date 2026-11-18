package ru.dmitriyt.nodemcunetscanner.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM wifi_profile ORDER BY ssid COLLATE NOCASE")
    fun observe(): Flow<List<WifiProfileEntity>>

    @Query("SELECT * FROM wifi_profile WHERE id = :id")
    suspend fun get(id: String): WifiProfileEntity?

    /** Один профиль на SSID: повторное добавление заменяет пароль (конфликт по уникальному ssid). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: WifiProfileEntity)

    @Query("DELETE FROM wifi_profile WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM network WHERE ssid = :ssid")
    suspend fun deleteNetworks(ssid: String)

    /** Профиль удаляется вместе со всей историей сетей с этим SSID. */
    @Transaction
    suspend fun deleteWithHistory(id: String) {
        val profile = get(id) ?: return
        deleteNetworks(profile.ssid)
        delete(id)
    }
}

@Dao
interface HistoryDao {
    // ---- сети ----

    @Query("SELECT * FROM network WHERE ssid = :ssid AND subnet = :subnet")
    suspend fun findNetwork(ssid: String, subnet: String): NetworkEntity?

    @Insert
    suspend fun insertNetwork(network: NetworkEntity): Long

    @Transaction
    suspend fun ensureNetwork(ssid: String, subnet: String): Long =
        findNetwork(ssid, subnet)?.id ?: insertNetwork(NetworkEntity(ssid = ssid, subnet = subnet))

    @Query("SELECT * FROM network WHERE id = :id")
    fun observeNetwork(id: Long): Flow<NetworkEntity?>

    @Query(
        """
        SELECT n.id AS id, n.ssid AS ssid, n.subnet AS subnet,
               (SELECT COUNT(*) FROM device d WHERE d.networkId = n.id) AS deviceCount,
               s.startedAt AS lastScanAt, s.status AS lastScanStatus
        FROM network n
        JOIN scan s ON s.id = (
            SELECT s2.id FROM scan s2 WHERE s2.networkId = n.id ORDER BY s2.startedAt DESC, s2.id DESC LIMIT 1
        )
        ORDER BY s.startedAt DESC
        """,
    )
    fun observeSummaries(): Flow<List<NetworkSummary>>

    // ---- сканы ----

    @Insert
    suspend fun insertScan(scan: ScanEntity): Long

    @Query("UPDATE scan SET status = :status, finishedAt = :at, failureCode = :code WHERE id = :id")
    suspend fun finishScan(id: Long, status: ScanRecordStatus, at: Long, code: String?)

    /** Сканы, не завершённые к старту процесса (приложение убито во время скана). */
    @Query("UPDATE scan SET status = 'FAILED', finishedAt = :at, failureCode = 'INTERRUPTED' WHERE status = 'RUNNING'")
    suspend fun failRunning(at: Long)

    @Query("SELECT * FROM scan WHERE networkId = :networkId ORDER BY startedAt DESC, id DESC LIMIT 1")
    fun observeLastScan(networkId: Long): Flow<ScanEntity?>

    @Query("SELECT COUNT(*) FROM scan WHERE networkId = :networkId")
    fun observeScanCount(networkId: Long): Flow<Int>

    // ---- устройства ----

    @Query("SELECT * FROM device WHERE networkId = :networkId")
    fun observeDevices(networkId: Long): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM device WHERE id = :id")
    fun observeDevice(id: Long): Flow<DeviceEntity?>

    @Query("SELECT * FROM device WHERE id = :id")
    suspend fun getDevice(id: Long): DeviceEntity?

    @Query("SELECT d.* FROM device d JOIN device_mac m ON m.deviceId = d.id WHERE m.networkId = :networkId AND m.mac = :mac")
    suspend fun findByMac(networkId: Long, mac: String): DeviceEntity?

    @Query("SELECT * FROM device WHERE networkId = :networkId AND mac IS NULL AND currentIp = :ip LIMIT 1")
    suspend fun findMacLessByIp(networkId: Long, ip: String): DeviceEntity?

    @Insert
    suspend fun insertDevice(device: DeviceEntity): Long

    @Update
    suspend fun updateDevice(device: DeviceEntity)

    @Query("UPDATE device SET userName = :name, userType = :type, note = :note WHERE id = :id")
    suspend fun updateUserFields(id: Long, name: String?, type: String?, note: String?)

    @Query("DELETE FROM device WHERE id = :id")
    suspend fun deleteDevice(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMac(mac: DeviceMacEntity)

    @Query("SELECT mac FROM device_mac WHERE deviceId = :deviceId ORDER BY mac")
    fun observeMacs(deviceId: Long): Flow<List<String>>

    // ---- наблюдения ----

    @Query("SELECT * FROM observation WHERE scanId = :scanId AND deviceId = :deviceId")
    suspend fun getObservation(scanId: Long, deviceId: Long): ObservationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertObservation(observation: ObservationEntity)

    @Query("SELECT deviceId FROM observation WHERE scanId = :scanId")
    fun observeFoundIds(scanId: Long): Flow<List<Long>>

    /** Устройства, хотя бы раз найденные в одном скане с [deviceId] (включая его самого). */
    @Query("SELECT DISTINCT o2.deviceId FROM observation o1 JOIN observation o2 ON o2.scanId = o1.scanId WHERE o1.deviceId = :deviceId")
    suspend fun seenTogether(deviceId: Long): List<Long>

    // ---- история IP ----

    @Query("SELECT * FROM ip_history WHERE deviceId = :deviceId ORDER BY lastSeenAt DESC, id DESC")
    fun observeIpHistory(deviceId: Long): Flow<List<IpHistoryEntity>>

    @Query("SELECT * FROM ip_history WHERE deviceId = :deviceId ORDER BY lastSeenAt DESC, id DESC LIMIT 1")
    suspend fun lastIp(deviceId: Long): IpHistoryEntity?

    @Insert
    suspend fun insertIp(entry: IpHistoryEntity)

    @Query("UPDATE ip_history SET lastSeenAt = :at WHERE id = :id")
    suspend fun touchIp(id: Long, at: Long)

    // ---- объединение ----

    @Query("UPDATE OR IGNORE observation SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveObservations(from: Long, to: Long)

    @Query("UPDATE ip_history SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveIpHistory(from: Long, to: Long)

    @Query("UPDATE device_mac SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveMacs(from: Long, to: Long)

    // ---- составные операции ----

    /**
     * Наблюдение устройства в скане: поиск по MAC (включая прежние после объединения),
     * без MAC — по IP среди устройств без MAC. Возвращает ID устройства.
     */
    @Transaction
    suspend fun recordFound(networkId: Long, scanId: Long, mac: String?, ip: String, rttMs: Double?, now: Long): Long {
        val existing = if (mac != null) findByMac(networkId, mac) else findMacLessByIp(networkId, ip)
        val deviceId: Long
        if (existing == null) {
            deviceId = insertDevice(HistoryMerger.newDevice(networkId, scanId, mac, ip, now))
            if (mac != null) insertMac(DeviceMacEntity(networkId, mac, deviceId))
            insertIp(IpHistoryEntity(deviceId = deviceId, ip = ip, firstSeenAt = now, lastSeenAt = now))
        } else {
            deviceId = existing.id
            updateDevice(HistoryMerger.seen(existing, mac, ip, now))
            val last = lastIp(deviceId)
            if (last != null && last.ip == ip) {
                touchIp(last.id, now)
            } else {
                insertIp(IpHistoryEntity(deviceId = deviceId, ip = ip, firstSeenAt = now, lastSeenAt = now))
            }
        }
        val previous = getObservation(scanId, deviceId)
        upsertObservation(
            ObservationEntity(
                scanId = scanId,
                deviceId = deviceId,
                ip = ip,
                mac = mac ?: previous?.mac,
                rttMs = rttMs ?: previous?.rttMs,
                at = previous?.at ?: now,
            ),
        )
        return deviceId
    }

    /** Объединяет две записи; возвращает ID выжившей. */
    @Transaction
    suspend fun merge(aId: Long, bId: Long): Long? {
        val a = getDevice(aId) ?: return null
        val b = getDevice(bId) ?: return null
        val (keep, gone) = HistoryMerger.merge(a, b)
        moveObservations(gone.id, keep.id)
        moveIpHistory(gone.id, keep.id)
        moveMacs(gone.id, keep.id)
        deleteDevice(gone.id)
        updateDevice(keep)
        return keep.id
    }
}
