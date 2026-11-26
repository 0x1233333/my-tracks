package app.fogtrace.core.fog

import kotlin.math.*

/**
 * Exact Web Mercator (EPSG:3857) projection math.
 *
 * Tile grid matches Fog of World:
 * - World at z=9 has 512 x 512 tiles.
 * - Each z=9 tile has 64 x 64 blocks, each block has 64 x 64 cells = 4096 x 4096 cells/tile.
 * - Global grid resolution: 512 * 4096 = 2,097,152 cells per axis.
 */
object WebMercator {
    const val BASE_ZOOM = 9
    const val TILES_PER_AXIS = 1 shl BASE_ZOOM          // 512
    const val BLOCKS_PER_TILE = 64
    const val CELLS_PER_BLOCK = 64
    const val CELLS_PER_TILE = BLOCKS_PER_TILE * CELLS_PER_BLOCK // 4096
    const val GLOBAL_CELLS = TILES_PER_AXIS * CELLS_PER_TILE     // 2,097,152
    const val EARTH_RADIUS_M = 6_371_008.8
    const val EARTH_CIRCUMFERENCE_M = 2.0 * PI * 6_378_137.0
    const val MAX_LAT = 85.05112878

    fun normalizeLng(lng: Double): Double {
        var x = (lng + 180.0) % 360.0
        if (x < 0.0) x += 360.0
        return x - 180.0
    }

    fun clampLat(lat: Double): Double = lat.coerceIn(-MAX_LAT, MAX_LAT)

    /** Normalized [0, 1) X coordinate. */
    fun lngToNormX(lng: Double): Double = (normalizeLng(lng) + 180.0) / 360.0

    /** Normalized [0, 1) Y coordinate (0 = North, 1 = South). */
    fun latToNormY(lat: Double): Double {
        val rad = Math.toRadians(clampLat(lat))
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) * 0.5
    }

    fun normYToLat(normY: Double): Double {
        val n = PI * (1.0 - 2.0 * normY.coerceIn(0.0, 1.0))
        return Math.toDegrees(atan(sinh(n)))
    }

    fun lngToGlobalCellX(lng: Double): Int =
        floor(lngToNormX(lng) * GLOBAL_CELLS).toInt().coerceIn(0, GLOBAL_CELLS - 1)

    fun latToGlobalCellY(lat: Double): Int =
        floor(latToNormY(lat) * GLOBAL_CELLS).toInt().coerceIn(0, GLOBAL_CELLS - 1)

    /** Ground meters per global cell at the given latitude. */
    fun metersPerCell(lat: Double): Double {
        val cosLat = cos(Math.toRadians(clampLat(lat))).coerceAtLeast(1e-6)
        return (EARTH_CIRCUMFERENCE_M * cosLat) / GLOBAL_CELLS
    }

    /** Haversine distance in meters between two WGS-84 points. */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(normalizeLng(lng2 - lng1))
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLng / 2).pow(2)
        return 2.0 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun tileKey(tx: Int, ty: Int): Long =
        ((tx.toLong() and 0xFFFFL) shl 16) or (ty.toLong() and 0xFFFFL)

    fun tileX(key: Long): Int = ((key shr 16) and 0xFFFFL).toInt()
    fun tileY(key: Long): Int = (key and 0xFFFFL).toInt()
}
