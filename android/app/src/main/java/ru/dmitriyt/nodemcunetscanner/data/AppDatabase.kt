package ru.dmitriyt.nodemcunetscanner.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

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
        DevicePortEntity::class,
        PortScanEntity::class,
    ],
    version = 4,
    exportSchema = true,
    autoMigrations = [
        // v2 (этап 3): имена, сервисы, атрибуты устройств; режим скана; шлюз сети.
        AutoMigration(from = 1, to = 2),
        // v3: несколько IP устройства в одном скане (PK наблюдения с IP).
        AutoMigration(from = 2, to = 3, spec = AppDatabase.V2to3::class),
        // v4 (этап 4): открытые порты и сканы портов.
        AutoMigration(from = 3, to = 4),
    ],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun history(): HistoryDao

    /**
     * История IP до v3 писалась как лог «последний IP ≠ новый → новая строка», и узел с двумя
     * интерфейсами накопил в ней чередование адресов. Она очищается и дальше пишется заново.
     */
    class V2to3 : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("DELETE FROM ip_history")
        }
    }

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "scanner.db").build()
    }
}
