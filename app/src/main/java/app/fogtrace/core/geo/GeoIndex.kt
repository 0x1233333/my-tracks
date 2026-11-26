package app.fogtrace.core.geo

import android.content.Context
import app.fogtrace.core.fog.WebMercator
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.sqrt

data class AdminRegion(
    val adcode: String,
    val level: Int, // 1 = province, 3 = district
    val province: String,
    val city: String,
    val district: String,
    val lat: Double,
    val lng: Double,
    val z9Key: Long,
)

data class PassportStats(
    val areaKm2: Double = 0.0,
    val level: Int = 1,
    val tileCount: Int = 0,
    val provinces: List<String> = emptyList(),
    val cities: List<String> = emptyList(),
    val districts: List<String> = emptyList(),
)

/**
 * Offline geographic index backed by `assets/admin_cn.tsv`.
 */
class GeoIndex(private val context: Context) {
    @Volatile
    private var cnRegions: List<AdminRegion>? = null

    fun ensureLoaded(): List<AdminRegion> {
        cnRegions?.let { return it }
        synchronized(this) {
            cnRegions?.let { return it }
            val list = ArrayList<AdminRegion>(3800)
            runCatching {
                context.assets.open("admin_cn.tsv").use { stream ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                        lines.drop(1).forEach { line ->
                            val cols = line.split('\t')
                            if (cols.size >= 7) {
                                val lat = cols[5].toDoubleOrNull() ?: return@forEach
                                val lng = cols[6].toDoubleOrNull() ?: return@forEach
                                val tx = WebMercator.lngToGlobalCellX(lng) ushr 12
                                val ty = WebMercator.latToGlobalCellY(lat) ushr 12
                                list.add(
                                    AdminRegion(
                                        adcode = cols[0],
                                        level = cols[1].toIntOrNull() ?: 3,
                                        province = cols[2],
                                        city = cols[3],
                                        district = cols[4],
                                        lat = lat,
                                        lng = lng,
                                        z9Key = WebMercator.tileKey(tx, ty),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            cnRegions = list
            return list
        }
    }

    fun computePassport(areaKm2: Double, exploredTileKeys: Set<Long>): PassportStats {
        val regions = ensureLoaded()
        val provinces = LinkedHashSet<String>()
        val cities = LinkedHashSet<String>()
        val districts = LinkedHashSet<String>()

        for (r in regions) {
            if (r.z9Key in exploredTileKeys) {
                if (r.province.isNotBlank()) provinces.add(r.province)
                if (r.city.isNotBlank()) cities.add("${r.province} · ${r.city}")
                if (r.district.isNotBlank()) districts.add("${r.city.ifBlank { r.province }} · ${r.district}")
            }
        }

        val level = (1 + sqrt(areaKm2.coerceAtLeast(0.0) * 2.0).toInt()).coerceIn(1, 999)
        return PassportStats(
            areaKm2 = areaKm2,
            level = level,
            tileCount = exploredTileKeys.size,
            provinces = provinces.toList(),
            cities = cities.toList(),
            districts = districts.toList(),
        )
    }
}
