package app.fogtrace.feature.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.fogtrace.FogTraceApp
import app.fogtrace.core.location.TrackingBus
import app.fogtrace.core.location.TrackingService
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

private const val FOG_SOURCE_ID = "fogtrace-fog-source"
private const val FOG_LAYER_ID = "fogtrace-fog-layer"

@Composable
fun MapScreen(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext as FogTraceApp
    val lifecycleOwner = LocalLifecycleOwner.current

    val tracking by TrackingBus.state.collectAsState()
    val fogVersion by app.fogEngine.version.collectAsState()

    var basemap by remember { mutableStateOf(BasemapStyle.LIBERTY_LIGHT) }
    var fogVisible by remember { mutableStateOf(true) }
    var showBasemapMenu by remember { mutableStateOf(false) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }

    val exploredAreaKm2 = remember(fogVersion) { app.fogEngine.exploredAreaKm2() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            TrackingService.start(context)
        }
    }

    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
        }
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
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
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

    fun loadBasemap(map: MapLibreMap, target: BasemapStyle) {
        val builder = target.styleUri?.let { Style.Builder().fromUri(it) }
            ?: Style.Builder().fromJson(target.toStyleJson()!!)
        map.setStyle(builder) { style ->
            applyFogLayer(style, app.fogEngine.version.value, fogVisible)
        }
    }

    // Refresh native fog layer whenever fogVersion or fogVisible changes
    LaunchedEffect(fogVersion, fogVisible, mapRef) {
        val style = mapRef?.style ?: return@LaunchedEffect
        if (style.isFullyLoaded) {
            applyFogLayer(style, fogVersion, fogVisible)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                mapView.getMapAsync { map ->
                    mapRef = map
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

        // Top floating status pill
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp),
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "已探索 %.3f km²".format(exploredAreaKm2),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "·",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = tracking.lastStatusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Right-side floating controls (Basemap switcher, Fog toggle, Recenter)
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Box {
                SmallFloatingActionButton(
                    onClick = { showBasemapMenu = true },
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                ) {
                    Icon(Icons.Filled.Layers, contentDescription = "切换底图")
                }
                DropdownMenu(
                    expanded = showBasemapMenu,
                    onDismissRequest = { showBasemapMenu = false },
                ) {
                    BasemapStyle.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.displayName) },
                            onClick = {
                                basemap = option
                                showBasemapMenu = false
                                mapRef?.let { loadBasemap(it, option) }
                            },
                        )
                    }
                }
            }

            SmallFloatingActionButton(
                onClick = { fogVisible = !fogVisible },
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            ) {
                Icon(
                    imageVector = if (fogVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                    contentDescription = "显示/隐藏迷雾",
                )
            }

            SmallFloatingActionButton(
                onClick = {
                    val lat = tracking.lastLat ?: return@SmallFloatingActionButton
                    val lng = tracking.lastLng ?: return@SmallFloatingActionButton
                    mapRef?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), 15.0))
                },
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = "回到当前位置")
            }
        }

        // Bottom primary action: Start / Stop recording
        ExtendedFloatingActionButton(
            onClick = {
                if (tracking.isRecording) {
                    TrackingService.stop(context)
                } else {
                    val hasFine = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasFine) {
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
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp),
            containerColor = if (tracking.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            contentColor = if (tracking.isRecording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
            icon = {
                Icon(
                    imageVector = if (tracking.isRecording) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = null,
                )
            },
            text = { Text(if (tracking.isRecording) "停止记录" else "开始记录") },
        )
    }
}
