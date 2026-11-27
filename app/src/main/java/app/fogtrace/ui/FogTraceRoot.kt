package app.fogtrace.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.fogtrace.feature.map.MapScreen
import app.fogtrace.feature.passport.PassportScreen
import app.fogtrace.feature.settings.SettingsScreen
import app.fogtrace.feature.timeline.TimelineScreen

private enum class ActiveSheet {
    NONE, PASSPORT, TIMELINE, SETTINGS
}

/**
 * 100% Full-Screen Edge-to-Edge Map Root.
 * Passport, Timeline, and Settings open as sleek modal bottom sheets over the live map,
 * eliminating the clunky bottom NavigationBar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FogTraceRoot() {
    var activeSheet by remember { mutableStateOf(ActiveSheet.NONE) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    Box(modifier = Modifier.fillMaxSize()) {
        MapScreen(
            onOpenPassport = { activeSheet = ActiveSheet.PASSPORT },
            onOpenTimeline = { activeSheet = ActiveSheet.TIMELINE },
            onOpenSettings = { activeSheet = ActiveSheet.SETTINGS },
        )

        if (activeSheet != ActiveSheet.NONE) {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = ActiveSheet.NONE },
                sheetState = sheetState,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                when (activeSheet) {
                    ActiveSheet.PASSPORT -> PassportScreen()
                    ActiveSheet.TIMELINE -> TimelineScreen()
                    ActiveSheet.SETTINGS -> SettingsScreen()
                    ActiveSheet.NONE -> Unit
                }
            }
        }
    }
}
