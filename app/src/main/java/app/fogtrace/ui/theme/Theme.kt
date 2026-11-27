package app.fogtrace.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AccentCyan = Color(0xFF38BDF8)
val AccentBlue = Color(0xFF0284C7)
val AccentEmerald = Color(0xFF10B981)
val RecordCoral = Color(0xFFF43F5E)

private val ExplorerDarkColors = darkColorScheme(
    primary = AccentCyan,
    onPrimary = Color(0xFF04131E),
    secondary = AccentEmerald,
    onSecondary = Color(0xFF031912),
    error = RecordCoral,
    onError = Color.White,
    background = Color(0xFF090D14),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF121824),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1C2433),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF2A3548),
)

private val ExplorerLightColors = lightColorScheme(
    primary = AccentBlue,
    onPrimary = Color.White,
    secondary = Color(0xFF059669),
    onSecondary = Color.White,
    error = Color(0xFFE11D48),
    onError = Color.White,
    background = Color(0xFFF1F5F9),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
)

@Composable
fun FogTraceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) ExplorerDarkColors else ExplorerLightColors,
        content = content,
    )
}
