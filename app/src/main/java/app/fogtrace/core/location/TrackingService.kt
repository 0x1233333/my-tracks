package app.fogtrace.core.location

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.fogtrace.FogTraceApp
import app.fogtrace.MainActivity
import app.fogtrace.core.database.TrackPointEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Clean foreground location service:
 * - Requests GPS + Network updates
 * - Filters every fix through [TrackFilter] (accuracy, jump/teleport gate, stationary jitter)
 * - Stamps [FogEngine] and persists to Room
 */
class TrackingService : Service(), LocationListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var locationManager: LocationManager
    private lateinit var filter: TrackFilter
    private var flushCounter = 0

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        filter = TrackFilter()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTracking()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                if (!hasLocationPermission()) {
                    TrackingBus.update { it.copy(isRecording = false, lastStatusText = "请先授予位置权限") }
                    stopSelf()
                    return START_NOT_STICKY
                }
                val startedFgs = runCatching {
                    val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    } else {
                        0
                    }
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildNotification("正在后台记录轨迹…"),
                        fgsType,
                    )
                }.isSuccess
                if (!startedFgs) {
                    TrackingBus.update { it.copy(isRecording = false, lastStatusText = "前台服务启动受限，请检查定位/通知权限") }
                    stopSelf()
                    return START_NOT_STICKY
                }
                startTracking()
            }
        }
        return START_STICKY
    }

    private fun startTracking() {
        if (!hasLocationPermission()) {
            TrackingBus.update { it.copy(isRecording = false, lastStatusText = "缺少定位权限") }
            stopSelf()
            return
        }

        scope.launch {
            val app = application as FogTraceApp
            val maxSeg = app.database.trackDao().maxSegmentId() ?: 0L
            filter = TrackFilter(initialSegmentId = maxSeg + 1L)
        }

        try {
            // 1) Immediately seed with best last-known location so UI & recenter respond instantly
            fetchLastKnownLocation(this)?.let { last ->
                TrackingBus.update {
                    it.copy(
                        lastLat = last.latitude,
                        lastLng = last.longitude,
                        lastAccuracyMeters = last.accuracy,
                        lastStatusText = "已获取初始位置 · 精度 ${last.accuracy.toInt()}m",
                    )
                }
            }

            // 2) Register GPS, Network, and (API 31+) FUSED_PROVIDER safely (each guarded against OEM quirks)
            var anyProvider = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    if (locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                        locationManager.requestLocationUpdates(
                            LocationManager.FUSED_PROVIDER,
                            3_000L,
                            2f,
                            this,
                            Looper.getMainLooper(),
                        )
                        anyProvider = true
                    }
                }
            }
            runCatching {
                if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        3_000L,
                        3f,
                        this,
                        Looper.getMainLooper(),
                    )
                    anyProvider = true
                }
            }
            runCatching {
                if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        5_000L,
                        5f,
                        this,
                        Looper.getMainLooper(),
                    )
                    anyProvider = true
                }
            }
            TrackingBus.update {
                it.copy(
                    isRecording = true,
                    lastStatusText = if (anyProvider) "定位中…" else "请开启系统位置服务(GPS)",
                )
            }
        } catch (e: Throwable) {
            TrackingBus.update { it.copy(isRecording = false, lastStatusText = "定位启动失败: ${e.javaClass.simpleName}") }
            stopSelf()
        }
    }

    private fun stopTracking() {
        runCatching { locationManager.removeUpdates(this) }
        val app = application as FogTraceApp
        scope.launch { app.fogEngine.saveDirtyToDisk() }
        TrackingBus.update { it.copy(isRecording = false, lastStatusText = "已停止记录") }
    }

    override fun onLocationChanged(location: Location) {
        val raw = RawFix(
            lat = location.latitude,
            lng = location.longitude,
            accuracyMeters = location.accuracy,
            timestampMs = location.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
            altitudeMeters = location.altitude,
            speedMps = location.speed,
        )

        val decision = filter.process(raw)
        when (decision) {
            is FilterDecision.Reject -> {
                // Still update lastLat/lastLng for the blue dot & recenter button
                TrackingBus.update {
                    it.copy(
                        lastLat = raw.lat,
                        lastLng = raw.lng,
                        lastAccuracyMeters = raw.accuracyMeters,
                        rejectedCount = it.rejectedCount + 1,
                        lastStatusText = "精度 ${raw.accuracyMeters.toInt()}m (${decision.reason})",
                    )
                }
            }
            is FilterDecision.Accept -> {
                val app = application as FogTraceApp
                scope.launch {
                    val prev = decision.connectFrom
                    if (prev != null) {
                        app.fogEngine.stampSegment(prev.lat, prev.lng, raw.lat, raw.lng)
                    } else {
                        app.fogEngine.stampPoint(raw.lat, raw.lng)
                    }
                    app.database.trackDao().insert(
                        TrackPointEntity(
                            segmentId = decision.segmentId,
                            timestampMs = raw.timestampMs,
                            lat = raw.lat,
                            lng = raw.lng,
                            accuracyMeters = raw.accuracyMeters,
                            altitudeMeters = raw.altitudeMeters,
                            speedMps = raw.speedMps,
                        ),
                    )
                    if (++flushCounter % 10 == 0) {
                        app.fogEngine.saveDirtyToDisk()
                    }
                }
                TrackingBus.update {
                    it.copy(
                        isRecording = true,
                        lastLat = raw.lat,
                        lastLng = raw.lng,
                        lastAccuracyMeters = raw.accuracyMeters,
                        acceptedCount = it.acceptedCount + 1,
                        lastStatusText = if (decision.brokeSegment) "检测到跳点，已断段重锚" else "记录中 · 精度 ${raw.accuracyMeters.toInt()}m",
                    )
                }
            }
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "轨迹记录",
                NotificationManager.IMPORTANCE_LOW,
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("迹雾正在记录足迹")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    override fun onDestroy() {
        stopTracking()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "fogtrace_tracking"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_START = "app.fogtrace.ACTION_START"
        const val ACTION_STOP = "app.fogtrace.ACTION_STOP"

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, TrackingService::class.java).setAction(ACTION_START)
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { e ->
                TrackingBus.update {
                    it.copy(isRecording = false, lastStatusText = "后台定位受限: ${e.javaClass.simpleName}")
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        @Suppress("MissingPermission")
        fun fetchLastKnownLocation(context: Context): Location? {
            val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (!fine && !coarse) return null
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
            var best: Location? = null
            for (p in providers) {
                val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (best == null || loc.time > best.time) best = loc
            }
            return best
        }
    }
}
