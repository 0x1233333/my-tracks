package app.fogtrace.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(point: TrackPointEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(points: List<TrackPointEntity>)

    @Query("SELECT * FROM track_points ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 2000): Flow<List<TrackPointEntity>>

    @Query("SELECT * FROM track_points WHERE timestampMs BETWEEN :startMs AND :endMs ORDER BY timestampMs ASC")
    suspend fun getInRange(startMs: Long, endMs: Long): List<TrackPointEntity>

    @Query("SELECT COUNT(*) FROM track_points")
    fun observeCount(): Flow<Long>

    @Query("SELECT MAX(segmentId) FROM track_points")
    suspend fun maxSegmentId(): Long?
}
