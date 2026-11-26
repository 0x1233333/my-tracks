package app.fogtrace.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [TrackPointEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class FogTraceDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao

    companion object {
        @Volatile
        private var instance: FogTraceDatabase? = null

        fun get(context: Context): FogTraceDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FogTraceDatabase::class.java,
                    "fogtrace.db",
                ).build().also { instance = it }
            }
    }
}
