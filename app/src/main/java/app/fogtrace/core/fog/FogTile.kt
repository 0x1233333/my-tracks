package app.fogtrace.core.fog

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Sparse 4096 x 4096 bitmask for a single z=9 tile.
 * Divided into 64 x 64 blocks; each block is 64 x 64 bits = 64 Longs (512 bytes).
 * Unexplored blocks are null, keeping memory tiny.
 */
class FogTile(val tx: Int, val ty: Int) {
    private val blocks = arrayOfNulls<LongArray>(BLOCK_COUNT)

    @Volatile
    var exploredCells: Int = 0
        private set

    @Volatile
    var dirty: Boolean = false

    @Synchronized
    fun setCell(localX: Int, localY: Int): Boolean {
        if (localX !in 0 until WebMercator.CELLS_PER_TILE ||
            localY !in 0 until WebMercator.CELLS_PER_TILE
        ) return false

        val bx = localX ushr 6
        val by = localY ushr 6
        val bIdx = (by shl 6) or bx
        val block = blocks[bIdx] ?: LongArray(64).also { blocks[bIdx] = it }

        val cx = localX and 63
        val cy = localY and 63
        val mask = 1L shl cx
        val prev = block[cy]
        if ((prev and mask) != 0L) return false

        block[cy] = prev or mask
        exploredCells++
        dirty = true
        return true
    }

    @Synchronized
    fun isCellExplored(localX: Int, localY: Int): Boolean {
        val bx = localX ushr 6
        val by = localY ushr 6
        val block = blocks[(by shl 6) or bx] ?: return false
        val cx = localX and 63
        val cy = localY and 63
        return (block[cy] and (1L shl cx)) != 0L
    }

    /** Fast check: does the block at (bx, by) have ANY explored bit? */
    @Synchronized
    fun hasAnyInBlock(bx: Int, by: Int): Boolean = blocks[(by shl 6) or bx] != null

    /**
     * Fast check: does the sub-rect [x0, x1) x [y0, y1) in local tile coords have any explored cell?
     * Used for downsampling at low zoom levels.
     */
    @Synchronized
    fun hasAnyInRect(x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
        val bx0 = (x0.coerceAtLeast(0)) ushr 6
        val by0 = (y0.coerceAtLeast(0)) ushr 6
        val bx1 = ((x1 - 1).coerceAtMost(4095)) ushr 6
        val by1 = ((y1 - 1).coerceAtMost(4095)) ushr 6
        for (by in by0..by1) {
            val rowOff = by shl 6
            for (bx in bx0..bx1) {
                val block = blocks[rowOff or bx] ?: continue
                val lx0 = (x0 - (bx shl 6)).coerceAtLeast(0)
                val lx1 = (x1 - (bx shl 6)).coerceAtMost(64)
                val ly0 = (y0 - (by shl 6)).coerceAtLeast(0)
                val ly1 = (y1 - (by shl 6)).coerceAtMost(64)
                val colMask = rangeMask(lx0, lx1)
                for (ly in ly0 until ly1) {
                    if ((block[ly] and colMask) != 0L) return true
                }
            }
        }
        return false
    }

    /** Write compact binary format (FTG1). */
    @Synchronized
    fun writeTo(out: OutputStream) {
        val dos = DataOutputStream(out)
        dos.writeInt(MAGIC)
        dos.writeShort(tx)
        dos.writeShort(ty)
        var active = 0
        for (b in blocks) if (b != null) active++
        dos.writeShort(active)
        for (i in 0 until BLOCK_COUNT) {
            val b = blocks[i] ?: continue
            dos.writeShort(i)
            for (row in 0 until 64) {
                dos.writeLong(b[row])
            }
        }
        dos.flush()
        dirty = false
    }

    companion object {
        const val BLOCK_COUNT = 64 * 64 // 4096
        private const val MAGIC = 0x46544731 // "FTG1"

        private fun rangeMask(startBit: Int, endBitExclusive: Int): Long {
            val count = endBitExclusive - startBit
            if (count <= 0) return 0L
            if (count >= 64) return -1L
            return ((1L shl count) - 1L) shl startBit
        }

        fun readFrom(input: InputStream): FogTile? {
            val dis = DataInputStream(input)
            if (dis.readInt() != MAGIC) return null
            val tx = dis.readUnsignedShort()
            val ty = dis.readUnsignedShort()
            val active = dis.readUnsignedShort()
            val tile = FogTile(tx, ty)
            var count = 0
            repeat(active) {
                val idx = dis.readUnsignedShort()
                val arr = LongArray(64)
                for (r in 0 until 64) {
                    val v = dis.readLong()
                    arr[r] = v
                    count += java.lang.Long.bitCount(v)
                }
                if (idx in 0 until BLOCK_COUNT) {
                    tile.blocks[idx] = arr
                }
            }
            tile.exploredCells = count
            tile.dirty = false
            return tile
        }
    }
}
