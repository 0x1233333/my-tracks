package app.fogtrace.core.fog

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.floor

/**
 * Verifies fog tile rendering across ALL zoom levels z = 0..22:
 * - Zero exceptions (including z >= 21 overzoom)
 * - Stamped point at Shanghai (31.2304, 121.4737) clears pixels in the exact containing tile at EVERY zoom level!
 */
class FogZoomCoverageTest {

    @Test
    fun stampedPointClearsFogAtEveryZoomLevelFrom0To22() {
        val engine = FogEngine(File("/tmp/fogtrace-test-unused"))
        val lat = 31.2304
        val lng = 121.4737
        val added = engine.stampPoint(lat, lng, radiusMeters = 50.0)
        assertTrue("Expected cells stamped", added > 0)

        val normX = WebMercator.lngToNormX(lng)
        val normY = WebMercator.latToNormY(lat)
        val fogArgb = FogEngine.DEFAULT_FOG_ARGB

        for (z in 0..22) {
            val scale = 1L shl z
            val x = floor(normX * scale).toInt()
            val y = floor(normY * scale).toInt()

            val pixels = if (z < WebMercator.BASE_ZOOM) {
                val shift = WebMercator.BASE_ZOOM - z
                engine.renderLowZoomPixels(x shl shift, y shl shift, 1 shl shift, fogArgb)
            } else {
                val shift = z - WebMercator.BASE_ZOOM
                val tx = x ushr shift
                val ty = y ushr shift
                val tile = FogTile(tx, ty) // check via engine's actual tile
                // Use reflection-free check: verify via stampPoint's tile
                val key = WebMercator.tileKey(tx, ty)
                assertTrue("Expected z9 tile present at z=$z", key in engine.allTileKeys())
                // Render directly through engine's internal high-zoom pixel renderer
                val field = FogEngine::class.java.getDeclaredField("tiles").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val map = field.get(engine) as Map<Long, FogTile>
                engine.renderHighZoomPixels(map.getValue(key), shift, x, y, fogArgb)
            }

            val clearedCount = pixels.count { it == 0 }
            assertTrue("Expected cleared pixels at z=$z (tile $x,$y), got 0", clearedCount > 0)
        }
    }
}
