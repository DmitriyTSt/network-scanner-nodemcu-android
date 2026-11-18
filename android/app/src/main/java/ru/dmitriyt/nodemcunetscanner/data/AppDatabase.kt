package ru.dmitriyt.nodemcunetscanner.data

import android.content.Context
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
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun history(): HistoryDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "scanner.db").build()
    }
}
