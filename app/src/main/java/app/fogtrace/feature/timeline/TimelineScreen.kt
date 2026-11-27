package app.fogtrace.feature.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fogtrace.FogTraceApp
import app.fogtrace.core.database.TrackPointEntity
import app.fogtrace.core.fog.WebMercator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class DaySummary(
    val dateLabel: String,
    val pointCount: Int,
    val segmentCount: Int,
    val distanceKm: Double,
    val firstTime: String,
    val lastTime: String,
)

@Composable
fun TimelineScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as FogTraceApp
    val recentPoints by app.database.trackDao().observeRecent(5000).collectAsState(initial = emptyList())

    val days = remember(recentPoints) { summarizeByDay(recentPoints) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(0.82f)
            .padding(horizontal = 20.dp),
    ) {
        Text(
            text = "足迹时间轴",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(bottom = 14.dp),
        )

        if (days.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "暂无轨迹记录\n点击地图底部中央按钮即可开始探索",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                items(days, key = { it.dateLabel }) { day ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Timeline rail node
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }

                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = day.dateLabel,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    )
                                    Text(
                                        text = "%.2f km".format(day.distanceKm),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Text(
                                    text = "${day.firstTime} – ${day.lastTime}  ·  ${day.segmentCount} 段行程  ·  ${day.pointCount} 点",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun summarizeByDay(points: List<TrackPointEntity>): List<DaySummary> {
    if (points.isEmpty()) return emptyList()
    val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    return points.groupBy { dayFmt.format(Date(it.timestampMs)) }
        .entries
        .sortedByDescending { it.key }
        .map { (dateLabel, rawPts) ->
            val pts = rawPts.sortedBy { it.timestampMs }
            var distM = 0.0
            for (i in 1 until pts.size) {
                val a = pts[i - 1]
                val b = pts[i]
                if (a.segmentId == b.segmentId) {
                    distM += WebMercator.distanceMeters(a.lat, a.lng, b.lat, b.lng)
                }
            }
            DaySummary(
                dateLabel = dateLabel,
                pointCount = pts.size,
                segmentCount = pts.map { it.segmentId }.distinct().size,
                distanceKm = distM / 1000.0,
                firstTime = timeFmt.format(Date(pts.first().timestampMs)),
                lastTime = timeFmt.format(Date(pts.last().timestampMs)),
            )
        }
}
