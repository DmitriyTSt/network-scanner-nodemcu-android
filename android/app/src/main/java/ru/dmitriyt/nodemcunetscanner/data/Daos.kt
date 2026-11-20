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

    @Query("UPDATE network SET gateway = :gateway WHERE id = :id")
    suspend fun setGateway(id: Long, gateway: String?)

    @Query(
        """
        SELECT n.id AS id, n.ssid AS ssid, n.subnet AS subnet,
               (SELECT COUNT(*) FROM device d WHERE d.networkId = n.id) AS deviceCount,
               s.startedAt AS lastScanAt, s.status AS lastScanStatus, s.mode AS lastScanMode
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

    @Query("SELECT * FROM device WHERE networkId = :networkId AND currentIp = :ip ORDER BY lastSeenAt DESC, id DESC LIMIT 1")
    suspend fun findByIp(networkId: Long, ip: String): DeviceEntity?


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

    @Query("SELECT * FROM observation WHERE scanId = :scanId AND deviceId = :deviceId AND ip = :ip")
    suspend fun getObservation(scanId: Long, deviceId: Long, ip: String): ObservationEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM observation WHERE scanId = :scanId AND deviceId = :deviceId)")
    suspend fun isObserved(scanId: Long, deviceId: Long): Boolean

    /** IP, с которыми устройство найдено в скане (у узла с проводом и Wi-Fi их несколько). */
    @Query("SELECT ip FROM observation WHERE scanId = :scanId AND deviceId = :deviceId")
    suspend fun observedIps(scanId: Long, deviceId: Long): List<String>

    /**
     * Скан до [scanId], с которым сравнивается [ip] для истории: последний, где устройство
     * найдено с этим IP или найдено в полностью завершённом скане. Неполный скан без этого IP
     * ничего не доказывает и пропускается.
     */
    @Query(
        """
        SELECT MAX(o.scanId) FROM observation o JOIN scan s ON s.id = o.scanId
        WHERE o.deviceId = :deviceId AND o.scanId < :scanId AND (o.ip = :ip OR s.status = 'DONE')
        """,
    )
    suspend fun referenceScanOf(deviceId: Long, scanId: Long, ip: String): Long?

    /** Устройство, уже найденное в этом скане с данным IP. */
    @Query("SELECT d.* FROM device d JOIN observation o ON o.deviceId = d.id WHERE o.scanId = :scanId AND o.ip = :ip LIMIT 1")
    suspend fun findObservedByIp(scanId: Long, ip: String): DeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertObservation(observation: ObservationEntity)

    @Query("SELECT DISTINCT deviceId FROM observation WHERE scanId = :scanId")
    fun observeFoundIds(scanId: Long): Flow<List<Long>>

    /** Текущие IP устройств сети: адреса из последнего скана, в котором устройство найдено. */
    @Query(
        """
        SELECT o.deviceId AS deviceId, o.ip AS ip FROM observation o JOIN device d ON d.id = o.deviceId
        WHERE d.networkId = :networkId
          AND o.scanId = (SELECT MAX(o2.scanId) FROM observation o2 WHERE o2.deviceId = o.deviceId)
        """,
    )
    fun observeCurrentIps(networkId: Long): Flow<List<DeviceIp>>

    /** Устройства, хотя бы раз найденные в одном скане с [deviceId] (включая его самого). */
    @Query("SELECT DISTINCT o2.deviceId FROM observation o1 JOIN observation o2 ON o2.scanId = o1.scanId WHERE o1.deviceId = :deviceId")
    suspend fun seenTogether(deviceId: Long): List<Long>

    // ---- история IP ----

    @Query("SELECT * FROM ip_history WHERE deviceId = :deviceId ORDER BY lastSeenAt DESC, id DESC")
    fun observeIpHistory(deviceId: Long): Flow<List<IpHistoryEntity>>

    @Query("SELECT * FROM ip_history WHERE deviceId = :deviceId AND ip = :ip ORDER BY lastSeenAt DESC, id DESC LIMIT 1")
    suspend fun lastIpFor(deviceId: Long, ip: String): IpHistoryEntity?

    @Insert
    suspend fun insertIp(entry: IpHistoryEntity)

    @Query("UPDATE ip_history SET lastSeenAt = :at WHERE id = :id")
    suspend fun touchIp(id: Long, at: Long)

    // ---- имена, сервисы, атрибуты ----

    @Query("SELECT n.* FROM device_name n JOIN device d ON d.id = n.deviceId WHERE d.networkId = :networkId")
    fun observeNames(networkId: Long): Flow<List<DeviceNameEntity>>

    @Query("SELECT s.* FROM device_service s JOIN device d ON d.id = s.deviceId WHERE d.networkId = :networkId")
    fun observeServices(networkId: Long): Flow<List<DeviceServiceEntity>>

    @Query("SELECT a.* FROM device_attr a JOIN device d ON d.id = a.deviceId WHERE d.networkId = :networkId")
    fun observeAttrs(networkId: Long): Flow<List<DeviceAttrEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertName(name: DeviceNameEntity): Long

    @Query("UPDATE device_name SET lastSeenAt = :at, kind = :kind WHERE deviceId = :deviceId AND source = :source AND value = :value")
    suspend fun touchName(deviceId: Long, source: String, value: String, kind: String, at: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertService(service: DeviceServiceEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertService(service: DeviceServiceEntity): Long

    @Query("UPDATE device_service SET lastSeenAt = :at WHERE deviceId = :deviceId AND source = :source AND type = :type AND name = :name")
    suspend fun touchService(deviceId: Long, source: String, type: String, name: String, at: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAttr(attr: DeviceAttrEntity)

    // ---- порты ----

    @Query("SELECT * FROM device_port WHERE deviceId = :deviceId ORDER BY port")
    fun observePorts(deviceId: Long): Flow<List<DevicePortEntity>>

    @Query("SELECT p.* FROM device_port p JOIN device d ON d.id = p.deviceId WHERE d.networkId = :networkId")
    fun observeNetworkPorts(networkId: Long): Flow<List<DevicePortEntity>>

    @Query("SELECT * FROM device_port WHERE deviceId = :deviceId")
    suspend fun ports(deviceId: Long): List<DevicePortEntity>

    @Query("SELECT * FROM device_port WHERE deviceId = :deviceId AND port = :port")
    suspend fun port(deviceId: Long, port: Int): DevicePortEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPort(port: DevicePortEntity)

    @Query("DELETE FROM device_port WHERE deviceId = :deviceId AND port IN (:ports)")
    suspend fun deletePorts(deviceId: Long, ports: List<Int>)

    @Insert
    suspend fun insertPortScan(scan: PortScanEntity): Long

    @Query(
        "UPDATE port_scan SET status = :status, finishedAt = :at, checked = :checked, openCount = :open, " +
            "closedCount = :closed, timeouts = :timeouts, errors = :errors, failureCode = :code WHERE id = :id",
    )
    suspend fun finishPortScan(
        id: Long,
        status: ScanRecordStatus,
        at: Long,
        checked: Int?,
        open: Int?,
        closed: Int?,
        timeouts: Int?,
        errors: Int?,
        code: String?,
    )

    @Query("UPDATE port_scan SET status = 'FAILED', finishedAt = :at, failureCode = 'INTERRUPTED' WHERE status = 'RUNNING'")
    suspend fun failRunningPortScans(at: Long)

    @Query("SELECT * FROM port_scan WHERE deviceId = :deviceId ORDER BY startedAt DESC, id DESC LIMIT 1")
    fun observeLastPortScan(deviceId: Long): Flow<PortScanEntity?>

    /** Открытый порт из скана: строка создаётся или обновляется время. */
    @Transaction
    suspend fun recordOpenPort(deviceId: Long, port: Int, guess: String?, now: Long) {
        val row = port(deviceId, port)
        upsertPort(
            row?.copy(serviceGuess = guess ?: row.serviceGuess, lastSeenAt = now)
                ?: DevicePortEntity(deviceId, port, guess, now, now),
        )
    }

    @Transaction
    suspend fun recordPortDetails(deviceId: Long, port: Int, details: PortDetails, now: Long) {
        val row = port(deviceId, port) ?: DevicePortEntity(deviceId, port, null, now, now)
        upsertPort(row.withDetails(details).copy(lastSeenAt = now))
    }

    // ---- объединение ----

    @Query("UPDATE OR IGNORE observation SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveObservations(from: Long, to: Long)

    @Query("UPDATE ip_history SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveIpHistory(from: Long, to: Long)

    @Query("UPDATE device_mac SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveMacs(from: Long, to: Long)

    // Совпавшие строки остаются у удаляемой записи и уходят каскадом.
    @Query("UPDATE OR IGNORE device_name SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveNames(from: Long, to: Long)

    @Query("UPDATE OR IGNORE device_service SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveServices(from: Long, to: Long)

    // У выжившей записи атрибут с тем же источником и ключом не перезаписывается.
    @Query("UPDATE OR IGNORE device_attr SET deviceId = :to WHERE deviceId = :from")
    suspend fun moveAttrs(from: Long, to: Long)

    @Query("UPDATE OR IGNORE device_port SET deviceId = :to WHERE deviceId = :from")
    suspend fun movePorts(from: Long, to: Long)

    @Query("UPDATE port_scan SET deviceId = :to WHERE deviceId = :from")
    suspend fun movePortScans(from: Long, to: Long)

    private suspend fun moveAll(from: Long, to: Long) {
        movePorts(from, to)
        movePortScans(from, to)
        moveObservations(from, to)
        moveIpHistory(from, to)
        moveMacs(from, to)
        moveNames(from, to)
        moveServices(from, to)
        moveAttrs(from, to)
    }

    // ---- составные операции ----

    /**
     * Наблюдение устройства в скане: поиск по MAC (включая прежние после объединения),
     * без MAC — по IP среди устройств без MAC. Возвращает ID устройства.
     */
    @Transaction
    suspend fun recordFound(networkId: Long, scanId: Long, mac: String?, ip: String, rttMs: Double?, now: Long): Long {
        var existing: DeviceEntity?
        if (mac != null) {
            existing = findByMac(networkId, mac)
            // Запись без MAC с этим IP, заведённая в этом же скане по ответу на multicast раньше ARP.
            val orphan = findMacLessByIp(networkId, ip)
            val seen = orphan != null && isObserved(scanId, orphan.id)
            when (HistoryMerger.orphanAction(existing?.id, orphan?.id, seen)) {
                HistoryMerger.OrphanAction.ADOPT -> {
                    existing = orphan
                    insertMac(DeviceMacEntity(networkId, mac, orphan!!.id))
                }
                HistoryMerger.OrphanAction.ABSORB -> {
                    moveAll(orphan!!.id, existing!!.id)
                    deleteDevice(orphan.id)
                }
                HistoryMerger.OrphanAction.NONE -> Unit
            }
        } else {
            // Без MAC (имя пришло раньше ARP): сначала устройство без MAC, затем найденное с этим IP
            // в этом скане (второй IP узла не равен currentIp), затем любое с этим IP.
            existing = findMacLessByIp(networkId, ip) ?: findObservedByIp(scanId, ip) ?: findByIp(networkId, ip)
        }
        val deviceId: Long
        if (existing == null) {
            deviceId = insertDevice(HistoryMerger.newDevice(networkId, scanId, mac, ip, now))
            if (mac != null) insertMac(DeviceMacEntity(networkId, mac, deviceId))
            insertIp(IpHistoryEntity(deviceId = deviceId, ip = ip, firstSeenAt = now, lastSeenAt = now))
        } else {
            deviceId = existing.id
            val inScan = observedIps(scanId, deviceId)
            // Несколько IP в одном скане (провод + Wi-Fi): показывается меньший.
            val shownIp = HistoryMerger.minIp(inScan + ip)
            updateDevice(HistoryMerger.seen(existing, mac, shownIp, now))
            val inReference = referenceScanOf(deviceId, scanId, ip)?.let { observedIps(it, deviceId) }.orEmpty()
            val row = lastIpFor(deviceId, ip)
            if (row != null && HistoryMerger.extendIpPeriod(ip, inScan, inReference)) {
                touchIp(row.id, now)
            } else {
                insertIp(IpHistoryEntity(deviceId = deviceId, ip = ip, firstSeenAt = now, lastSeenAt = now))
            }
        }
        val previous = getObservation(scanId, deviceId, ip)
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
        moveAll(gone.id, keep.id)
        deleteDevice(gone.id)
        updateDevice(keep)
        return keep.id
    }

    /** Имена, сервисы и атрибуты из одного `device_info`; устройство отмечается найденным в скане. */
    @Transaction
    suspend fun recordInfo(networkId: Long, scanId: Long, mac: String?, ip: String, source: String, e: Enrichment, now: Long): Long {
        val deviceId = recordFound(networkId, scanId, mac, ip, null, now)
        e.names.forEach { n ->
            val row = DeviceNameEntity(deviceId, source, n.kind, n.value, now, now)
            if (insertName(row) == -1L) touchName(deviceId, source, n.value, n.kind, now)
        }
        e.services.forEach { s ->
            val row = DeviceServiceEntity(deviceId, source, s.type, s.name, s.port, now)
            // Без порта (только PTR) известный порт не затирается.
            if (s.port != null) upsertService(row) else if (insertService(row) == -1L) touchService(deviceId, source, s.type, s.name, now)
        }
        e.attrs.forEach { a -> upsertAttr(DeviceAttrEntity(deviceId, source, a.key, a.value, now)) }
        return deviceId
    }
}
