package app.fogtrace.feature.passport

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fogtrace.FogTraceApp
import app.fogtrace.core.geo.PassportStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PassportScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as FogTraceApp
    val fogVersion by app.fogEngine.version.collectAsState()

    var stats by remember { mutableStateOf(PassportStats()) }

    LaunchedEffect(fogVersion) {
        stats = withContext(Dispatchers.IO) {
            val area = app.fogEngine.exploredAreaKm2()
            val keys = app.fogEngine.allTileKeys().toHashSet()
            app.geoIndex.computePassport(area, keys)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
    ) {
        item {
            Text(text = "探索护照", style = MaterialTheme.typography.headlineMedium)
        }

        item {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Lv.${stats.level}",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "已探索面积 %.2f km²  ·  覆盖 ${stats.tileCount} 个区域瓦片".format(stats.areaKm2),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatBadge("省份", stats.provinces.size)
                        StatBadge("城市", stats.cities.size)
                        StatBadge("区县", stats.districts.size)
                    }
                }
            }
        }

        if (stats.provinces.isNotEmpty()) {
            item {
                Text(
                    text = "已解锁省级行政区 (${stats.provinces.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(stats.provinces) { prov ->
                ListItem(headlineContent = { Text(prov) })
            }
        }
    }
}

@Composable
private fun StatBadge(label: String, value: Int) {
    Column {
        Text(text = "$value", style = MaterialTheme.typography.titleLarge)
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
