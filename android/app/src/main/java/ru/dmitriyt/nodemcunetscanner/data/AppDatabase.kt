package ru.dmitriyt.nodemcunetscanner.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        WifiProfileEntity::class,
        NetworkEntity::class,
        DeviceEntity::class,
        DeviceMacEntity::class,
        ScanEntity::class,
        ObservationEntity::class,
        IpHistoryEntity::class,
        DeviceNameEntity::class,
        DeviceServiceEntity::class,
        DeviceAttrEntity::class,
    ],
    version = 2,
    exportSchema = true,
    // v2 (этап 3): имена, сервисы, атрибуты устройств; режим скана; шлюз сети.
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun history(): HistoryDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "scanner.db").build()
    }
}
