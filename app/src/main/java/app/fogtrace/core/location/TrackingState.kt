package app.fogtrace.core.location

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TrackingSnapshot(
    val isRecording: Boolean = false,
    val lastLat: Double? = null,
    val lastLng: Double? = null,
    val lastAccuracyMeters: Float? = null,
    val acceptedCount: Long = 0L,
    val rejectedCount: Long = 0L,
    val lastStatusText: String = "未开始记录",
)

object TrackingBus {
    private val _state = MutableStateFlow(TrackingSnapshot())
    val state: StateFlow<TrackingSnapshot> = _state.asStateFlow()

    fun update(transform: (TrackingSnapshot) -> TrackingSnapshot) {
        _state.value = transform(_state.value)
    }
}
