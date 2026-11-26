package app.fogtrace

import android.app.Application
import app.fogtrace.core.database.FogTraceDatabase
import app.fogtrace.core.fog.FogEngine
import app.fogtrace.core.fog.FogImporter
import app.fogtrace.core.geo.GeoIndex
import app.fogtrace.feature.map.FogTileServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import java.io.File

class FogTraceApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: FogTraceDatabase
        private set

    lateinit var fogEngine: FogEngine
        private set

    lateinit var fogImporter: FogImporter
        private set

    lateinit var geoIndex: GeoIndex
        private set

    lateinit var tileServer: FogTileServer
        private set

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        database = FogTraceDatabase.get(this)
        fogEngine = FogEngine(File(filesDir, "fog_tiles"))
        fogImporter = FogImporter(fogEngine)
        geoIndex = GeoIndex(this)
        tileServer = FogTileServer(fogEngine)
        tileServer.start()

        appScope.launch {
            fogEngine.loadFromDisk()
        }
    }

    override fun onTerminate() {
        tileServer.stop()
        super.onTerminate()
    }
}
