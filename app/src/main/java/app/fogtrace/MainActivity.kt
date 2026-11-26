package app.fogtrace

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.fogtrace.ui.FogTraceRoot
import app.fogtrace.ui.theme.FogTraceTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FogTraceTheme {
                FogTraceRoot()
            }
        }
    }
}
