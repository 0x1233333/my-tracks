package app.fogtrace.core.fog.legacy

import java.io.ByteArrayOutputStream

/**
 * 迹雾自己的迷雾瓦片格式 —— `.fgb`（FogTimeline Bitmap，版本 1）。
 *
 * === 为什么要自有一份格式 ===
 * 世界迷雾的格式（[FowFormat]）每一张瓦片固定 32768 字节头，即使只点亮了一格也要占
 * 这份头；而它无法表达「这一天走的是哪一块」。我们两样都需要：**小**、**带时间**。
 *
 * === 关键洞察：重复线路不会膨胀 ===
 * 迷雾语义是「访问过的格子集合」，1 格 1 bit。同一段路走 10 遍，位图**一个字节都不变**，
 * 变的是每块的 `firstVisitDay`（而且取首次访问日，重复走不覆盖）。
 * 本格式把位图按块 512 字节平铺后 zlib，把时间单独做「按块索引排序后取增量」——
 * 同一天走过的块，增量 = 0，**1 字节**。
 *
 * === 字节布局（全部小端无关，varint = LEB128 无符号）===
 * ```
 * "FGB1"                     4 B   魔数
 * version                    1 B   目前 = 1
 * --- 头（varint 串，顺序固定）---
 * tileId                     varint   = tileY*512 + tileX，自描述，不依赖文件名
 * flags                      varint   bit0 = 有时间段
 * blockCount                 varint   非空块数（0 = 空瓦片）
 * 每块（按 blockIndex 升序）：
 *   indexDelta               varint   首块 = 绝对索引；其后 = index - 前一块索引（≥1）
 *   blockFlags               varint   bit0 = 有 firstVisitDay，bit1 = 有 region
 *   region0, region1         varint   仅当 bit1；默认 (1,1) = "@@" 不落盘
 * timeCount                  varint   仅当 flags.bit0；= 带日期的块数（交叉校验）
 * --- 数据段 ---
 * bitmapLen                  varint   0 = 空瓦片；否则 zlib 后字节数
 * bitmap 载荷                zlib(blockCount × 512 B，按头里的块顺序）
 * timeLen                    varint   0 = 没有日期；否则 zlib 后字节数
 * time 载荷                  zlib(timeCount 个 zigzag varint 增量，按块索引顺序）
 * ```
 *
 * === 时间语义（重要，绝不编造）===
 * `firstVisitDay` 是「自 1970-01-01 起的天数」，取值 `0..65534`；[UNKNOWN_DAY] = `0xFFFF`
 * 表示**未知**。未知的块**不写任何字节**（没有时间时连 `time` 段都是 0 字节），
 * 解码回来仍是 [UNKNOWN_DAY] —— 语义无损，且迁移出来的旧数据不会凭空长出日期。
 *
 * === 与 FOW 的对应关系 ===
 * 块网格完全沿用 [FowFormat]：一瓦片 128×128 块，一块 64×64 格（512 B 位图，行内 MSB first，
 * px=0 在 bit7），`CELLS` = 8192，与 [TileBits] 逐字节一致 —— 所以两种格式互转只是重排容器。
 *
 * 纯 JVM：只用 `java.io` + `java.util.zip`，不 import android，可在 `testDebugUnitTest` 里跑。
 */
object FogBitmapFormat {

    /** 魔数：`"FGB1"`，与 FOW 的 zlib 头（0x78）不可能混淆。 */
    val MAGIC = byteArrayOf(0x46, 0x47, 0x42, 0x31)

    /** 当前版本。 */
    const val VERSION = 1

    /** 时间未知：**绝不编造日期**。 */
    const val UNKNOWN_DAY = 0xFFFF

    /** 合法日期上界（含）；`0xFFFF` 留给「未知」。 */
    const val MAX_DAY = 0xFFFE

    /** 日期是否已知（`0..MAX_DAY`）；`0xFFFF` = 未知。 */
    fun isValidDay(day: Int): Boolean = day in 0..MAX_DAY

    /** 一块的位图字节数（与 FOW 一致）。 */
    const val BLOCK_BITMAP_SIZE = FowFormat.BLOCK_BITMAP_SIZE          // 512

    /** 一块的边长（格），与 FOW 一致。 */
    const val BLOCK_CELLS = FowFormat.BITMAP_WIDTH                    // 64

    /** 一个瓦片每边的块数。 */
    const val TILE_BLOCKS = FowFormat.TILE_WIDTH                      // 128

    /** 一个瓦片的总块数。 */
    const val BLOCK_COUNT_MAX = TILE_BLOCKS * TILE_BLOCKS             // 16384

    /** 一个瓦片每边的格数（= [TileBits.CELLS]）。 */
    const val CELLS = FowFormat.CELLS_PER_TILE                        // 8192

    private const val HEADER_FLAG_TIMES = 0x01
    private const val BLOCK_FLAG_TIME = 0x01
    private const val BLOCK_FLAG_REGION = 0x02

    // --------------------------------------------------------------- 结果

    /**
     * 解码结果：[tile] 是位图，[days] 是 `blockIndex → firstVisitDay`
     * （**只包含已知日期的块**；查不到请用 [dayOf]，它会返回 [UNKNOWN_DAY]）。
     */
    class TimedTile(val tile: TileBits, val days: Map<Int, Int>) {
        /** 块的首次访问日；未知返回 [UNKNOWN_DAY]。 */
        fun dayOf(blockIndex: Int): Int = days[blockIndex] ?: UNKNOWN_DAY

        /** 有已知日期的块数。 */
        val timedBlockCount: Int get() = days.size
    }

    // --------------------------------------------------------------- 编码

    /**
     * 编码，并给出每块的首次访问日。
     *
     * 不传 [firstVisitDay]（或返回负数 / `0xFFFF`）= 时间未知，**一段 time 都不写**。
     */
    @JvmOverloads
    fun encode(tile: TileBits, firstVisitDay: ((Int) -> Int)? = null): ByteArray {
        // 1) 收集非空块，按 blockIndex 升序 —— 顺序决定字节，必须确定。
        val indices = ArrayList<Int>(tile.blockCount)
        for (i in tile.blocks.keys.sorted()) {
            val b = tile.blocks.getValue(i)
            // 全 0 位图不带信息（FOW 允许存在，但写自己格式时瘦掉，保证 encode 幂等）
            if (FowFormat.popcount(b.bitmap) == 0) continue
            indices.add(i)
        }

        // 2) 日期（未知 = 不落盘）。不传 lambda 就取块自带的 firstVisitDay ——
        //    这样 `encode(tile)` 天然保留 tile 里的时间，重复盖章也不会把它冲掉。
        val days = IntArray(indices.size) { UNKNOWN_DAY }
        for (k in indices.indices) {
            val i = indices[k]
            val d = if (firstVisitDay != null) firstVisitDay(i) else tile.blocks.getValue(i).firstVisitDay
            days[k] = if (isValidDay(d)) d else UNKNOWN_DAY
        }
        val hasTimes = days.any { it != UNKNOWN_DAY }

        val out = ByteArrayOutputStream(64 + indices.size * 8)
        out.write(MAGIC, 0, MAGIC.size)
        out.write(VERSION)

        // 3) 头
        writeVarint(out, tile.tileId)
        writeVarint(out, if (hasTimes) HEADER_FLAG_TIMES else 0)
        writeVarint(out, indices.size)

        var prev = 0
        for (k in indices.indices) {
            val i = indices[k]
            val b = tile.blocks.getValue(i)
            writeVarint(out, if (k == 0) i else i - prev)
            prev = i
            var bf = 0
            if (days[k] != UNKNOWN_DAY) bf = bf or BLOCK_FLAG_TIME
            val hasRegion = !(b.region0 == 1 && b.region1 == 1)
            if (hasRegion) bf = bf or BLOCK_FLAG_REGION
            writeVarint(out, bf)
            if (hasRegion) {
                writeVarint(out, b.region0 and 0x1F)
                writeVarint(out, b.region1 and 0x1F)
            }
        }
        if (hasTimes) writeVarint(out, days.count { it != UNKNOWN_DAY })

        // 4) 位图段：平铺后 zlib（空瓦片 0 字节）
        val bitmaps = ByteArray(indices.size * BLOCK_BITMAP_SIZE)
        for (k in indices.indices) {
            val b = tile.blocks.getValue(indices[k])
            System.arraycopy(b.bitmap, 0, bitmaps, k * BLOCK_BITMAP_SIZE, BLOCK_BITMAP_SIZE)
        }
        if (bitmaps.isEmpty()) {
            writeVarint(out, 0)
        } else {
            val z = FowFormat.zlibCompress(bitmaps)
            writeVarint(out, z.size)
            out.write(z, 0, z.size)
        }

        // 5) 时间段：按块索引排序后的**增量**，同一天 → 0 → 1 字节
        if (!hasTimes) {
            writeVarint(out, 0)
        } else {
            val raw = ByteArrayOutputStream(16 + indices.size)
            var prevDay = 0
            for (k in indices.indices) {
                if (days[k] == UNKNOWN_DAY) continue
                writeVarint(raw, zigZag(days[k] - prevDay))
                prevDay = days[k]
            }
            val z = FowFormat.zlibCompress(raw.toByteArray())
            writeVarint(out, z.size)
            out.write(z, 0, z.size)
        }
        return out.toByteArray()
    }

    /** 编码，日期用 `blockIndex → day` 映射给出。 */
    fun encode(tile: TileBits, days: Map<Int, Int>): ByteArray =
        encode(tile) { days[it] ?: UNKNOWN_DAY }

    // --------------------------------------------------------------- 解码

    /** 解码；数据损坏抛 [IllegalArgumentException]（要「不崩」请用 [decodeLenient]）。 */
    fun decode(bytes: ByteArray): TileBits = decodeTimed(bytes).tile

    /** 解码位图 + 日期。 */
    fun decodeTimed(bytes: ByteArray): TimedTile {
        val r = Reader(bytes)
        val magic = r.bytes(MAGIC.size)
        if (!magic.contentEquals(MAGIC)) throw IllegalArgumentException("不是 .fgb：魔数不符")
        val version = r.u8()
        if (version != VERSION) throw IllegalArgumentException("不支持的 .fgb 版本：$version")

        val tileId = r.varint()
        if (tileId !in 0 until FowFormat.MAP_WIDTH * FowFormat.MAP_WIDTH) {
            throw IllegalArgumentException("tileId 越界：$tileId")
        }
        val flags = r.varint()
        val blockCount = r.varint()
        if (blockCount !in 0..BLOCK_COUNT_MAX) throw IllegalArgumentException("块数越界：$blockCount")

        val indices = IntArray(blockCount)
        val blockFlags = IntArray(blockCount)
        val regions = IntArray(blockCount * 2)
        var acc = 0
        for (k in 0 until blockCount) {
            val delta = r.varint()
            if (k > 0 && delta < 1) throw IllegalArgumentException("块索引未严格递增（第 $k 块）")
            acc = if (k == 0) delta else acc + delta
            if (acc >= BLOCK_COUNT_MAX) throw IllegalArgumentException("块索引越界：$acc")
            indices[k] = acc
            val bf = r.varint()
            blockFlags[k] = bf
            if ((bf and BLOCK_FLAG_REGION) != 0) {
                regions[k * 2] = r.varint() and 0x1F
                regions[k * 2 + 1] = r.varint() and 0x1F
            } else {
                regions[k * 2] = 1
                regions[k * 2 + 1] = 1
            }
        }
        val hasTimes = (flags and HEADER_FLAG_TIMES) != 0
        val timeCount = if (hasTimes) r.varint() else 0
        if (hasTimes) {
            val expected = blockFlags.count { (it and BLOCK_FLAG_TIME) != 0 }
            if (timeCount != expected) {
                throw IllegalArgumentException("日期块数不符：头 $timeCount，块标志 $expected")
            }
        } else {
            if (blockFlags.any { (it and BLOCK_FLAG_TIME) != 0 }) {
                throw IllegalArgumentException("块带日期标志但头未标记时间段")
            }
        }

        // 位图段
        val bitmapLen = r.varint()
        val bitmaps: ByteArray = when {
            bitmapLen == 0 -> {
                if (blockCount != 0) throw IllegalArgumentException("块数 $blockCount 但位图段为空")
                ByteArray(0)
            }
            else -> {
                val z = r.bytes(bitmapLen)
                val raw = try {
                    FowFormat.zlibDecompress(z, blockCount * BLOCK_BITMAP_SIZE)
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("位图段解压失败：${e.message}", e)
                }
                if (raw.size != blockCount * BLOCK_BITMAP_SIZE) {
                    throw IllegalArgumentException(
                        "位图段长度不符：期望 ${blockCount * BLOCK_BITMAP_SIZE}，实际 ${raw.size}"
                    )
                }
                raw
            }
        }

        // 时间段
        val timeLen = r.varint()
        val days = HashMap<Int, Int>(blockCount)
        if (hasTimes) {
            if (timeLen == 0) throw IllegalArgumentException("标记有时间段但时间段为空")
            val z = r.bytes(timeLen)
            val raw = try {
                FowFormat.zlibDecompress(z, timeCount * 2 + 8)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("时间段解压失败：${e.message}", e)
            }
            val tr = Reader(raw)
            var day = 0
            for (k in 0 until timeCount) {
                day += unZigZag(tr.varint())
                if (day !in 0..MAX_DAY) throw IllegalArgumentException("日期越界：$day")
                // 找到第 k 个带日期标志的块
                var seen = -1
                for (m in 0 until blockCount) {
                    if ((blockFlags[m] and BLOCK_FLAG_TIME) != 0) {
                        seen++
                        if (seen == k) {
                            days[indices[m]] = day
                            break
                        }
                    }
                }
            }
        } else if (timeLen != 0) {
            throw IllegalArgumentException("未标记时间段却有 $timeLen 字节")
        }

        // 组装
        val tile = TileBits(FowFormat.tileXOf(tileId), FowFormat.tileYOf(tileId))
        for (k in 0 until blockCount) {
            val bm = bitmaps.copyOfRange(k * BLOCK_BITMAP_SIZE, (k + 1) * BLOCK_BITMAP_SIZE)
            // v1 只存 firstVisitDay；lastVisitDay 留未知（TileBits 里是 0xFFFF）
            tile.putBlock(
                indices[k], bm,
                regions[k * 2], regions[k * 2 + 1],
                days[indices[k]] ?: UNKNOWN_DAY,
                UNKNOWN_DAY,
            )
        }
        return TimedTile(tile, days)
    }

    /** 宽松解码：任何损坏（截断、位翻转、版本不符）都返回 null，**绝不抛**。 */
    fun decodeLenient(bytes: ByteArray?): TileBits? = decodeLenientTimed(bytes)?.tile

    /** 宽松解码（含日期）。 */
    fun decodeLenientTimed(bytes: ByteArray?): TimedTile? {
        if (bytes == null || bytes.size < MAGIC.size + 2) return null
        return try {
            decodeTimed(bytes)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** 快速判定：是不是 .fgb 字节。 */
    fun isFgb(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < MAGIC.size + 1) return false
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return false
        return bytes[MAGIC.size].toInt() == VERSION
    }

    // ------------------------------------------------------------ 内部工具

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        require(value >= 0) { "varint 只能写非负数：$value" }
        var v = value
        while (true) {
            val b = v and 0x7F
            v = v ushr 7
            if (v == 0) {
                out.write(b)
                return
            }
            out.write(b or 0x80)
        }
    }

    private fun zigZag(v: Int): Int = (v shl 1) xor (v shr 31)

    private fun unZigZag(v: Int): Int = (v ushr 1) xor -(v and 1)

    /** 带游标与边界检查的字节读取器。 */
    private class Reader(private val data: ByteArray, private var pos: Int = 0) {
        fun u8(): Int {
            if (pos >= data.size) throw IllegalArgumentException("数据在偏移 $pos 处截断")
            return data[pos++].toInt() and 0xFF
        }

        fun varint(): Int {
            var result = 0L
            var shift = 0
            while (true) {
                if (shift > 28) throw IllegalArgumentException("varint 过长（偏移 $pos）")
                val x = u8()
                result = result or ((x and 0x7F).toLong() shl shift)
                if ((x and 0x80) == 0) {
                    if (result > Int.MAX_VALUE) throw IllegalArgumentException("varint 溢出：$result")
                    return result.toInt()
                }
                shift += 7
            }
        }

        fun bytes(n: Int): ByteArray {
            if (n < 0) throw IllegalArgumentException("负长度：$n")
            if (pos + n > data.size) {
                throw IllegalArgumentException("需要 $n 字节但只剩 ${data.size - pos}（偏移 $pos）")
            }
            val out = data.copyOfRange(pos, pos + n)
            pos += n
            return out
        }
    }
}
