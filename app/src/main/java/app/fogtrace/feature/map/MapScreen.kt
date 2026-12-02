package app.fogtrace.feature.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.fogtrace.FogTraceApp
import app.fogtrace.core.location.TrackingBus
import app.fogtrace.core.location.TrackingService
import app.fogtrace.ui.components.GlassCircleButton
import app.fogtrace.ui.components.GlassSurface
import app.fogtrace.ui.theme.AccentCyan
import app.fogtrace.ui.theme.AccentEmerald
import app.fogtrace.ui.theme.RecordCoral
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.sqrt

private const val FOG_SOURCE_ID = "fogtrace-fog-source"
private const val FOG_LAYER_ID = "fogtrace-fog-layer"
private const val TRACK_SOURCE_ID = "fogtrace-track-source"
private const val TRACK_LAYER_ID = "fogtrace-track-layer"
private const val USER_DOT_SOURCE_ID = "fogtrace-user-dot-source"
private const val USER_DOT_HALO_LAYER_ID = "fogtrace-user-dot-halo"
private const val USER_DOT_CORE_LAYER_ID = "fogtrace-user-dot-core"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    onOpenPassport: () -> Unit,
    onOpenTimeline: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext as FogTraceApp
    val lifecycleOwner = LocalLifecycleOwner.current

    val tracking by TrackingBus.state.collectAsState()
    val fogVersion by app.fogEngine.version.collectAsState()
    val recentPoints by app.database.trackDao().observeRecent(3000).collectAsState(initial = emptyList())

    var basemap by remember { mutableStateOf(BasemapStyle.LIBERTY_LIGHT) }
    var fogVisible by remember { mutableStateOf(true) }
    var showBasemapSheet by remember { mutableStateOf(false) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }

    val exploredAreaKm2 = remember(fogVersion) { app.fogEngine.exploredAreaKm2() }
    val explorerLevel = remember(exploredAreaKm2) {
        (1 + sqrt(exploredAreaKm2.coerceAtLeast(0.0) * 2.0).toInt()).coerceIn(1, 999)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        val ok = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (ok) {
            TrackingService.fetchLastKnownLocation(context)?.let { loc ->
                TrackingBus.update {
                    it.copy(lastLat = loc.latitude, lastLng = loc.longitude, lastAccuracyMeters = loc.accuracy)
                }
                mapRef?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(loc.latitude, loc.longitude), 15.5))
            }
            TrackingService.start(context)
        }
    }

    // Seed last-known location immediately on map open if permission already granted
    LaunchedEffect(Unit) {
        TrackingService.fetchLastKnownLocation(context)?.let { loc ->
            TrackingBus.update {
                if (it.lastLat == null) {
                    it.copy(lastLat = loc.latitude, lastLng = loc.longitude, lastAccuracyMeters = loc.accuracy)
                } else it
            }
        }
    }

    val mapView = remember {
        MapView(context).apply { onCreate(null) }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun applyFogLayer(style: Style, version: Long, visible: Boolean) {
        style.removeLayer(FOG_LAYER_ID)
        style.removeSource(FOG_SOURCE_ID)
        val tileSet = TileSet("2.2.0", app.tileServer.tileUrlTemplate(version)).apply {
            minZoom = 0f
            maxZoom = 18f
        }
        style.addSource(RasterSource(FOG_SOURCE_ID, tileSet, 256))
        val layer = RasterLayer(FOG_LAYER_ID, FOG_SOURCE_ID).withProperties(
            PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE),
            PropertyFactory.rasterFadeDuration(0f),
        )
        style.addLayer(layer)
    }

    fun buildTrackGeoJson(points: List<app.fogtrace.core.database.TrackPointEntity>): FeatureCollection {
        if (points.isEmpty()) return FeatureCollection.fromFeatures(emptyList())
        // Group strictly by segmentId so disconnected / jump-broken segments NEVER connect with a straight line!
        val features = points
            .groupBy { it.segmentId }
            .values
            .mapNotNull { seg ->
                val ordered = seg.sortedBy { it.timestampMs }
                if (ordered.size < 2) return@mapNotNull null
                val coords = ordered.map { Point.fromLngLat(it.lng, it.lat) }
                Feature.fromGeometry(LineString.fromLngLats(coords))
            }
        return FeatureCollection.fromFeatures(features)
    }

    fun applyTrackLayer(style: Style, points: List<app.fogtrace.core.database.TrackPointEntity>) {
        val fc = buildTrackGeoJson(points)
        val existing = style.getSourceAs<GeoJsonSource>(TRACK_SOURCE_ID)
        if (existing != null) {
            existing.setGeoJson(fc)
        } else {
            style.addSource(GeoJsonSource(TRACK_SOURCE_ID, fc))
            style.addLayer(
                LineLayer(TRACK_LAYER_ID, TRACK_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor("#38BDF8"),
                    PropertyFactory.lineWidth(3.5f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                ),
            )
        }
    }

    fun applyUserDotLayer(style: Style, lat: Double?, lng: Double?) {
        val fc = if (lat != null && lng != null) {
            FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(lng, lat)))
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }
        val existing = style.getSourceAs<GeoJsonSource>(USER_DOT_SOURCE_ID)
        if (existing != null) {
            existing.setGeoJson(fc)
        } else {
            style.addSource(GeoJsonSource(USER_DOT_SOURCE_ID, fc))
            style.addLayer(
                CircleLayer(USER_DOT_HALO_LAYER_ID, USER_DOT_SOURCE_ID).withProperties(
                    PropertyFactory.circleRadius(10f),
                    PropertyFactory.circleColor("#FFFFFF"),
                    PropertyFactory.circleOpacity(0.95f),
                ),
            )
            style.addLayer(
                CircleLayer(USER_DOT_CORE_LAYER_ID, USER_DOT_SOURCE_ID).withProperties(
                    PropertyFactory.circleRadius(6.5f),
                    PropertyFactory.circleColor("#0EA5E9"),
                ),
            )
        }
    }

    fun loadBasemap(map: MapLibreMap, target: BasemapStyle) {
        val builder = target.styleUri?.let { Style.Builder().fromUri(it) }
            ?: Style.Builder().fromJson(target.toStyleJson()!!)
        map.setStyle(builder) { style ->
            applyFogLayer(style, app.fogEngine.version.value, fogVisible)
            applyTrackLayer(style, recentPoints)
            applyUserDotLayer(style, tracking.lastLat, tracking.lastLng)
        }
    }

    LaunchedEffect(fogVersion, fogVisible, mapRef) {
        val style = mapRef?.style ?: return@LaunchedEffect
        if (style.isFullyLoaded) {
            applyFogLayer(style, fogVersion, fogVisible)
        }
    }

    LaunchedEffect(recentPoints, mapRef) {
        val style = mapRef?.style ?: return@LaunchedEffect
        if (style.isFullyLoaded) {
            applyTrackLayer(style, recentPoints)
        }
    }

    LaunchedEffect(tracking.lastLat, tracking.lastLng, mapRef) {
        val style = mapRef?.style ?: return@LaunchedEffect
        if (style.isFullyLoaded) {
            applyUserDotLayer(style, tracking.lastLat, tracking.lastLng)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 100% edge-to-edge full-screen map
        AndroidView(
            factory = {
                mapView.getMapAsync { map ->
                    mapRef = map
                    map.uiSettings.isAttributionEnabled = false
                    map.uiSettings.isLogoEnabled = false
                    map.cameraPosition = CameraPosition.Builder()
                        .target(LatLng(31.2304, 121.4737))
                        .zoom(11.0)
                        .build()
                    loadBasemap(map, basemap)
                }
                mapView
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Top-Left: Fog-of-World style Explorer Badge Pill (tap -> Passport)
        GlassSurface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 16.dp, top = 12.dp),
            shape = RoundedCornerShape(28.dp),
            onClick = onOpenPassport,
        ) {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 16.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(AccentCyan, AccentEmerald))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "$explorerLevel",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "%.2f km²".format(exploredAreaKm2),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        if (tracking.isRecording) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(RecordCoral),
                            )
                        }
                    }
                    Text(
                        text = "Lv.$explorerLevel · 探索护照",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Top-Right: Apple-Maps style unified vertical glass toolbar
        GlassSurface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(end = 16.dp, top = 12.dp),
            shape = RoundedCornerShape(22.dp),
        ) {
            Column(
                modifier = Modifier.width(44.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IconButton(onClick = { showBasemapSheet = true }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Layers, contentDescription = "底图", modifier = Modifier.size(20.dp))
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                )
                IconButton(onClick = { fogVisible = !fogVisible }, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = if (fogVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        contentDescription = "迷雾开关",
                        tint = if (fogVisible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                )
                IconButton(
                    onClick = {
                        val hasPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                        ) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ) == PackageManager.PERMISSION_GRANTED
                        if (!hasPerm) {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            )
                            return@IconButton
                        }
                        val fresh = TrackingService.fetchLastKnownLocation(context)
                        val lat = tracking.lastLat ?: fresh?.latitude
                        val lng = tracking.lastLng ?: fresh?.longitude
                        if (lat != null && lng != null) {
                            TrackingBus.update { it.copy(lastLat = lat, lastLng = lng) }
                            mapRef?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), 15.5))
                        } else if (!tracking.isRecording) {
                            TrackingService.start(context)
                        }
                    },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.MyLocation, contentDescription = "定位", modifier = Modifier.size(20.dp))
                }
            }
        }

        // Bottom Floating Dock: [Passport] [Timeline]  (( REC ))  [Settings]
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GlassCircleButton(
                icon = Icons.Filled.Public,
                contentDescription = "护照",
                onClick = onOpenPassport,
                size = 48.dp,
            )

            GlassCircleButton(
                icon = Icons.Filled.Timeline,
                contentDescription = "时间轴",
                onClick = onOpenTimeline,
                size = 48.dp,
            )

            RecordPulseButton(
                isRecording = tracking.isRecording,
                onClick = {
                    if (tracking.isRecording) {
                        TrackingService.stop(context)
                    } else {
                        val hasPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                        ) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ) == PackageManager.PERMISSION_GRANTED
                        if (hasPerm) {
                            TrackingService.start(context)
                        } else {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            )
                        }
                    }
                },
            )

            GlassCircleButton(
                icon = Icons.Filled.Settings,
                contentDescription = "设置",
                onClick = onOpenSettings,
                size = 48.dp,
            )
        }
    }

    if (showBasemapSheet) {
        ModalBottomSheet(
            onDismissRequest = { showBasemapSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            BasemapPickerSheetContent(
                selected = basemap,
                onSelect = { style ->
                    basemap = style
                    showBasemapSheet = false
                    mapRef?.let { loadBasemap(it, style) }
                },
            )
        }
    }
}

@Composable
private fun RecordPulseButton(
    isRecording: Boolean,
    onClick: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "rec_pulse")
    val pulseScale by infinite.animateFloat(
        initialValue = 1f,
        targetValue = if (isRecording) 1.24f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_scale",
    )

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(76.dp)) {
        if (isRecording) {
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .scale(pulseScale)
                    .clip(CircleShape)
                    .background(RecordCoral.copy(alpha = 0.28f)),
            )
        }
        Surface(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            shape = CircleShape,
            color = if (isRecording) RecordCoral else MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            border = BorderStroke(
                width = 2.dp,
                color = if (isRecording) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.primary,
            ),
            shadowElevation = 10.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (isRecording) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.White),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Explore,
                        contentDescription = "开始记录",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BasemapPickerSheetContent(
    selected: BasemapStyle,
    onSelect: (BasemapStyle) -> Unit,
) {
    val previewColors = mapOf(
        BasemapStyle.LIBERTY_LIGHT to listOf(Color(0xFFE2E8F0), Color(0xFF93C5FD)),
        BasemapStyle.POSITRON_MINIMAL to listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1)),
        BasemapStyle.DARK_MATTER to listOf(Color(0xFF0F172A), Color(0xFF1E293B)),
        BasemapStyle.SATELLITE to listOf(Color(0xFF14532D), Color(0xFF0C4A6E)),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("地图样式", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasemapStyle.entries.take(2).forEach { style ->
                BasemapCard(
                    style = style,
                    selected = style == selected,
                    colors = previewColors[style] ?: listOf(Color.Gray, Color.DarkGray),
                    onClick = { onSelect(style) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasemapStyle.entries.drop(2).forEach { style ->
                BasemapCard(
                    style = style,
                    selected = style == selected,
                    colors = previewColors[style] ?: listOf(Color.Gray, Color.DarkGray),
                    onClick = { onSelect(style) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun BasemapCard(
    style: BasemapStyle,
    selected: Boolean,
    colors: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(84.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(colors))
                .padding(12.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).size(20.dp),
                )
            }
            Text(
                text = style.displayName,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (style == BasemapStyle.DARK_MATTER || style == BasemapStyle.SATELLITE) Color.White else Color(0xFF0F172A),
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
    }
}
