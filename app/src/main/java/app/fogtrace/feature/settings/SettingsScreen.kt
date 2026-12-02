package app.fogtrace.feature.settings

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fogtrace.BuildConfig
import app.fogtrace.FogTraceApp
import app.fogtrace.core.sync.WebDavConfig
import app.fogtrace.core.sync.WebDavSyncClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as FogTraceApp
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("fogtrace_prefs", Context.MODE_PRIVATE) }

    var importStatus by remember { mutableStateOf("支持世界迷雾（FoW）备份、旧版 .fgb 或 .zip 压缩包") }
    var isImporting by remember { mutableStateOf(false) }

    var webDavUrl by remember { mutableStateOf(prefs.getString("webdav_url", "") ?: "") }
    var webDavUser by remember { mutableStateOf(prefs.getString("webdav_user", "") ?: "") }
    var webDavPass by remember { mutableStateOf(prefs.getString("webdav_pass", "") ?: "") }
    var syncStatus by remember { mutableStateOf("未配置") }
    var isSyncing by remember { mutableStateOf(false) }

    var fogAlpha by remember { mutableFloatStateOf(((app.fogEngine.fogColorArgb ushr 24) and 0xFF) / 255f) }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        isImporting = true
        importStatus = "正在扫描文件夹…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                app.fogImporter.importDocumentTree(context, treeUri) { scanned, imported ->
                    if (scanned % 10 == 0) {
                        importStatus = "已扫描 $scanned 个文件，导入 $imported 张瓦片…"
                    }
                }
            }
            isImporting = false
            importStatus = "批量导入完成：${res.tilesImported} 张瓦片，新增 ${res.cellsAdded} 格" +
                if (res.errors > 0) "（跳过 ${res.errors} 个非瓦片文件）" else ""
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        isImporting = true
        importStatus = "正在导入 ${uris.size} 个文件…"
        scope.launch {
            var totalTiles = 0
            var totalCells = 0L
            var totalErrors = 0
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    val res = app.fogImporter.importUri(context, uri)
                    totalTiles += res.tilesImported
                    totalCells += res.cellsAdded
                    totalErrors += res.errors
                }
            }
            isImporting = false
            importStatus = "导入完成：$totalTiles 张瓦片，新增 $totalCells 格" +
                if (totalErrors > 0) "（跳过 $totalErrors 个无效文件）" else ""
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(0.85f)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineMedium)

        // 1. Historical Data Import
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("历史足迹导入", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = importStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { folderPicker.launch(null) },
                        enabled = !isImporting,
                    ) {
                        Text(if (isImporting) "正在导入…" else "选择文件夹批量导入")
                    }
                    OutlinedButton(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        enabled = !isImporting,
                    ) {
                        Text("选择单文件/.zip")
                    }
                }
            }
        }

        // 2. Fog Appearance
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("迷雾透明度 (${(fogAlpha * 100).toInt()}%)", style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = fogAlpha,
                    onValueChange = { v ->
                        fogAlpha = v
                        app.fogEngine.setFogAlpha(v)
                    },
                    valueRange = 0.25f..0.95f,
                )
            }
        }

        // 3. WebDAV Cloud Sync
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("WebDAV 云同步", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = webDavUrl,
                    onValueChange = { webDavUrl = it },
                    label = { Text("服务器目录 URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = webDavUser,
                    onValueChange = { webDavUser = it },
                    label = { Text("用户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = webDavPass,
                    onValueChange = { webDavPass = it },
                    label = { Text("密码 / 应用专用密码") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = syncStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        enabled = !isSyncing,
                        onClick = {
                            prefs.edit()
                                .putString("webdav_url", webDavUrl)
                                .putString("webdav_user", webDavUser)
                                .putString("webdav_pass", webDavPass)
                                .apply()
                            isSyncing = true
                            syncStatus = "正在测试连接…"
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    WebDavSyncClient().testConnection(WebDavConfig(webDavUrl, webDavUser, webDavPass))
                                }
                                isSyncing = false
                                syncStatus = res.fold(onSuccess = { it }, onFailure = { "失败：${it.message}" })
                            }
                        },
                    ) {
                        Text("测试连接")
                    }
                    Button(
                        enabled = !isSyncing,
                        onClick = {
                            prefs.edit()
                                .putString("webdav_url", webDavUrl)
                                .putString("webdav_user", webDavUser)
                                .putString("webdav_pass", webDavPass)
                                .apply()
                            isSyncing = true
                            syncStatus = "正在上传迷雾瓦片…"
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    app.fogEngine.saveDirtyToDisk()
                                    WebDavSyncClient().uploadTiles(
                                        WebDavConfig(webDavUrl, webDavUser, webDavPass),
                                        File(context.filesDir, "fog_tiles"),
                                    )
                                }
                                isSyncing = false
                                syncStatus = res.fold(onSuccess = { it.message }, onFailure = { "同步失败：${it.message}" })
                            }
                        },
                    ) {
                        Text("立即上传同步")
                    }
                }
            }
        }

        // 4. About
        Text(
            text = "迹雾 FogTrace v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
