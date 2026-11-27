package app.fogtrace.feature.passport

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fogtrace.FogTraceApp
import app.fogtrace.core.geo.PassportStats
import app.fogtrace.ui.theme.AccentCyan
import app.fogtrace.ui.theme.AccentEmerald
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val EARTH_LAND_AREA_KM2 = 148_940_000.0

@OptIn(ExperimentalLayoutApi::class)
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

    val worldPct = (stats.areaKm2 / EARTH_LAND_AREA_KM2) * 100.0

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(0.82f)
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item {
            Text(
                text = "探索护照",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            )
        }

        // Hero Rank Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(AccentCyan, AccentEmerald))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("LV", color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            Text("${stats.level}", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "%.2f km²".format(stats.areaKm2),
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        )
                        Text(
                            text = "全球陆地占比 %.6f%%".format(worldPct),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "已点亮 ${stats.tileCount} 个区域瓦片",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        // 3-column pill stats
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatPill("省份", stats.provinces.size, Modifier.weight(1f))
                StatPill("城市", stats.cities.size, Modifier.weight(1f))
                StatPill("区县", stats.districts.size, Modifier.weight(1f))
            }
        }

        if (stats.provinces.isNotEmpty()) {
            item {
                Text(
                    text = "已解锁省级行政区",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stats.provinces.forEach { prov ->
                        SuggestionChip(
                            onClick = {},
                            label = { Text(prov) },
                            shape = RoundedCornerShape(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatPill(label: String, value: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "$value",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
