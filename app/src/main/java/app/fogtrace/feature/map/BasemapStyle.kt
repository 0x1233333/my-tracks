package app.fogtrace.feature.map

/**
 * Multi-basemap catalog for MapLibre (no API keys required).
 */
enum class BasemapStyle(
    val displayName: String,
    val styleUri: String?,
    val rasterUrl: String? = null,
) {
    LIBERTY_LIGHT(
        displayName = "标准矢量",
        styleUri = "https://tiles.openfreemap.org/styles/liberty",
    ),
    POSITRON_MINIMAL(
        displayName = "极简浅色",
        styleUri = "https://tiles.openfreemap.org/styles/positron",
    ),
    DARK_MATTER(
        displayName = "暗夜矢量",
        styleUri = "https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json",
    ),
    SATELLITE(
        displayName = "卫星影像",
        styleUri = null,
        rasterUrl = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
    );

    fun toStyleJson(): String? {
        val url = rasterUrl ?: return null
        return """
        {
          "version": 8,
          "sources": {
            "satellite-src": {
              "type": "raster",
              "tiles": ["$url"],
              "tileSize": 256,
              "maxzoom": 19
            }
          },
          "layers": [
            {
              "id": "satellite-layer",
              "type": "raster",
              "source": "satellite-src"
            }
          ]
        }
        """.trimIndent()
    }
}
