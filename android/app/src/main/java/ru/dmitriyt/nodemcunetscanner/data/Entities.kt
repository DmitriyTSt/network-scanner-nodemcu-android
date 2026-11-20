package ru.dmitriyt.nodemcunetscanner.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Wi-Fi-профиль: SSID открыто, пароль — `base64(iv || AES-GCM)` ключом из Android Keystore. */
@Entity(tableName = "wifi_profile", indices = [Index(value = ["ssid"], unique = true)])
data class WifiProfileEntity(
    @PrimaryKey val id: String,
    val ssid: String,
    val secret: String,
)

/** Сеть для истории: SSID + подсеть (`192.168.1.0/24`). Шлюз и BSSID не учитываются. */
@Entity(tableName = "network", indices = [Index(value = ["ssid", "subnet"], unique = true)])
data class NetworkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ssid: String,
    val subnet: String,
    /** Последний известный шлюз: признак «роутер» для распознавания, не часть идентичности сети. */
    val gateway: String? = null,
)

/**
 * Устройство внутри одной сети. Пользовательские поля (`userName`, `userType`, `note`)
 * меняет только пользователь — сетевые наблюдения их не трогают.
 */
@Entity(
    tableName = "device",
    foreignKeys = [ForeignKey(NetworkEntity::class, ["id"], ["networkId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("networkId")],
)
data class DeviceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val networkId: Long,
    val currentIp: String,
    /** Последний наблюдавшийся MAC; прежние (после объединения) — в [DeviceMacEntity]. */
    val mac: String?,
    val userName: String? = null,
    val userType: String? = null,
    val note: String? = null,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    /** Скан, в котором устройство увидели впервые: основа признака «новое». */
    val firstScanId: Long,
)

/** Все MAC устройства в сети. После объединения у устройства их несколько. */
@Entity(
    tableName = "device_mac",
    primaryKeys = ["networkId", "mac"],
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class DeviceMacEntity(
    val networkId: Long,
    val mac: String,
    val deviceId: Long,
)

@Entity(
    tableName = "scan",
    foreignKeys = [ForeignKey(NetworkEntity::class, ["id"], ["networkId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("networkId")],
)
data class ScanEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val networkId: Long,
    val requestId: String,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val status: ScanRecordStatus,
    val failureCode: String? = null,
    @ColumnInfo(defaultValue = "QUICK") val mode: ScanRecordMode = ScanRecordMode.QUICK,
)

enum class ScanRecordMode { QUICK, FULL }

enum class ScanRecordStatus { RUNNING, DONE, CANCELLED, FAILED;

    /** Скан не завершился полностью: отсутствие устройства в нём ничего не доказывает. */
    val partial: Boolean get() = this == CANCELLED || this == FAILED
}

/**
 * Устройство найдено в конкретном скане с данным IP. У узла с несколькими интерфейсами
 * (провод + Wi-Fi) на один скан приходится несколько строк — по одной на IP.
 */
@Entity(
    tableName = "observation",
    primaryKeys = ["scanId", "deviceId", "ip"],
    foreignKeys = [
        ForeignKey(ScanEntity::class, ["id"], ["scanId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("deviceId")],
)
data class ObservationEntity(
    val scanId: Long,
    val deviceId: Long,
    val ip: String,
    val mac: String?,
    val rttMs: Double?,
    val at: Long,
)

/** Период, когда устройство наблюдалось с данным IP. */
@Entity(
    tableName = "ip_history",
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class IpHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val deviceId: Long,
    val ip: String,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
)

/**
 * Сетевое имя устройства из одного источника (`dns`, `mdns`, `netbios`, `upnp`, `wsd`).
 * [kind] — см. [NameKind]. Значения разных источников хранятся параллельно.
 */
@Entity(
    tableName = "device_name",
    primaryKeys = ["deviceId", "source", "value"],
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class DeviceNameEntity(
    val deviceId: Long,
    val source: String,
    val kind: String,
    val value: String,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
)

/** Сервис DNS-SD (тип, имя экземпляра, порт). */
@Entity(
    tableName = "device_service",
    primaryKeys = ["deviceId", "source", "type", "name"],
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class DeviceServiceEntity(
    val deviceId: Long,
    val source: String,
    val type: String,
    val name: String,
    val port: Int?,
    val lastSeenAt: Long,
)

/** Атрибут (производитель, модель, тип UPnP, сервер и т.п.): последнее значение на источник. */
@Entity(
    tableName = "device_attr",
    primaryKeys = ["deviceId", "source", "key"],
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class DeviceAttrEntity(
    val deviceId: Long,
    val source: String,
    val key: String,
    val value: String,
    val lastSeenAt: Long,
)

/** Строка блока «История» на главном экране. */
data class NetworkSummary(
    val id: Long,
    val ssid: String,
    val subnet: String,
    val deviceCount: Int,
    val lastScanAt: Long?,
    val lastScanStatus: ScanRecordStatus?,
    val lastScanMode: ScanRecordMode? = null,
)

/** IP устройства из наблюдений: текущие адреса узла с несколькими интерфейсами. */
data class DeviceIp(
    val deviceId: Long,
    val ip: String,
)
