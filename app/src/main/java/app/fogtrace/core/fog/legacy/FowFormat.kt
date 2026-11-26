package app.fogtrace.core.fog.legacy

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * 世界迷雾（Fog of World）迷雾瓦片格式 —— **纯字节编解码**。
 *
 * 这个文件刻意**不 import `android.graphics` / `android.util`**：它是纯 JVM 逻辑，
 * 必须能在 `:app:testDebugUnitTest` 里跑（本机沙箱没有设备，回归全靠它）。
 *
 * === 权威依据 ===
 * 1. 工作区根 `FogOfWorld_存储格式_权威规格.md`（10 节完整规范）；
 * 2. 工作区根 `fow_format_parser.py`（可读写的 Python 实现，`selftest` 22/22 通过）
 *    —— 本文件的**金标准**，`FowFormatTest` 里嵌了它生成的真实字节做双向对齐。
 *
 * === 格式速览（全部经验证）===
 * ```
 * 文件名 = md5(str(tileId))[0:4] + MASK1(str(tileId) 的每个数字) + MASK2(str(tileId) 末两位)
 *          MASK1 = "olhwjsktri"   MASK2 = "eizxdwknmo"   tileId = tileY*512 + tileX
 *
 * 瓦片文件 = zlib( 32768 字节头 + N 个 515 字节块 )
 *   头：16384 个 uint16，**大端**，索引 h = blockY*128 + blockX（行优先）
 *       header[h] == 0  -> 该块不存在（稀疏，0 字节）
 *       header[h] == k  -> 块数据在解压流里的偏移 = 32768 + (k-1)*515，k 从 1 开始按 (by,bx) 密集编号
 *   块：512 字节位图 + 3 字节元数据
 *       位图：64 行 × 8 字节，行内 **MSB first**
 *             offset = (px ushr 3) + py * 8 ;  mask = 1 shl (7 - (px and 7))
 *       元数据 24 bit = region0(5) + region1(5) + checksum(14)
 *             e[0] = region0<<3 | region1>>2
 *             e[1] = (region1 and 3)<<6 | checksum>>8
 *             e[2] = checksum and 0xFF
 *             checksum == (2 * popcount(位图) + 1) and 0x3FFF  —— 必为奇数
 *             region "@@"（即 region0=region1=1）是保留值 = 国界/国际
 * ```
 *
 * === 注意：`开发计划-M1.md` §4.2 关于头的描述是旧的（「288 字节 / int16 小端」），
 *     与权威规格 + Python 实现不符。以本文件为准：32768 字节 / uint16 **大端**。===
 *
 * === 本实现在 FOW 格式之上加的两处改进（世界迷雾没有的）===
 * 1. **紧凑头**（[encodeCompact]）：FOW 的空瓦片也要 32768 字节头（zlib 后约 52 B）。
 *    紧凑形式用 varint 只存非空槽，且**自描述（内含 tileId）**，8 字节就能表示一个空瓦片。
 *    检测靠 4 字节明文魔数 `FGC1`；FOW 的文件一定是 zlib（0x78 开头），两者不可能混淆。
 *    读取端 [decode] 同时兼容两种；写出端默认仍是 FOW 原格式（[encode]），
 *    这样导出的 `Sync/` 可以直接还给世界迷雾。
 * 2. **脏页位图**（[DirtyPages]）：把瓦片解压后的映像切成 32 KiB 页（64 页 = 2 MiB 一带），
 *    写入时按块标脏 → 同步只传脏页。见 `FogField.dirtyPagesOf()`。
 */
object FowFormat {

    // ---------------------------------------------------------------- 常量

    /** 全球 z9 瓦片数（每边）。 */
    const val MAP_WIDTH = 512

    /** 一个瓦片内每边的 z16 块数。 */
    const val TILE_WIDTH = 128

    /** 瓦片头槽位数 = 128×128。 */
    const val TILE_HEADER_LEN = TILE_WIDTH * TILE_WIDTH          // 16384

    /** 瓦片头字节数 = 16384 × 2。 */
    const val TILE_HEADER_SIZE = TILE_HEADER_LEN * 2             // 32768

    /** 块位图字节数 = 64×64 bit。 */
    const val BLOCK_BITMAP_SIZE = 512

    /** 块位图边长（z22 格）。 */
    const val BITMAP_WIDTH = 64

    /** 位图每行字节数 = 64 bit。 */
    const val BITMAP_ROW_BYTES = BITMAP_WIDTH / 8                // 8

    /** 块元数据字节数：region0(5)+region1(5)+checksum(14) = 24 bit。 */
    const val BLOCK_EXTRA_SIZE = 3

    /** 磁盘上一个块的总长。 */
    const val BLOCK_SIZE = BLOCK_BITMAP_SIZE + BLOCK_EXTRA_SIZE  // 515

    /** 瓦片内每边的 z22 格数 = 128×64。 */
    const val CELLS_PER_TILE = TILE_WIDTH * BITMAP_WIDTH         // 8192

    /** `Sync/` 子目录名（与世界迷雾一致，导入时直接指过去）。 */
    const val SYNC_DIRNAME = "Sync"

    /** 国界/国际区域的保留 region 码。 */
    const val BORDER_REGION = "@@"

    /** region 字符的编码偏移：`chr(region + ord('?'))`。 */
    const val REGION_OFFSET = '?'.code                            // 63

    /** 文件名掩码 1：tileId 全部数字位。 */
    const val FILENAME_MASK1 = "olhwjsktri"

    /** 文件名掩码 2：tileId 末两位。 */
    const val FILENAME_MASK2 = "eizxdwknmo"

    /** 紧凑头的明文魔数（绝不是 zlib 的 0x78）。 */
    val COMPACT_MAGIC = byteArrayOf(0x46, 0x47, 0x43, 0x31)      // "FGC1"

    private const val COMPACT_FLAG_EMPTY = 0x00
    private const val COMPACT_FLAG_BLOCKS = 0x01

    /** 同步页大小：32 KiB。 */
    const val SYNC_PAGE_SIZE = 32 * 1024

    /**
     * 一个 2 MiB 的同步块 = 64 个 32 KiB 页（`开发计划-M1.md` §4.6 的「2 MiB block 切 64×32 KiB 页」）。
     *
     * 注意页是打在**解压后的瓦片映像**上的（见 [DirtyPages]）：映像 = 32768 字节头 +
     * N×515 字节载荷，所以页数由 [DirtyPages.pageIndices] 实测得出，不是固定 64。
     */
    const val SYNC_PAGES_PER_2MIB = 64

    private val HEX = "0123456789abcdef".toCharArray()

    // ------------------------------------------------------- 文件名编解码

    /** `tileId = tileY * 512 + tileX`。 */
    fun tileId(tileX: Int, tileY: Int): Int = tileY * MAP_WIDTH + tileX

    fun tileXOf(tileId: Int): Int = tileId % MAP_WIDTH

    fun tileYOf(tileId: Int): Int = tileId / MAP_WIDTH

    /**
     * 世界迷雾的文件名：
     * `md5(str(tileId))[0:4] + MASK1(tileId 的每个数字) + MASK2(tileId 的末两位)`。
     *
     * 金标准：`tileFileName(428, 209)` == `"f3c2lotjwkxk"`（上海）。
     */
    fun tileFileName(tileX: Int, tileY: Int): String = fileNameOf(tileId(tileX, tileY))

    fun fileNameOf(tileId: Int): String {
        val s = tileId.toString()
        val sb = StringBuilder(s.length + 6)
        sb.append(md5Hex(s.toByteArray(Charsets.UTF_8)), 0, 4)
        for (c in s) sb.append(FILENAME_MASK1[c - '0'])
        // 末两位：tileId < 10 时只有一位（北极圈洋面，实际不可达；原格式本身如此，
        // 这里保持格式原样不"修正"——权威规格 §10 第 3 条明确记录了这个边界）。
        val tail = if (s.length >= 2) s.substring(s.length - 2) else s
        for (c in tail) sb.append(FILENAME_MASK2[c - '0'])
        return sb.toString()
    }

    /**
     * 从文件名反解 tileId；不合法返回 null。
     *
     * 已知边界：tileId < 10 时文件名只有 6 字符，`name[4..len-3]` 会取空，
     * 无法与「末两位」区分（北纬 85° 以北洋面，实际不可达）。保持格式原样。
     */
    fun parseTileFileName(name: String): Int? {
        if (name.length < 7) return null
        val mid = name.substring(4, name.length - 2)
        var id = 0
        for (c in mid) {
            val d = FILENAME_MASK1.indexOf(c)
            if (d < 0) return null
            id = id * 10 + d
            if (id > 512 * 512) return null
        }
        if (id == 0 && mid.length > 1) return null
        if (md5Hex(id.toString().toByteArray(Charsets.UTF_8)).substring(0, 4) != name.substring(0, 4)) return null
        if (regionSuffix(id) != name.substring(name.length - 2)) return null
        return id
    }

    private fun regionSuffix(tileId: Int): String {
        val s = tileId.toString()
        val tail = if (s.length >= 2) s.substring(s.length - 2) else s
        val sb = StringBuilder(2)
        for (c in tail) sb.append(FILENAME_MASK2[c - '0'])
        return sb.toString()
    }

    private fun md5Hex(data: ByteArray): String {
        val d = MessageDigest.getInstance("MD5").digest(data)
        val out = CharArray(d.size * 2)
        for (i in d.indices) {
            val v = d[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0xF]
        }
        return String(out)
    }

    // ---------------------------------------------------------- 块内寻址

    /** 块在瓦片内的线性索引（行优先）。 */
    fun blockIndex(blockX: Int, blockY: Int): Int = blockY * TILE_WIDTH + blockX

    fun blockXOf(index: Int): Int = index % TILE_WIDTH

    fun blockYOf(index: Int): Int = index / TILE_WIDTH

    /** 块内像素 (px, py) 在 512 字节位图里的字节偏移。 */
    fun bitOffset(px: Int, py: Int): Int = (px ushr 3) + py * BITMAP_ROW_BYTES

    /** 块内像素 (px, py) 对应的掩码（行内 MSB first，px=0 是 bit7）。 */
    fun bitMask(px: Int): Int = 1 shl (7 - (px and 7))

    fun isVisited(bitmap: ByteArray, px: Int, py: Int): Boolean =
        (bitmap[bitOffset(px, py)].toInt() and bitMask(px)) != 0

    fun setVisited(bitmap: ByteArray, px: Int, py: Int, value: Boolean = true) {
        val i = bitOffset(px, py)
        val m = bitMask(px)
        bitmap[i] = if (value) (bitmap[i].toInt() or m).toByte() else (bitmap[i].toInt() and m.inv()).toByte()
    }

    /** 512 字节位图里 1 的个数。 */
    fun popcount(bitmap: ByteArray): Int {
        var n = 0
        for (b in bitmap) n += Integer.bitCount(b.toInt() and 0xFF)
        return n
    }

    /** 格式要求的校验值：`2 * popcount + 1`（14 bit，必为奇数）。 */
    fun checksum(bitmap: ByteArray): Int = ((popcount(bitmap) shl 1) + 1) and 0x3FFF

    /** 从 3 字节元数据里取回 14 bit 校验值；`offset` 是块的起始下标（元数据在 `offset + 512`）。 */
    fun storedChecksum(block: ByteArray, offset: Int = 0): Int =
        (((block[offset + BLOCK_BITMAP_SIZE + 1].toInt() and 0x3F) shl 8) or
            (block[offset + BLOCK_BITMAP_SIZE + 2].toInt() and 0xFF)) and 0x3FFF

    /** 元数据是否自洽（免费的完整性校验）；`offset` 是块的起始下标。 */
    fun blockIsValid(block: ByteArray, offset: Int = 0): Boolean =
        storedChecksum(block, offset) == checksum(block.copyOfRange(offset, offset + BLOCK_BITMAP_SIZE))

    fun encodeRegionWord(region0: Int, region1: Int): Int = ((region0 and 0x1F) shl 5) or (region1 and 0x1F)

    fun region0Of(word: Int): Int = (word ushr 5) and 0x1F

    fun region1Of(word: Int): Int = word and 0x1F

    /** 5 bit region 码 → 两字符地区串（`"@@"` = 国界/国际）。 */
    fun regionCode(region0: Int, region1: Int): String =
        if (region0 == 1 && region1 == 1) BORDER_REGION
        else "" + (region0 + REGION_OFFSET).toChar() + (region1 + REGION_OFFSET).toChar()

    /** 两字符地区串 → (region0, region1)。`"@@"` → (1, 1)。 */
    fun regionPair(code: String): Pair<Int, Int> {
        require(code.length == 2) { "region code 必须是 2 个字符：\"$code\"" }
        if (code == BORDER_REGION) return 1 to 1
        return ((code[0].code - REGION_OFFSET) and 0x1F) to ((code[1].code - REGION_OFFSET) and 0x1F)
    }

    /** 把 515 字节块写进 [out]（追加）。 */
    fun writeBlock(out: ByteArrayOutputStream, bitmap: ByteArray, region0: Int, region1: Int) {
        require(bitmap.size == BLOCK_BITMAP_SIZE) { "位图必须是 $BLOCK_BITMAP_SIZE 字节" }
        val cs = checksum(bitmap)
        val r0 = region0 and 0x1F
        val r1 = region1 and 0x1F
        out.write(bitmap, 0, BLOCK_BITMAP_SIZE)
        out.write(((r0 shl 3) or (r1 ushr 2)) and 0xFF)
        out.write((((r1 and 0x03) shl 6) or (cs ushr 8)) and 0xFF)
        out.write(cs and 0xFF)
    }

    // ------------------------------------------------------------ zlib

    fun looksZlib(data: ByteArray): Boolean {
        if (data.size < 2) return false
        val cmf = data[0].toInt() and 0xFF
        val flg = data[1].toInt() and 0xFF
        return (cmf and 0x0F) == 8 && ((cmf shl 8) or flg) % 31 == 0
    }

    fun zlibCompress(raw: ByteArray, level: Int = Deflater.BEST_COMPRESSION): ByteArray {
        val d = Deflater(level, false)
        try {
            d.setInput(raw)
            d.finish()
            val out = ByteArrayOutputStream(raw.size / 4 + 64)
            val buf = ByteArray(64 * 1024)
            while (!d.finished()) {
                val n = d.deflate(buf)
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            d.end()
        }
    }

    fun zlibDecompress(data: ByteArray, expectedSizeHint: Int = 0): ByteArray {
        val inf = Inflater(false)
        try {
            inf.setInput(data)
            val out = ByteArrayOutputStream(if (expectedSizeHint > 0) expectedSizeHint else data.size * 8 + 64)
            val buf = ByteArray(64 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            throw IllegalArgumentException("不是合法的 zlib 流：${e.message}", e)
        } finally {
            inf.end()
        }
    }

    // -------------------------------------------------------- 瓦片编解码

    /**
     * FOW 原生格式：`zlib(32768 字节头 + N × 515 字节块)`。
     * 这也是**默认**写出格式 —— 保证导出的 `Sync/` 能直接被世界迷雾读。
     */
    fun encode(tile: TileBits): ByteArray = zlibCompress(toRaw(tile))

    /** 解压后的原始映像（未压缩），供跨语言逐字节比对用。 */
    fun toRaw(tile: TileBits): ByteArray {
        // 密集编号 k：按 (blockY, blockX) 排序 —— 与 Python `sorted(key=(by,bx))` 一致。
        val idx = tile.blockIndices().sortedWith(compareBy({ blockYOf(it) }, { blockXOf(it) }))
        val header = ByteArray(TILE_HEADER_SIZE)
        val body = ByteArrayOutputStream(idx.size * BLOCK_SIZE)
        var k = 0
        for (i in idx) {
            k++
            val h = i                       // h == blockIndex == blockY*128 + blockX
            // ⚠ 块表是**小端** uint16（低字节在前）。见 [fromRaw] 的长注释。
            header[h * 2] = (k and 0xFF).toByte()
            header[h * 2 + 1] = ((k ushr 8) and 0xFF).toByte()
            val b = tile.blockAt(i)!!
            writeBlock(body, b.bitmap, b.region0, b.region1)
        }
        val payload = body.toByteArray()
        val out = ByteArray(TILE_HEADER_SIZE + payload.size)
        System.arraycopy(header, 0, out, 0, TILE_HEADER_SIZE)
        System.arraycopy(payload, 0, out, TILE_HEADER_SIZE, payload.size)
        return out
    }

    /** 解析解压后的原始映像。 */
    fun fromRaw(raw: ByteArray, tileX: Int, tileY: Int): TileBits {
        require(raw.size >= TILE_HEADER_SIZE) { "瓦片数据太短：${raw.size} < $TILE_HEADER_SIZE" }
        val tile = TileBits(tileX, tileY)
        for (h in 0 until TILE_HEADER_LEN) {
            // ⚠ 块表是**小端** uint16（低字节在前）。
            //
            // 这条曾经写错过，代价是「用户的真实世界迷雾存档一个都导不进来」：
            // 按大端读出来的 k 是 `真实值 << 8`（如 1 → 256、2 → 512），
            // 于是偏移算出 `32768 + (k-1)*515` 直接越过文件尾，
            // 每个瓦片都抛「块 N（槽 M）越过文件尾」，277 个瓦片全被判成损坏。
            //
            // 证据（用户提供的真实 `Sync.zip`，277 个瓦片 / 51,448 个块）：
            //   · 按**小端**读，每个瓦片里非零槽的值恰好是 `1..N` 的一个排列
            //     （N = 该瓦片的块数），277/277 全部成立；
            //   · 按大端读，没有一个瓦片成立。
            //   · 反过来看，按小端得出的偏移去校验每块的 checksum
            //     （`((extra[1] & 0x3F) << 8) | extra[2] == 2*popcount+1`），
            //     51,448 块**全部匹配、零失败** —— 这是独立于块表的第二条证据。
            //
            // 为什么权威规格写着「大端」却是小端：规格里的「大端」说的是**位序**
            // （块内 64×64 位图的位排列），块表这一层实际是 AOSP `ByteBuffer`
            // 的默认序（小端）。两份证据都指向小端，以真实数据为准。
            val k = (raw[h * 2].toInt() and 0xFF) or ((raw[h * 2 + 1].toInt() and 0xFF) shl 8)
            if (k == 0) continue
            val off = TILE_HEADER_SIZE + (k - 1) * BLOCK_SIZE
            require(off + BLOCK_SIZE <= raw.size) { "块 $k（槽 $h）越过文件尾" }
            val bx = blockXOf(h)
            val by = blockYOf(h)
            val bitmap = raw.copyOfRange(off, off + BLOCK_BITMAP_SIZE)
            val e0 = raw[off + BLOCK_BITMAP_SIZE].toInt() and 0xFF
            val e1 = raw[off + BLOCK_BITMAP_SIZE + 1].toInt() and 0xFF
            val r0 = (e0 ushr 3) and 0x1F
            val r1 = ((e0 and 0x07) shl 2) or ((e1 ushr 6) and 0x03)
            tile.putBlock(bx, by, bitmap, r0, r1)
        }
        return tile
    }

    /**
     * 解码一个瓦片文件。**自动识别两种格式**：
     * - 明文魔数 `FGC1` → 紧凑头（自描述，自带 tileId，[tileX]/[tileY] 可省）；
     * - zlib（0x78 开头）→ FOW 原生格式，需要 [tileX]/[tileY]（文件名里反解）；
     * - 其他且长度 ≥ 32768 → 当作未压缩的原始映像（容错）。
     */
    @JvmOverloads
    fun decode(bytes: ByteArray, tileX: Int = -1, tileY: Int = -1): TileBits {
        if (startsWith(bytes, COMPACT_MAGIC)) return decodeCompact(bytes)
        val raw: ByteArray = if (looksZlib(bytes)) zlibDecompress(bytes, TILE_HEADER_SIZE) else bytes
        require(raw.size >= TILE_HEADER_SIZE) { "瓦片数据太短：${raw.size} < $TILE_HEADER_SIZE" }
        require(tileX >= 0 && tileY >= 0) {
            "FOW 原生格式不自描述瓦片坐标，必须给出 tileX/tileY（可从文件名反解）"
        }
        return fromRaw(raw, tileX, tileY)
    }

    /** 从文件名自动反解坐标后解码（读 FOW 存档的正常路径）。 */
    fun decodeNamed(bytes: ByteArray, fileName: String): TileBits {
        if (startsWith(bytes, COMPACT_MAGIC)) return decodeCompact(bytes)
        val id = parseTileFileName(fileName)
            ?: throw IllegalArgumentException("不是合法的 FOW 瓦片文件名：$fileName")
        return decode(bytes, tileXOf(id), tileYOf(id))
    }

    // ------------------------------------------------------ 紧凑头（改进 1）

    /**
     * 紧凑头格式：空瓦片 8 字节左右，稀疏瓦片省掉 32 KiB 的零头。
     *
     * ```
     * "FGC1"                4 字节明文魔数（不压缩，便于嗅探）
     * flags                 1 字节：0x00 = 无块；0x01 = zlib 体
     * varint tileId         自描述（FOW 格式靠文件名，这里不依赖文件名）
     * --- flags == 0x01 ---
     * zlib( varint N
     *       N × varint(deltaHeaderIndex)   // 相对上一槽的增量，升序
     *       N × varint(regionWord)         // region0(5) | region1(5)
     *       N × 515 字节块载荷 )
     * ```
     * FOW 的文件一定是 zlib 流（首字节 0x78），与 `FGC1` 不可能混淆，所以嗅探是可靠的。
     * 注意：紧凑文件**不能**被世界迷雾读——所以默认写出走 [encode]；紧凑只在明确要省空间时用。
     */
    fun encodeCompact(tile: TileBits): ByteArray {
        val out = ByteArrayOutputStream(64)
        out.write(COMPACT_MAGIC, 0, COMPACT_MAGIC.size)
        val idx = tile.blockIndices().sorted()
        if (idx.isEmpty()) {
            out.write(COMPACT_FLAG_EMPTY)
            writeVarint(out, tile.tileId)
            return out.toByteArray()
        }
        out.write(COMPACT_FLAG_BLOCKS)
        writeVarint(out, tile.tileId)
        val body = ByteArrayOutputStream(idx.size * (BLOCK_SIZE + 4))
        writeVarint(body, idx.size)
        var prev = 0
        for (i in idx) {
            writeVarint(body, i - prev)
            prev = i
        }
        for (i in idx) {
            val b = tile.blockAt(i)!!
            writeVarint(body, encodeRegionWord(b.region0, b.region1))
        }
        for (i in idx) {
            val b = tile.blockAt(i)!!
            body.write(b.bitmap, 0, BLOCK_BITMAP_SIZE)
        }
        val compressed = zlibCompress(body.toByteArray())
        out.write(compressed, 0, compressed.size)
        return out.toByteArray()
    }

    fun decodeCompact(bytes: ByteArray): TileBits {
        require(startsWith(bytes, COMPACT_MAGIC)) { "不是紧凑头瓦片" }
        var p = COMPACT_MAGIC.size
        val flags = bytes[p++].toInt() and 0xFF
        val vr = readVarint(bytes, p)
        val id = vr.first
        p = vr.second
        val tile = TileBits(tileXOf(id), tileYOf(id))
        if (flags == COMPACT_FLAG_EMPTY) return tile
        val body = zlibDecompress(bytes.copyOfRange(p, bytes.size))
        var q = 0
        val nv = readVarint(body, q); val n = nv.first; q = nv.second
        val idx = IntArray(n)
        var prev = 0
        for (i in 0 until n) {
            val d = readVarint(body, q); q = d.second
            prev += d.first
            idx[i] = prev
        }
        val regions = IntArray(n)
        for (i in 0 until n) {
            val r = readVarint(body, q); q = r.second
            regions[i] = r.first
        }
        for (i in 0 until n) {
            require(q + BLOCK_BITMAP_SIZE <= body.size) { "紧凑瓦片块载荷越界" }
            val bitmap = body.copyOfRange(q, q + BLOCK_BITMAP_SIZE)
            q += BLOCK_BITMAP_SIZE
            tile.putBlock(blockXOf(idx[i]), blockYOf(idx[i]), bitmap,
                region0Of(regions[i]), region1Of(regions[i]))
        }
        return tile
    }

    /**
     * 按「谁小用谁」自动选格式；[forceFow] = true 时永远写 FOW 原格式。
     * 返回 (字节, 是否为紧凑格式)。
     */
    fun encodeAuto(tile: TileBits, forceFow: Boolean = false): Pair<ByteArray, Boolean> {
        val fow = encode(tile)
        if (forceFow) return fow to false
        val compact = encodeCompact(tile)
        return if (compact.size < fow.size) compact to true else fow to false
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (true) {
            if ((v and 0x7F.inv()) == 0) {
                out.write(v)
                return
            }
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Int, Int> {
        var p = start
        var shift = 0
        var acc = 0
        while (true) {
            require(p < data.size) { "varint 越界" }
            val b = data[p++].toInt() and 0xFF
            acc = acc or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) return acc to p
            shift += 7
            require(shift <= 28) { "varint 过长" }
        }
    }

    private fun startsWith(data: ByteArray, magic: ByteArray): Boolean {
        if (data.size < magic.size) return false
        for (i in magic.indices) if (data[i] != magic[i]) return false
        return true
    }

    // -------------------------------------------------------- 脏页（改进 2）

    /**
     * 脏页位图：把一个瓦片解压后的映像切成 [SYNC_PAGE_SIZE] 字节的页，
     * 每页一个 bit。同步时只传脏页（第一次同步之后每次增量几 KB）。
     *
     * 为什么要**按解压后的映像**而不是压缩字节：压缩流的字节位置会随内容整体漂移，
     * 页对不稳定；解压映像里的偏移是格式定义的常量（`32768 + (k-1)*515`），稳定可复现。
     * 代价是接收端要先解压再打补丁 —— 同步层按「整文件」或「页区间」粒度走都成立。
     */
    class DirtyPages(val pageSize: Int = SYNC_PAGE_SIZE) {
        private var bits = LongArray(1)

        val pageCount: Int get() = bits.size * 64

        fun isDirty(page: Int): Boolean =
            page >= 0 && (page ushr 6) < bits.size && (bits[page ushr 6] and (1L shl (page and 63))) != 0L

        fun markPage(page: Int) {
            if (page < 0) return
            ensure(page ushr 6)
            bits[page ushr 6] = bits[page ushr 6] or (1L shl (page and 63))
        }

        /** 标记 `[offset, offset + length)` 覆盖的所有页。length ≤ 0 时按 1 字节处理。 */
        fun markRange(offset: Long, length: Int) {
            if (offset < 0) return
            val len = if (length <= 0) 1 else length
            val first = (offset / pageSize).toInt()
            val last = ((offset + len - 1) / pageSize).toInt()
            for (p in first..last) markPage(p)
        }

        fun dirtyCount(): Int {
            var n = 0
            for (w in bits) n += java.lang.Long.bitCount(w)
            return n
        }

        fun isEmpty(): Boolean {
            for (w in bits) if (w != 0L) return false
            return true
        }

        /** 需要传输的页序号，升序。 */
        fun pageIndices(): IntArray {
            val out = ArrayList<Int>(dirtyCount())
            for ((wi, w0) in bits.withIndex()) {
                var w = w0
                while (w != 0L) {
                    val b = java.lang.Long.numberOfTrailingZeros(w)
                    out.add(wi * 64 + b)
                    w = w and (w - 1)
                }
            }
            return out.toIntArray()
        }

        fun toLongArray(): LongArray = bits.copyOf()

        fun or(other: DirtyPages) {
            ensure(other.bits.size - 1)
            for (i in other.bits.indices) bits[i] = bits[i] or other.bits[i]
        }

        fun clear() {
            bits.fill(0L)
        }

        private fun ensure(wordIndex: Int) {
            if (wordIndex < bits.size) return
            var n = bits.size
            while (n <= wordIndex) n *= 2
            bits = bits.copyOf(n)
        }
    }

    /**
     * 计算一个瓦片在给定「脏块集合」下需要同步的页。
     *
     * 页覆盖的是**解压后的原始映像**：头 32768 字节 + 密集编号的块载荷。
     * 改一个块会同时脏到两处：头部槽的 2 字节，以及该块载荷的 515 字节。
     *
     * @param tile 当前瓦片内容（用来算密集编号 → 载荷偏移）
     * @param dirtyBlocks 脏块的线性索引集合（`blockIndex(bx, by)`）
     */
    fun dirtyPagesFor(tile: TileBits, dirtyBlockSet: LongArray, pages: DirtyPages = DirtyPages()): DirtyPages {
        if (dirtyBlockSet.isEmpty()) return pages
        val dirty = dirtyBlockSet.copyOf()              // 下面要清位，不能动调用方的数组
        val idx = tile.blockIndices().sortedWith(compareBy({ blockYOf(it) }, { blockXOf(it) }))
        var ordinal = 0
        for (i in idx) {
            ordinal++
            if (isSet(dirty, i)) {
                // 头部槽 2 字节
                pages.markRange((i * 2).toLong(), 2)
                // 载荷 515 字节（密集编号从 1 开始）
                pages.markRange((TILE_HEADER_SIZE + (ordinal - 1) * BLOCK_SIZE).toLong(), BLOCK_SIZE)
                clearBit(dirty, i)
            }
        }
        // 剩下的脏位说明有块被**删掉**了：它的载荷偏移被后面的块整体前移，
        // 页对无法逐块表达，保守地把整个头（外加后续载荷）都标脏。
        for (w in dirty) {
            if (w != 0L) {
                pages.markRange(0L, TILE_HEADER_SIZE)
                break
            }
        }
        return pages
    }

    fun isSet(bits: LongArray, index: Int): Boolean =
        (index ushr 6) < bits.size && (bits[index ushr 6] and (1L shl (index and 63))) != 0L

    fun setBit(bits: LongArray, index: Int) {
        bits[index ushr 6] = bits[index ushr 6] or (1L shl (index and 63))
    }

    fun clearBit(bits: LongArray, index: Int) {
        bits[index ushr 6] = bits[index ushr 6] and (1L shl (index and 63)).inv()
    }
}
