package app.fogtrace.core.fog

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import app.fogtrace.core.database.TrackDao
import app.fogtrace.core.database.TrackPointEntity
import app.fogtrace.core.fog.legacy.FogBitmapFormat
import app.fogtrace.core.fog.legacy.FowFormat
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ImportResult(
    val filesScanned: Int = 0,
    val tilesImported: Int = 0,
    val cellsAdded: Long = 0L,
    val tracksImported: Int = 0,
    val errors: Int = 0,
)

/**
 * Unified importer for:
 * - Fog of World (FoW) native sync tile files
 * - Legacy FogTimeline `.fgb` (FGB1) tile files
 * - `.zip` archives containing either of the above
 */
class FogImporter(private val fogEngine: FogEngine) {

    fun importBytes(
        fileName: String,
        bytes: ByteArray,
        context: Context? = null,
        trackDao: TrackDao? = null,
    ): ImportResult {
        if (bytes.size < 16) return ImportResult(filesScanned = 1, errors = 1)

        // Check SQLite magic ("SQLite format 3\0") -> legacy fogtimeline.db tracks!
        if (isSqliteHeader(bytes) && context != null && trackDao != null) {
            return importLegacySqlite(context, bytes, trackDao)
        }

        // Check ZIP magic ("PK\x03\x04")
        if (bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            return importZip(bytes.inputStream(), context, trackDao)
        }

        // Check FGB1 magic ("FGB1")
        if (bytes[0] == FogBitmapFormat.MAGIC[0] &&
            bytes[1] == FogBitmapFormat.MAGIC[1] &&
            bytes[2] == FogBitmapFormat.MAGIC[2] &&
            bytes[3] == FogBitmapFormat.MAGIC[3]
        ) {
            return runCatching {
                val tile = FogBitmapFormat.decode(bytes)
                val added = fogEngine.mergeLegacyTile(tile)
                ImportResult(filesScanned = 1, tilesImported = 1, cellsAdded = added.toLong())
            }.getOrElse {
                ImportResult(filesScanned = 1, errors = 1)
            }
        }

        // Otherwise try FoW native format (decodes tileId from filename)
        val baseName = fileName.substringAfterLast('/')
        return runCatching {
            val tile = FowFormat.decodeNamed(bytes, baseName)
            val added = fogEngine.mergeLegacyTile(tile)
            ImportResult(filesScanned = 1, tilesImported = 1, cellsAdded = added.toLong())
        }.getOrElse {
            ImportResult(filesScanned = 1, errors = 1)
        }
    }

    private fun isSqliteHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        for (i in magic.indices) if (bytes[i] != magic[i]) return false
        return true
    }

    private fun importLegacySqlite(context: Context, bytes: ByteArray, trackDao: TrackDao): ImportResult {
        val tmp = File(context.cacheDir, "legacy_import_${System.currentTimeMillis()}.db")
        return try {
            tmp.writeBytes(bytes)
            val db = SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READONLY)
            val imported = ArrayList<TrackPointEntity>(2048)
            var cellsAdded = 0L
            db.use { sqlite ->
                val cursor = sqlite.rawQuery(
                    "SELECT ts, lat_e7, lon_e7, acc_dm, spd_cms, alt_m, session_id FROM track_points ORDER BY ts ASC",
                    null,
                )
                cursor.use { c ->
                    var prevLat = Double.NaN
                    var prevLng = Double.NaN
                    var prevSeg = -1L
                    var prevTs = -1L
                    while (c.moveToNext()) {
                        val ts = c.getLong(0)
                        val lat = c.getInt(1) / 1e7
                        val lng = c.getInt(2) / 1e7
                        val acc = if (c.isNull(3)) 15f else c.getInt(3) / 10f
                        val spd = if (c.isNull(4)) 0f else c.getInt(4) / 100f
                        val alt = if (c.isNull(5)) 0.0 else c.getDouble(5)
                        val seg = if (c.isNull(6)) 1L else c.getLong(6).coerceAtLeast(1L)

                        imported.add(
                            TrackPointEntity(
                                segmentId = seg,
                                timestampMs = ts,
                                lat = lat,
                                lng = lng,
                                accuracyMeters = acc,
                                altitudeMeters = alt,
                                speedMps = spd,
                            ),
                        )

                        // Stamp fog safely (break on >300 km/h jump or different session)
                        val canConnect = !prevLat.isNaN() && seg == prevSeg && (ts - prevTs) in 1..300_000L &&
                            WebMercator.distanceMeters(prevLat, prevLng, lat, lng) < 5_000.0
                        cellsAdded += if (canConnect) {
                            fogEngine.stampSegment(prevLat, prevLng, lat, lng).toLong()
                        } else {
                            fogEngine.stampPoint(lat, lng).toLong()
                        }
                        prevLat = lat
                        prevLng = lng
                        prevSeg = seg
                        prevTs = ts
                    }
                }
            }
            if (imported.isNotEmpty()) {
                runBlocking {
                    imported.chunked(500).forEach { batch -> trackDao.insertAll(batch) }
                }
            }
            fogEngine.saveDirtyToDisk()
            ImportResult(filesScanned = 1, cellsAdded = cellsAdded, tracksImported = imported.size)
        } catch (_: Throwable) {
            ImportResult(filesScanned = 1, errors = 1)
        } finally {
            tmp.delete()
        }
    }

    fun importZip(
        input: InputStream,
        context: Context? = null,
        trackDao: TrackDao? = null,
    ): ImportResult {
        var scanned = 0
        var imported = 0
        var cells = 0L
        var tracks = 0
        var errors = 0

        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) continue
                val data = zis.readBytes()
                val sub = importBytes(entry.name, data, context, trackDao)
                scanned += sub.filesScanned
                imported += sub.tilesImported
                cells += sub.cellsAdded
                tracks += sub.tracksImported
                errors += sub.errors
            }
        }
        fogEngine.saveDirtyToDisk()
        return ImportResult(scanned, imported, cells, tracks, errors)
    }

    fun importUri(
        context: Context,
        uri: Uri,
        displayName: String = "",
        trackDao: TrackDao? = null,
    ): ImportResult {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return ImportResult(filesScanned = 1, errors = 1)
        val result = importBytes(displayName.ifBlank { uri.lastPathSegment ?: "" }, bytes, context, trackDao)
        fogEngine.saveDirtyToDisk()
        return result
    }

    /**
     * Recursively scan a SAF folder (e.g. Fog of World `Sync/` or legacy `fog/` + `fogtimeline.db`)
     * and batch-import all FoW tiles, `.fgb` tiles, `.db` tracks, and `.zip` archives.
     */
    fun importDocumentTree(
        context: Context,
        treeUri: Uri,
        trackDao: TrackDao? = null,
        onProgress: ((scanned: Int, imported: Int) -> Unit)? = null,
    ): ImportResult {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var scanned = 0
        var imported = 0
        var cells = 0L
        var tracks = 0
        var errors = 0

        fun walk(parentDocId: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0)
                    val name = cursor.getString(1) ?: ""
                    val mime = cursor.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(docId)
                    } else {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val bytes = context.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                        if (bytes != null) {
                            val sub = importBytes(name, bytes, context, trackDao)
                            scanned += sub.filesScanned
                            imported += sub.tilesImported
                            cells += sub.cellsAdded
                            tracks += sub.tracksImported
                            errors += sub.errors
                        } else {
                            scanned++
                            errors++
                        }
                        onProgress?.invoke(scanned, imported)
                    }
                }
            }
        }

        walk(rootDocId)
        fogEngine.saveDirtyToDisk()
        return ImportResult(scanned, imported, cells, tracks, errors)
    }
}
