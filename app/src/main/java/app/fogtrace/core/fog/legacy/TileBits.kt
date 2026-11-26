package app.fogtrace.core.fog.legacy

/**
 * 一个 z9 瓦片的**块级**表示：稀疏的「z16 块 → 512 字节位图 + region 码」。
 *
 * === 为什么是这个形状 ===
 * 这正好是磁盘（和同步）上的形态：格式本身就是 `32768 字节头 + N × 515 字节块`，
 * 块是稀疏的（没走过的块 0 字节）。所以：
 *   - 读写磁盘 = 直接把这层映射出去，**不需要中间表示**；
 *   - 两个瓦片合并 = 逐块按位 OR（CRDT，[union]），天然幂等、可交换；
 *   - 比 `FogGrid` 的 8192×8192 LongArray（8 MiB）小得多：稀疏瓦片通常只有 1~200 个块。
 *
 * === 与 `FogGrid` 的桥 ===
 * `FogGrid.exportBits()` / `importBits()` 用的是**全局位图**：
 * `idx = py * 8192 + px`，`bit = 1L shl (idx and 63)`，px=0 最西、py=0 最北，共 1,048,576 个 Long。
 * [fromWords] / [toWords] 做两边的无损转换（块内位图行内是 MSB first，全局 Long 是 LSB first，
 * 中间用一次 `java.lang.Long.reverse` 对齐，见 [toWords] 的实现注释）。
 *
 * === 一处刻意的取舍 ===
 * 任务书写的是 `SparseArray<ByteArray>(512)`。这里改用 `HashMap<Int, Block>`：
 * `android.util.SparseArray` 在 JVM 单测里是空壳（`returnDefaultValues` 之后 `get()` 恒为 null），
 * 用它就没法做金标准单测。HashMap 的键是 [FowFormat.blockIndex]（行优先），语义等价。
 * 128×128 个块最多 16384 项，HashMap 的开销在这个量级完全可忽略。
 */
class TileBits(val tileX: Int, val tileY: Int) {

    /**
     * 一个 z16 块：512 字节位图 + 10 bit 地区码 + 两个**块级**日期。
     *
     * 日期是 `fogbitmap/1`（见 [FogBitmapFormat]）加的：世界迷雾格式里压根没有时间，
     * 所以从 FOW 迁移过来的数据一律 [FogBitmapFormat.UNKNOWN_DAY]（**不编造日期**）。
     * 粒度刻意定在块（z16 ≈ 611 m）而不是逐格：逐格时间戳在 3.34M 格上要 3 MB 以上，
     * 块级只要约 1 字节/块，而「这一片是那天走到的」这个信息本来就到不了格级。
     */
    class Block(
        var bitmap: ByteArray = ByteArray(FowFormat.BLOCK_BITMAP_SIZE),
        var region0: Int = 1,
        var region1: Int = 1,
        /** 首次访问日（自 1970-01-01 的天数）；[FogBitmapFormat.UNKNOWN_DAY] = 未知。 */
        var firstVisitDay: Int = FogBitmapFormat.UNKNOWN_DAY,
        /** 最近访问日（同上）；[FogBitmapFormat.UNKNOWN_DAY] = 未知。 */
        var lastVisitDay: Int = FogBitmapFormat.UNKNOWN_DAY
    ) {
        /** 两字符地区码；`"@@"` = 国界/国际。 */
        val regionCode: String get() = FowFormat.regionCode(region0, region1)

        /** 已探索格数。 */
        fun popcount(): Int = FowFormat.popcount(bitmap)

        /** 格式要求的校验值 `2*popcount+1`。 */
        val checksum: Int get() = FowFormat.checksum(bitmap)

        fun isVisited(px: Int, py: Int): Boolean = FowFormat.isVisited(bitmap, px, py)

        fun setVisited(px: Int, py: Int, value: Boolean = true) =
            FowFormat.setVisited(bitmap, px, py, value)

        fun setRegion(code: String) {
            val (a, b) = FowFormat.regionPair(code)
            region0 = a
            region1 = b
        }

        /** 首次访问日是否已知。 */
        val hasFirstDay: Boolean get() = FogBitmapFormat.isValidDay(firstVisitDay)

        /** 最近访问日是否已知。 */
        val hasLastDay: Boolean get() = FogBitmapFormat.isValidDay(lastVisitDay)

        fun copy(): Block =
            Block(bitmap.copyOf(), region0, region1, firstVisitDay, lastVisitDay)
    }

    private val map = HashMap<Int, Block>(64)

    val tileId: Int get() = FowFormat.tileId(tileX, tileY)

    /** 呈现给外部的只读视图（键 = `FowFormat.blockIndex`）。 */
    val blocks: Map<Int, Block> get() = map

    val blockCount: Int get() = map.size

    fun isEmpty(): Boolean = map.isEmpty()

    // ------------------------------------------------------------ 块访问

    fun blockAt(index: Int): Block? = map[index]

    @JvmOverloads
    fun block(blockX: Int, blockY: Int, create: Boolean = false): Block? {
        val i = FowFormat.blockIndex(blockX, blockY)
        var b = map[i]
        if (b == null && create) {
            b = Block()
            map[i] = b
        }
        return b
    }

    /** 键升序（= 行优先顺序）。 */
    fun blockIndices(): List<Int> = map.keys.sorted()

    /** 按 (blockY, blockX) 排序 —— 就是格式里密集编号 k 的顺序。 */
    fun blockIndicesInDenseOrder(): List<Int> =
        map.keys.sortedWith(compareBy({ FowFormat.blockYOf(it) }, { FowFormat.blockXOf(it) }))

    @JvmOverloads
    fun putBlock(
        blockX: Int,
        blockY: Int,
        bitmap: ByteArray,
        region0: Int = 1,
        region1: Int = 1,
        firstVisitDay: Int = FogBitmapFormat.UNKNOWN_DAY,
        lastVisitDay: Int = FogBitmapFormat.UNKNOWN_DAY,
    ) {
        require(bitmap.size == FowFormat.BLOCK_BITMAP_SIZE) {
            "位图必须是 ${FowFormat.BLOCK_BITMAP_SIZE} 字节，实际 ${bitmap.size}"
        }
        map[FowFormat.blockIndex(blockX, blockY)] =
            Block(bitmap, region0, region1, firstVisitDay, lastVisitDay)
    }

    /** 同上，按块线性索引（[FowFormat.blockIndex]）放块。日期缺省 = 未知。 */
    @JvmOverloads
    fun putBlock(
        index: Int,
        bitmap: ByteArray,
        region0: Int = 1,
        region1: Int = 1,
        firstVisitDay: Int = FogBitmapFormat.UNKNOWN_DAY,
        lastVisitDay: Int = FogBitmapFormat.UNKNOWN_DAY,
    ) {
        require(bitmap.size == FowFormat.BLOCK_BITMAP_SIZE) {
            "位图必须是 ${FowFormat.BLOCK_BITMAP_SIZE} 字节，实际 ${bitmap.size}"
        }
        map[index] = Block(bitmap, region0, region1, firstVisitDay, lastVisitDay)
    }

    fun removeBlock(blockX: Int, blockY: Int) {
        map.remove(FowFormat.blockIndex(blockX, blockY))
    }

    /** 丢掉位图全 0 的块（FOW 原格式允许存在，导入时不要动；本地写盘前可用来瘦身）。 */
    fun trimEmptyBlocks(): Int {
        var n = 0
        val it = map.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.popcount() == 0) {
                it.remove()
                n++
            }
        }
        return n
    }

    // ---------------------------------------------------------- 格访问

    /** 瓦片内格坐标（0..8191），px 向东、py 向南。 */
    fun isVisited(px: Int, py: Int): Boolean {
        if (px !in 0 until FowFormat.CELLS_PER_TILE || py !in 0 until FowFormat.CELLS_PER_TILE) return false
        val b = map[FowFormat.blockIndex(px / FowFormat.BITMAP_WIDTH, py / FowFormat.BITMAP_WIDTH)]
            ?: return false
        return b.isVisited(px % FowFormat.BITMAP_WIDTH, py % FowFormat.BITMAP_WIDTH)
    }

    /** 置位一格；返回是否**新**点亮。 */
    fun set(px: Int, py: Int, value: Boolean = true): Boolean {
        if (px !in 0 until FowFormat.CELLS_PER_TILE || py !in 0 until FowFormat.CELLS_PER_TILE) return false
        val bx = px / FowFormat.BITMAP_WIDTH
        val by = py / FowFormat.BITMAP_WIDTH
        val b = block(bx, by, create = true)!!
        val lx = px % FowFormat.BITMAP_WIDTH
        val ly = py % FowFormat.BITMAP_WIDTH
        val was = b.isVisited(lx, ly)
        if (was == value) return false
        b.setVisited(lx, ly, value)
        return value
    }

    fun exploredCells(): Long {
        var n = 0L
        for (b in map.values) n += FowFormat.popcount(b.bitmap)
        return n
    }

    /**
     * 已点亮格的**实际**包围盒（瓦片内 px/py，0..8191），空瓦片返回 null。
     *
     * 为什么需要它：「全部足迹」若拿整张瓦片的范围来算，一张 z9 瓦片宽 66 km，
     * 而一个瓦片里往往只点亮了几百米见方的一小块 —— 于是相机被拉到 66 km 外，
     * 看起来完全没反应。必须按真实亮的格来框。
     *
     * 块是 64×64 格。**不逐位扫**：每行 64 位 = 8 字节，先用
     * `Integer.numberOfLeadingZeros/TrailingZeros` 直接定位该行第一个与最后一个
     * 非零字节，再在这两个字节里定位最高位/最低位 —— 每行最多几十次运算，
     * 而不是固定 64 次位测试。
     *
     * 复杂度：非空块 × 64 行 × O(1)。一块都没亮的瓦片在
     * `popcount == 0` 处就跳过了；真实存档的瓦片远谈不上密（一个人不可能
     * 把 66 km 见方的瓦片踩满），所以这个函数在 `refreshStatsFromDisk`
     * 里顺手跑一遍的开销可以忽略。
     */
    fun exploredPixelBounds(): IntArray? {
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        for ((index, block) in map) {
            if (FowFormat.popcount(block.bitmap) == 0) continue
            val ox = FowFormat.blockXOf(index) * FowFormat.BITMAP_WIDTH
            val oy = FowFormat.blockYOf(index) * FowFormat.BITMAP_WIDTH
            for (row in 0 until FowFormat.BITMAP_WIDTH) {
                val base = row * FowFormat.BITMAP_ROW_BYTES
                // 该行第一个 / 最后一个非零字节
                var firstByte = -1
                var lastByte = -1
                for (k in 0 until FowFormat.BITMAP_ROW_BYTES) {
                    if ((block.bitmap[base + k].toInt() and 0xFF) != 0) {
                        if (firstByte < 0) firstByte = k
                        lastByte = k
                    }
                }
                if (firstByte < 0) continue
                // 行内 MSB first：col 0 是字节 0 的 bit7，col 7 是 bit0
                val fv = block.bitmap[base + firstByte].toInt() and 0xFF
                val lv = block.bitmap[base + lastByte].toInt() and 0xFF
                val rowMinCol = firstByte * 8 + (7 - (31 - Integer.numberOfLeadingZeros(fv)))
                val rowMaxCol = lastByte * 8 + (7 - Integer.numberOfTrailingZeros(lv))
                val pxMin = ox + rowMinCol
                val pxMax = ox + rowMaxCol
                val py = oy + row
                if (pxMin < minX) minX = pxMin
                if (pxMax > maxX) maxX = pxMax
                if (py < minY) minY = py
                if (py > maxY) maxY = py
                // 已经覆盖整张瓦片 → 不可能再大，直接收工
                if (minX == 0 && minY == 0 &&
                    maxX == FowFormat.CELLS_PER_TILE - 1 && maxY == FowFormat.CELLS_PER_TILE - 1
                ) {
                    return intArrayOf(0, 0, FowFormat.CELLS_PER_TILE - 1, FowFormat.CELLS_PER_TILE - 1)
                }
            }
        }
        if (minX == Int.MAX_VALUE) return null
        return intArrayOf(minX, minY, maxX, maxY)
    }

    // ---------------------------------------------------------- 合并

    /** 首次访问日合并：两边都未知 → 未知；否则取更早的那个。 */
    private fun mergeFirstDay(a: Int, b: Int): Int = when {
        !FogBitmapFormat.isValidDay(a) -> b
        !FogBitmapFormat.isValidDay(b) -> a
        else -> minOf(a, b)
    }

    /** 最近访问日合并：两边都未知 → 未知；否则取更晚的那个。 */
    private fun mergeLastDay(a: Int, b: Int): Int = when {
        !FogBitmapFormat.isValidDay(a) -> b
        !FogBitmapFormat.isValidDay(b) -> a
        else -> maxOf(a, b)
    }

    /**
     * 逐块按位 OR 合并（CRDT：幂等、可交换、可结合）。
     * region 码的合并策略是「保留本端已有的非边界值；本端是 `@@` 而对方不是时取对方」——
     * region 只是护照统计的装饰信息，不参与迷雾语义，冲突无害。
     *
     * @return 新点亮的格数。
     */
    fun union(other: TileBits): Long {
        var gained = 0L
        for ((i, ob) in other.map) {
            val mine = map[i]
            if (mine == null) {
                map[i] = ob.copy()
                gained += FowFormat.popcount(ob.bitmap)
            } else {
                val before = FowFormat.popcount(mine.bitmap)
                for (k in mine.bitmap.indices) {
                    val merged = (mine.bitmap[k].toInt() or ob.bitmap[k].toInt()).toByte()
                    mine.bitmap[k] = merged
                }
                gained += FowFormat.popcount(mine.bitmap) - before
                if (mine.region0 == 1 && mine.region1 == 1 && !(ob.region0 == 1 && ob.region1 == 1)) {
                    mine.region0 = ob.region0
                    mine.region1 = ob.region1
                }
                // 日期也一样是 CRDT：首次取更早、最近取更晚，「未知」永远输给已知。
                // 这就是「同一段路重复走、字节数不变」在内存侧的保证。
                mine.firstVisitDay = mergeFirstDay(mine.firstVisitDay, ob.firstVisitDay)
                mine.lastVisitDay = mergeLastDay(mine.lastVisitDay, ob.lastVisitDay)
            }
        }
        return gained
    }

    fun copy(): TileBits {
        val t = TileBits(tileX, tileY)
        for ((i, b) in map) t.map[i] = b.copy()
        return t
    }

    // ------------------------------------------- 与 FogGrid 的全局位图互转

    companion object {
        /** 与 `FogGrid.CELLS` 一致：瓦片每边 8192 格。 */
        const val CELLS = FowFormat.CELLS_PER_TILE

        /** 全局位图的 Long 个数 = 8192*8192/64。 */
        const val WORDS = CELLS * CELLS / 64

        private const val WORDS_PER_ROW = CELLS / 64     // 128
        private const val BLOCK_WORDS = FowFormat.BITMAP_WIDTH / 64   // 1（一个块行 = 一个 Long）

        /**
         * 从 `FogGrid.exportBits()` 的全局位图构建瓦片。
         *
         * 位序对齐：块内每行 8 字节是 **MSB first**（px=0 在 bit7），
         * 而全局 Long 是 **LSB first**（px=0 在 bit0）——所以每行做一次
         * `Long.reverse`（按位逆序，不是 `reverseBytes`）。
         *
         * @param or true 时把位图 OR 进现有内容（CRDT 载入），false 时覆盖。
         * @return 新点亮的格数。
         */
        @JvmOverloads
        fun fromWords(tileX: Int, tileY: Int, words: LongArray, or: Boolean = false): TileBits {
            require(words.size == WORDS) { "全局位图长度不符：期望 $WORDS，实际 ${words.size}" }
            val tile = TileBits(tileX, tileY)
            var gained = 0L
            for (by in 0 until FowFormat.TILE_WIDTH) {
                val rowBase = by * FowFormat.BITMAP_WIDTH * WORDS_PER_ROW
                for (bx in 0 until FowFormat.TILE_WIDTH) {
                    val base = rowBase + bx * BLOCK_WORDS
                    var any = false
                    for (r in 0 until FowFormat.BITMAP_WIDTH) {
                        if (words[base + r * WORDS_PER_ROW] != 0L) {
                            any = true
                            break
                        }
                    }
                    val index = FowFormat.blockIndex(bx, by)
                    if (!any) {
                        if (!or) tile.map.remove(index)
                        continue
                    }
                    val b = tile.map.getOrPut(index) { Block() }
                    val before = if (or) FowFormat.popcount(b.bitmap) else 0
                    for (r in 0 until FowFormat.BITMAP_WIDTH) {
                        val v = java.lang.Long.reverse(words[base + r * WORDS_PER_ROW])
                        val off = r * FowFormat.BITMAP_ROW_BYTES
                        for (k in 0 until FowFormat.BITMAP_ROW_BYTES) {
                            val byteVal = ((v ushr (8 * (FowFormat.BITMAP_ROW_BYTES - 1 - k))) and 0xFF).toByte()
                            b.bitmap[off + k] =
                                if (or) (b.bitmap[off + k].toInt() or byteVal.toInt()).toByte() else byteVal
                        }
                    }
                    gained += FowFormat.popcount(b.bitmap) - before
                }
            }
            return tile
        }

        /** 全部位为 0 的空全局位图。 */
        fun emptyWords(): LongArray = LongArray(WORDS)
    }

    /** 导出成 `FogGrid.importBits()` 能吃的全局位图（新建一份，总是写满整幅）。 */
    fun toWords(): LongArray {
        val words = LongArray(WORDS)
        orIntoWords(words)
        return words
    }

    /**
     * 把本瓦片 OR 进一个已有的全局位图（不新建，省一次 8 MiB 分配）。
     * 只写有块的区域，其余保持原样。
     */
    fun orIntoWords(dst: LongArray) {
        require(dst.size == WORDS) { "全局位图长度不符：期望 $WORDS，实际 ${dst.size}" }
        for ((index, b) in map) {
            val by = FowFormat.blockYOf(index)
            val bx = FowFormat.blockXOf(index)
            val base = by * FowFormat.BITMAP_WIDTH * WORDS_PER_ROW + bx * BLOCK_WORDS
            for (r in 0 until FowFormat.BITMAP_WIDTH) {
                val off = r * FowFormat.BITMAP_ROW_BYTES
                var be = 0L
                for (k in 0 until FowFormat.BITMAP_ROW_BYTES) {
                    be = (be shl 8) or (b.bitmap[off + k].toLong() and 0xFF)
                }
                val v = java.lang.Long.reverse(be)
                if (v != 0L) {
                    val w = base + r * WORDS_PER_ROW
                    dst[w] = dst[w] or v
                }
            }
        }
    }

    override fun toString(): String =
        "TileBits($tileX,$tileY id=$tileId blocks=$blockCount cells=${exploredCells()})"
}
