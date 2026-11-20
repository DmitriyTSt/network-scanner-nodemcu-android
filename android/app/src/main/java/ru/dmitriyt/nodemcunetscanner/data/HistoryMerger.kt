package ru.dmitriyt.nodemcunetscanner.data

/**
 * Чистые правила истории (без Room): как наблюдение меняет устройство, как объединяются
 * записи и какой статус показывать относительно последнего скана.
 */
object HistoryMerger {

    fun newDevice(networkId: Long, scanId: Long, mac: String?, ip: String, now: Long) = DeviceEntity(
        networkId = networkId,
        currentIp = ip,
        mac = mac,
        firstSeenAt = now,
        lastSeenAt = now,
        firstScanId = scanId,
    )

    /** Новое сетевое наблюдение. Пользовательские поля не меняются никогда. */
    fun seen(device: DeviceEntity, mac: String?, ip: String, now: Long): DeviceEntity = device.copy(
        currentIp = ip,
        mac = mac ?: device.mac,
        lastSeenAt = maxOf(device.lastSeenAt, now),
    )

    /**
     * Продлить ли последний период [ip] в истории, а не открыть новый. Да — если этот IP уже
     * был у устройства в этом скане или в опорном прошлом скане ([inReference], см.
     * `HistoryDao.referenceScanOf`). Одновременные IP (провод + Wi-Fi) так не создают строк,
     * а настоящая смена A → B → A по-прежнему даёт три периода.
     */
    fun extendIpPeriod(ip: String, inScan: Collection<String>, inReference: Collection<String>): Boolean =
        ip in inScan || ip in inReference

    /** Показываемый IP устройства с несколькими адресами: наименьший. */
    fun minIp(ips: Collection<String>): String = ips.minWith(ipOrder)

    /** Порядок IPv4 по числовому значению; некорректные адреса — в конце. */
    val ipOrder: Comparator<String> = compareBy { ipv4ToLong(it) ?: Long.MAX_VALUE }

    /**
     * Объединение двух записей одного физического устройства (смена randomized MAC).
     * Выживает более старая (раньше впервые увидена); её пользовательские поля приоритетны,
     * пустые дополняются из второй. Текущие IP/MAC берутся у записи, увиденной позже.
     * Возвращает (выжившая запись с итоговыми полями, удаляемая запись).
     */
    fun merge(a: DeviceEntity, b: DeviceEntity): Pair<DeviceEntity, DeviceEntity> {
        require(a.networkId == b.networkId) { "devices of different networks" }
        val older = compareBy<DeviceEntity>({ it.firstSeenAt }, { it.id })
        val (keep, gone) = if (older.compare(a, b) <= 0) a to b else b to a
        val latest = if (gone.lastSeenAt > keep.lastSeenAt) gone else keep
        val merged = keep.copy(
            currentIp = latest.currentIp,
            mac = latest.mac ?: keep.mac ?: gone.mac,
            userName = keep.userName.orBlankNull() ?: gone.userName.orBlankNull(),
            userType = keep.userType ?: gone.userType,
            note = keep.note.orBlankNull() ?: gone.note.orBlankNull(),
            firstSeenAt = minOf(keep.firstSeenAt, gone.firstSeenAt),
            lastSeenAt = maxOf(keep.lastSeenAt, gone.lastSeenAt),
        )
        return merged to gone
    }

    /**
     * Что делать с записью без MAC (её завела ответившая на multicast нода раньше ARP),
     * когда пришло наблюдение того же IP с MAC в этом же скане:
     * нет устройства с этим MAC — записи присваивается MAC; есть — запись поглощается им.
     */
    enum class OrphanAction { NONE, ADOPT, ABSORB }

    fun orphanAction(byMacId: Long?, orphanId: Long?, orphanSeenInScan: Boolean): OrphanAction = when {
        orphanId == null || !orphanSeenInScan -> OrphanAction.NONE
        byMacId == null -> OrphanAction.ADOPT
        byMacId != orphanId -> OrphanAction.ABSORB
        else -> OrphanAction.NONE
    }

    /** Статус устройства относительно последнего (или идущего) скана сети. */
    enum class Presence {
        /** Найдено в последнем скане. */
        FOUND,

        /** Найдено и увидено впервые в последнем скане (кроме самого первого скана сети). */
        NEW,

        /** Скан идёт, устройство пока не найдено. */
        PENDING,

        /** Последний скан завершён полностью, устройство не ответило. */
        NOT_DETECTED,

        /** Последний скан неполный (отмена/ошибка): про отсутствие ничего сказать нельзя. */
        UNCHECKED,
    }

    fun presence(
        device: DeviceEntity,
        lastScan: ScanEntity,
        foundInLast: Boolean,
        lastScanIsFirst: Boolean,
    ): Presence = when {
        foundInLast && device.firstScanId == lastScan.id && !lastScanIsFirst -> Presence.NEW
        foundInLast -> Presence.FOUND
        lastScan.status == ScanRecordStatus.RUNNING -> Presence.PENDING
        lastScan.status.partial -> Presence.UNCHECKED
        else -> Presence.NOT_DETECTED
    }

    /**
     * Подсказка «возможно, это то же устройство»: у [device] случайный MAC и оно впервые
     * появилось в последнем скане, а другое устройство со случайным MAC и тем же IP в этом
     * скане не найдено. Только подсказка — объединяет пользователь.
     */
    fun mergeSuggestion(
        device: DeviceEntity,
        devices: List<DeviceEntity>,
        lastScanId: Long,
        foundInLast: Set<Long>,
    ): DeviceEntity? {
        if (!MacAddress.isRandom(device.mac)) return null
        if (device.firstScanId != lastScanId || device.id !in foundInLast) return null
        return devices
            .filter {
                it.id != device.id &&
                    it.id !in foundInLast &&
                    it.currentIp == device.currentIp &&
                    MacAddress.isRandom(it.mac)
            }
            .maxByOrNull { it.lastSeenAt }
    }

    /** С кем можно объединить: устройства сети, ни разу не встречавшиеся в одном скане с [device]. */
    fun mergeCandidates(device: DeviceEntity, devices: List<DeviceEntity>, seenTogether: Set<Long>): List<DeviceEntity> =
        devices.filter { it.id != device.id && it.id !in seenTogether }

    private fun String?.orBlankNull(): String? = this?.takeIf { it.isNotBlank() }
}

object MacAddress {
    /**
     * Locally administered (бит 0x02 первого октета) — так выглядят randomized MAC
     * телефонов и ноутбуков. OUI-производителя у них нет.
     */
    fun isRandom(mac: String?): Boolean {
        val first = mac?.take(2)?.toIntOrNull(16) ?: return false
        return first and 0x02 != 0
    }
}

/** Подсеть по IP и маске: `192.168.1.0/24`. Null, если адреса некорректны. */
fun subnetOf(ip: String, mask: String): String? {
    val a = ipv4ToLong(ip) ?: return null
    val m = ipv4ToLong(mask) ?: return null
    val prefix = java.lang.Long.bitCount(m)
    return longToIpv4(a and m) + "/" + prefix
}

fun ipv4ToLong(ip: String): Long? {
    val parts = ip.split('.')
    if (parts.size != 4) return null
    return parts.fold(0L) { acc, p ->
        val n = p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        (acc shl 8) or n.toLong()
    }
}

private fun longToIpv4(v: Long): String = (3 downTo 0).joinToString(".") { ((v shr (it * 8)) and 0xFF).toString() }
