package app.fogtrace.core.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "track_points",
    indices = [Index(value = ["timestampMs"]), Index(value = ["segmentId"])],
)
data class TrackPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val segmentId: Long,
    val timestampMs: Long,
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float,
    val altitudeMeters: Double = 0.0,
    val speedMps: Float = 0f,
)
