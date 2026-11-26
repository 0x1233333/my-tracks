package app.fogtrace.core.fog

import android.content.Context
import android.net.Uri
import app.fogtrace.core.fog.legacy.FogBitmapFormat
import app.fogtrace.core.fog.legacy.FowFormat
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ImportResult(
    val filesScanned: Int = 0,
    val tilesImported: Int = 0,
    val cellsAdded: Long = 0L,
    val errors: Int = 0,
)

/**
 * Unified importer for:
 * - Fog of World (FoW) native sync tile files
 * - Legacy FogTimeline `.fgb` (FGB1) tile files
 * - `.zip` archives containing either of the above
 */
class FogImporter(private val fogEngine: FogEngine) {

    fun importBytes(fileName: String, bytes: ByteArray): ImportResult {
        if (bytes.size < 4) return ImportResult(filesScanned = 1, errors = 1)

        // Check ZIP magic ("PK\x03\x04")
        if (bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            return importZip(bytes.inputStream())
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

    fun importZip(input: InputStream): ImportResult {
        var scanned = 0
        var imported = 0
        var cells = 0L
        var errors = 0

        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) continue
                val data = zis.readBytes()
                val sub = importBytes(entry.name, data)
                scanned += sub.filesScanned
                imported += sub.tilesImported
                cells += sub.cellsAdded
                errors += sub.errors
            }
        }
        fogEngine.saveDirtyToDisk()
        return ImportResult(scanned, imported, cells, errors)
    }

    fun importUri(context: Context, uri: Uri, displayName: String = ""): ImportResult {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return ImportResult(filesScanned = 1, errors = 1)
        val result = importBytes(displayName.ifBlank { uri.lastPathSegment ?: "" }, bytes)
        fogEngine.saveDirtyToDisk()
        return result
    }
}
