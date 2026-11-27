package app.fogtrace.core.fog

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Thread-safe fog state engine:
 * - Stamps GPS points & segments into z=9 sparse [FogTile]s
 * - Renders any MapLibre slippy tile (z, x, y) into a 256x256 ARGB PNG
 * - Computes latitude-weighted explored area in km²
 * - Persists tiles to disk
 */
class FogEngine(private val storageDir: File) {
    private val tiles = ConcurrentHashMap<Long, FogTile>()
    private val versionCounter = AtomicLong(1L)

    private val _version = MutableStateFlow(1L)
    val version: StateFlow<Long> = _version.asStateFlow()

    @Volatile
    var fogColorArgb: Int = DEFAULT_FOG_ARGB

    fun setFogAlpha(alphaFraction: Float) {
        val a = (alphaFraction * 255f).roundToInt().coerceIn(40, 245)
        val newColor = (a shl 24) or (fogColorArgb and 0x00FFFFFF)
        if (newColor != fogColorArgb) {
            fogColorArgb = newColor
            bumpVersion()
        }
    }

    private var cachedSolidFogArgb: Int = 0
    private var cachedSolidFogPng: ByteArray? = null

    fun tileCount(): Int = tiles.size

    fun allTileKeys(): List<Long> = tiles.keys.toList()

    /**
     * Merge a decoded legacy FoW / FGB1 tile (8192x8192 cells per z9 tile) into FogEngine (4096x4096).
     * Returns number of newly explored cells added.
     */
    fun mergeLegacyTile(legacy: app.fogtrace.core.fog.legacy.TileBits): Int {
        val tx = legacy.tileId % WebMercator.TILES_PER_AXIS
        val ty = legacy.tileId / WebMercator.TILES_PER_AXIS
        if (tx !in 0 until WebMercator.TILES_PER_AXIS || ty !in 0 until WebMercator.TILES_PER_AXIS) {
            return 0
        }
        val tile = tiles.computeIfAbsent(WebMercator.tileKey(tx, ty)) { FogTile(tx, ty) }
        var added = 0
        for ((blockIdx, block) in legacy.blocks) {
            val bx = blockIdx % 128
            val by = blockIdx / 128
            val baseX = bx * 64
            val baseY = by * 64
            val bmp = block.bitmap
            for (py in 0 until 64) {
                val rowOff = py * 8
                val localY = (baseY + py) ushr 1
                for (byteCol in 0 until 8) {
                    val b = bmp[rowOff + byteCol].toInt() and 0xFF
                    if (b == 0) continue
                    val pxBase = byteCol * 8
                    for (bit in 0 until 8) {
                        if ((b and (1 shl (7 - bit))) != 0) {
                            val localX = (baseX + pxBase + bit) ushr 1
                            if (tile.setCell(localX, localY)) added++
                        }
                    }
                }
            }
        }
        if (added > 0) bumpVersion()
        return added
    }

    fun totalExploredCells(): Long = tiles.values.sumOf { it.exploredCells.toLong() }

    /** Latitude-weighted explored area in km² (accurate, not naive cells * 64). */
    fun exploredAreaKm2(): Double {
        var areaM2 = 0.0
        for (tile in tiles.values) {
            val cells = tile.exploredCells
            if (cells == 0) continue
            val centerNormY = (tile.ty + 0.5) / WebMercator.TILES_PER_AXIS
            val lat = WebMercator.normYToLat(centerNormY)
            val m = WebMercator.metersPerCell(lat)
            areaM2 += cells * m * m
        }
        return areaM2 / 1_000_000.0
    }

    /** Stamp a single GPS point with the given brush radius in meters. */
    fun stampPoint(lat: Double, lng: Double, radiusMeters: Double = DEFAULT_BRUSH_METERS): Int {
        val cx = WebMercator.lngToGlobalCellX(lng)
        val cy = WebMercator.latToGlobalCellY(lat)
        val mPerCell = WebMercator.metersPerCell(lat)
        val rCells = max(1, (radiusMeters / mPerCell).roundToInt())
        val added = stampDisk(cx, cy, rCells)
        if (added > 0) bumpVersion()
        return added
    }

    /** Stamp a continuous capsule between two GPS points. */
    fun stampSegment(
        lat1: Double, lng1: Double,
        lat2: Double, lng2: Double,
        radiusMeters: Double = DEFAULT_BRUSH_METERS,
    ): Int {
        val x1 = WebMercator.lngToGlobalCellX(lng1)
        val y1 = WebMercator.latToGlobalCellY(lat1)
        val x2 = WebMercator.lngToGlobalCellX(lng2)
        val y2 = WebMercator.latToGlobalCellY(lat2)
        val mPerCell = WebMercator.metersPerCell((lat1 + lat2) * 0.5)
        val rCells = max(1, (radiusMeters / mPerCell).roundToInt())

        val dx = x2 - x1
        val dy = y2 - y1
        val distCells = kotlin.math.hypot(dx.toDouble(), dy.toDouble())
        val step = max(1.0, rCells * 0.5)
        val steps = max(1, ceil(distCells / step).toInt())

        var added = 0
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val cx = (x1 + dx * t).roundToInt()
            val cy = (y1 + dy * t).roundToInt()
            added += stampDisk(cx, cy, rCells)
        }
        if (added > 0) bumpVersion()
        return added
    }

    private fun stampDisk(cx: Int, cy: Int, r: Int): Int {
        val r2 = r * r
        var added = 0
        val minY = (cy - r).coerceAtLeast(0)
        val maxY = (cy + r).coerceAtMost(WebMercator.GLOBAL_CELLS - 1)
        val minX = (cx - r).coerceAtLeast(0)
        val maxX = (cx + r).coerceAtMost(WebMercator.GLOBAL_CELLS - 1)

        for (gy in minY..maxY) {
            val dy = gy - cy
            val ty = gy ushr 12
            val ly = gy and 4095
            for (gx in minX..maxX) {
                val dx = gx - cx
                if (dx * dx + dy * dy > r2) continue
                val tx = gx ushr 12
                val lx = gx and 4095
                val key = WebMercator.tileKey(tx, ty)
                val tile = tiles.computeIfAbsent(key) { FogTile(tx, ty) }
                if (tile.setCell(lx, ly)) added++
            }
        }
        return added
    }

    /**
     * Render any MapLibre slippy tile (z, x, y) into a 256x256 ARGB PNG.
     * Unexplored tiles return a cached solid-fog PNG in O(1).
     */
    fun renderTilePng(z: Int, x: Int, y: Int): ByteArray {
        val fogArgb = fogColorArgb
        val maxCoord = 1 shl z
        if (z < 0 || x < 0 || y < 0 || x >= maxCoord || y >= maxCoord) {
            return solidFogPng(fogArgb)
        }

        if (z >= WebMercator.BASE_ZOOM) {
            val shift = z - WebMercator.BASE_ZOOM
            val tx = x ushr shift
            val ty = y ushr shift
            val tile = tiles[WebMercator.tileKey(tx, ty)] ?: return solidFogPng(fogArgb)
            return renderHighZoomTile(tile, shift, x, y, fogArgb)
        } else {
            val shift = WebMercator.BASE_ZOOM - z
            val tx0 = x shl shift
            val ty0 = y shl shift
            val span = 1 shl shift
            // Quick check: do any explored z9 tiles fall in this (z, x, y)?
            var any = false
            for (key in tiles.keys) {
                val tx = WebMercator.tileX(key)
                val ty = WebMercator.tileY(key)
                if (tx in tx0 until (tx0 + span) && ty in ty0 until (ty0 + span)) {
                    any = true
                    break
                }
            }
            if (!any) return solidFogPng(fogArgb)
            return renderLowZoomTile(tx0, ty0, span, fogArgb)
        }
    }

    private fun renderHighZoomTile(
        tile: FogTile,
        shift: Int,
        x: Int,
        y: Int,
        fogArgb: Int,
    ): ByteArray {
        val pixels = renderHighZoomPixels(tile, shift, x, y, fogArgb)
        return encodePng(pixels)
    }

    internal fun renderHighZoomPixels(
        tile: FogTile,
        shift: Int,
        x: Int,
        y: Int,
        fogArgb: Int,
    ): IntArray {
        val pixels = IntArray(TILE_PX * TILE_PX)
        if (shift >= 12) {
            // Deeper than 1 global cell per tile (z >= 21): entire tile maps to a single cell
            val extra = shift - 12
            val cx = ((x ushr extra) and 4095)
            val cy = ((y ushr extra) and 4095)
            val color = if (tile.isCellExplored(cx, cy)) 0 else fogArgb
            pixels.fill(color)
            return pixels
        }

        val subX = x and ((1 shl shift) - 1)
        val subY = y and ((1 shl shift) - 1)
        val cellSpan = WebMercator.CELLS_PER_TILE ushr shift
        val startX = subX * cellSpan
        val startY = subY * cellSpan

        if (cellSpan >= TILE_PX) {
            val step = cellSpan / TILE_PX
            for (py in 0 until TILE_PX) {
                val cy0 = startY + py * step
                val rowOff = py * TILE_PX
                for (px in 0 until TILE_PX) {
                    val cx0 = startX + px * step
                    val explored = if (step == 1) {
                        tile.isCellExplored(cx0, cy0)
                    } else {
                        tile.hasAnyInRect(cx0, cy0, cx0 + step, cy0 + step)
                    }
                    pixels[rowOff + px] = if (explored) 0 else fogArgb
                }
            }
        } else {
            // Zoomed in deeper than 1 cell per pixel (z = 14..20)
            val pxPerCell = TILE_PX.toDouble() / cellSpan
            for (py in 0 until TILE_PX) {
                val cy = (startY + (py / pxPerCell).toInt()).coerceAtMost(4095)
                val rowOff = py * TILE_PX
                for (px in 0 until TILE_PX) {
                    val cx = (startX + (px / pxPerCell).toInt()).coerceAtMost(4095)
                    pixels[rowOff + px] = if (tile.isCellExplored(cx, cy)) 0 else fogArgb
                }
            }
        }
        return pixels
    }

    private fun renderLowZoomTile(tx0: Int, ty0: Int, span: Int, fogArgb: Int): ByteArray =
        encodePng(renderLowZoomPixels(tx0, ty0, span, fogArgb))

    internal fun renderLowZoomPixels(tx0: Int, ty0: Int, span: Int, fogArgb: Int): IntArray {
        val pixels = IntArray(TILE_PX * TILE_PX) { fogArgb }
        val totalCells = span.toLong() * WebMercator.CELLS_PER_TILE
        val cellsPerPx = totalCells.toDouble() / TILE_PX

        for ((key, tile) in tiles) {
            val tx = WebMercator.tileX(key)
            val ty = WebMercator.tileY(key)
            if (tx !in tx0 until (tx0 + span) || ty !in ty0 until (ty0 + span)) continue

            val tileBasePxX = ((tx - tx0).toDouble() * TILE_PX / span).toInt().coerceIn(0, TILE_PX - 1)
            val tileEndPxX = (((tx - tx0 + 1).toDouble() * TILE_PX / span).toInt()).coerceIn(tileBasePxX + 1, TILE_PX)
            val tileBasePxY = ((ty - ty0).toDouble() * TILE_PX / span).toInt().coerceIn(0, TILE_PX - 1)
            val tileEndPxY = (((ty - ty0 + 1).toDouble() * TILE_PX / span).toInt()).coerceIn(tileBasePxY + 1, TILE_PX)

            if (tileEndPxX - tileBasePxX <= 1 && tileEndPxY - tileBasePxY <= 1) {
                // Entire z9 tile maps to 1 pixel: any explored cell clears it
                if (tile.exploredCells > 0) {
                    pixels[tileBasePxY * TILE_PX + tileBasePxX] = 0
                }
                continue
            }

            for (py in tileBasePxY until tileEndPxY) {
                val gy0 = ((py * cellsPerPx).toLong() - (ty - ty0).toLong() * WebMercator.CELLS_PER_TILE).toInt().coerceIn(0, 4095)
                val gy1 = (((py + 1) * cellsPerPx).toLong() - (ty - ty0).toLong() * WebMercator.CELLS_PER_TILE).toInt().coerceIn(gy0 + 1, 4096)
                val rowOff = py * TILE_PX
                for (px in tileBasePxX until tileEndPxX) {
                    if (pixels[rowOff + px] == 0) continue
                    val gx0 = ((px * cellsPerPx).toLong() - (tx - tx0).toLong() * WebMercator.CELLS_PER_TILE).toInt().coerceIn(0, 4095)
                    val gx1 = (((px + 1) * cellsPerPx).toLong() - (tx - tx0).toLong() * WebMercator.CELLS_PER_TILE).toInt().coerceIn(gx0 + 1, 4096)
                    if (tile.hasAnyInRect(gx0, gy0, gx1, gy1)) {
                        pixels[rowOff + px] = 0
                    }
                }
            }
        }
        return pixels
    }

    @Synchronized
    private fun solidFogPng(fogArgb: Int): ByteArray {
        if (cachedSolidFogPng != null && cachedSolidFogArgb == fogArgb) {
            return cachedSolidFogPng!!
        }
        val pixels = IntArray(TILE_PX * TILE_PX) { fogArgb }
        val bytes = encodePng(pixels)
        cachedSolidFogArgb = fogArgb
        cachedSolidFogPng = bytes
        return bytes
    }

    private fun encodePng(pixels: IntArray): ByteArray {
        val bmp = Bitmap.createBitmap(TILE_PX, TILE_PX, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, TILE_PX, 0, 0, TILE_PX, TILE_PX)
        val baos = ByteArrayOutputStream(4096)
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    fun loadFromDisk() {
        if (!storageDir.exists()) return
        storageDir.listFiles { f -> f.isFile && f.name.endsWith(".ftg") }?.forEach { file ->
            runCatching {
                BufferedInputStream(FileInputStream(file)).use { input ->
                    FogTile.readFrom(input)?.let { tile ->
                        tiles[WebMercator.tileKey(tile.tx, tile.ty)] = tile
                    }
                }
            }
        }
        bumpVersion()
    }

    fun saveDirtyToDisk() {
        if (!storageDir.exists()) storageDir.mkdirs()
        for (tile in tiles.values) {
            if (!tile.dirty) continue
            val tmp = File(storageDir, "${tile.tx}_${tile.ty}.ftg.tmp")
            val dst = File(storageDir, "${tile.tx}_${tile.ty}.ftg")
            runCatching {
                BufferedOutputStream(FileOutputStream(tmp)).use { out ->
                    tile.writeTo(out)
                }
                tmp.renameTo(dst)
            }
        }
    }

    private fun bumpVersion() {
        _version.value = versionCounter.incrementAndGet()
    }

    companion object {
        const val TILE_PX = 256
        const val DEFAULT_BRUSH_METERS = 25.0
        const val DEFAULT_FOG_ARGB = 0xC810141C.toInt() // 78% opacity deep slate fog
    }
}
