package app.fogtrace.core.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackFilterTest {

    @Test
    fun rejectsLowAccuracyFix() {
        val filter = TrackFilter(maxAccuracyMeters = 50f)
        val decision = filter.process(RawFix(31.23, 121.47, accuracyMeters = 120f, timestampMs = 1000L))
        assertTrue(decision is FilterDecision.Reject)
    }

    @Test
    fun breaksSegmentOn8000KmTeleportJump() {
        val filter = TrackFilter(initialSegmentId = 1L, maxSpeedKmh = 300.0)
        // Point 1: Shanghai
        val d1 = filter.process(RawFix(31.2304, 121.4737, 10f, 10_000L)) as FilterDecision.Accept
        assertEquals(1L, d1.segmentId)
        assertNull(d1.connectFrom)

        // Point 2: 5 seconds later, teleports to London (~9200 km away)
        val d2 = filter.process(RawFix(51.5074, -0.1278, 10f, 15_000L)) as FilterDecision.Accept
        assertTrue(d2.brokeSegment)
        assertEquals(2L, d2.segmentId)
        assertNull(d2.connectFrom) // Must NOT connect across the jump!
    }

    @Test
    fun connectsNormalWalkingPoints() {
        val filter = TrackFilter(initialSegmentId = 1L)
        val d1 = filter.process(RawFix(31.2300, 121.4700, 8f, 10_000L)) as FilterDecision.Accept
        assertEquals(1L, d1.segmentId)

        // ~11 meters north after 8 seconds (~5 km/h walking)
        val d2 = filter.process(RawFix(31.2301, 121.4700, 8f, 18_000L)) as FilterDecision.Accept
        assertFalse(d2.brokeSegment)
        assertEquals(1L, d2.segmentId)
        assertNotNull(d2.connectFrom)
    }

    @Test
    fun rejectsStationaryJitter() {
        val filter = TrackFilter(minMoveMeters = 4.0)
        filter.process(RawFix(31.230000, 121.470000, 8f, 10_000L))
        // ~1.1 meters drift
        val d2 = filter.process(RawFix(31.230010, 121.470000, 8f, 15_000L))
        assertTrue(d2 is FilterDecision.Reject)
    }
}
