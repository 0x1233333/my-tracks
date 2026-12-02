package app.fogtrace.core.location

import app.fogtrace.core.fog.WebMercator

data class RawFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float,
    val timestampMs: Long,
    val altitudeMeters: Double = 0.0,
    val speedMps: Float = 0f,
)

sealed interface FilterDecision {
    /** Reject fix completely (bad accuracy, out-of-order, or stationary jitter). */
    data class Reject(val reason: String) : FilterDecision

    /**
     * Accept fix.
     * - [connectFrom]: non-null when we should draw/stamp a continuous segment from the previous point.
     * - [segmentId]: incremented automatically when a jump/gap forces a segment break & re-anchor.
     */
    data class Accept(
        val fix: RawFix,
        val segmentId: Long,
        val connectFrom: RawFix?,
        val brokeSegment: Boolean,
    ) : FilterDecision
}

/**
 * Pure-Kotlin 3-stage GPS track filter:
 * 1. Accuracy gate: drop fixes with accuracy > [maxAccuracyMeters].
 * 2. Jump / teleport gate: if implied speed > [maxSpeedKmh] (e.g. 300 km/h) or time gap > [maxGapMs],
 *    break the segment and re-anchor instead of drawing a 8,000 km line across the fog!
 * 3. Stationary jitter gate: ignore tiny movements < [minMoveMeters] when stationary.
 */
class TrackFilter(
    initialSegmentId: Long = 1L,
    private val maxAccuracyMeters: Float = 100f,
    private val maxSpeedKmh: Double = 300.0,
    private val maxGapMs: Long = 5 * 60 * 1000L,
    private val minMoveMeters: Double = 4.0,
) {
    private var currentSegmentId: Long = initialSegmentId.coerceAtLeast(1L)
    private var lastAccepted: RawFix? = null

    fun process(fix: RawFix): FilterDecision {
        if (!fix.lat.isFinite() || !fix.lng.isFinite() ||
            fix.lat !in -90.0..90.0 || fix.lng !in -180.0..180.0
        ) {
            return FilterDecision.Reject("invalid_coords")
        }
        if (fix.accuracyMeters <= 0f || fix.accuracyMeters > maxAccuracyMeters) {
            return FilterDecision.Reject("low_accuracy:${fix.accuracyMeters}")
        }

        val prev = lastAccepted
        if (prev == null) {
            lastAccepted = fix
            return FilterDecision.Accept(
                fix = fix,
                segmentId = currentSegmentId,
                connectFrom = null,
                brokeSegment = false,
            )
        }

        val dtMs = fix.timestampMs - prev.timestampMs
        if (dtMs <= 0L) {
            return FilterDecision.Reject("non_monotonic_ts")
        }

        val distM = WebMercator.distanceMeters(prev.lat, prev.lng, fix.lat, fix.lng)

        // Check time gap -> break segment
        if (dtMs > maxGapMs) {
            currentSegmentId++
            lastAccepted = fix
            return FilterDecision.Accept(
                fix = fix,
                segmentId = currentSegmentId,
                connectFrom = null,
                brokeSegment = true,
            )
        }

        // Check implied speed -> jump / teleport gate (never stamp across a jump!)
        val speedKmh = (distM / (dtMs / 1000.0)) * 3.6
        if (speedKmh > maxSpeedKmh && distM > 150.0) {
            currentSegmentId++
            lastAccepted = fix
            return FilterDecision.Accept(
                fix = fix,
                segmentId = currentSegmentId,
                connectFrom = null,
                brokeSegment = true,
            )
        }

        // Stationary jitter gate
        if (distM < minMoveMeters) {
            return FilterDecision.Reject("stationary_jitter:${"%.1f".format(distM)}m")
        }

        lastAccepted = fix
        return FilterDecision.Accept(
            fix = fix,
            segmentId = currentSegmentId,
            connectFrom = prev,
            brokeSegment = false,
        )
    }

    fun resetSegment() {
        currentSegmentId++
        lastAccepted = null
    }
}
