package dev.opencrow.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { OpenCrowTheme { App() } }
    }
}

private val Dark = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF0B1B33),
    primaryContainer = Color(0xFF2B3A55),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondaryContainer = Color(0xFF2A2D35),
    onSecondaryContainer = Color(0xFFE3E5EC),
    background = Color(0xFF16181D),
    onBackground = Color(0xFFE6E7EB),
    surface = Color(0xFF16181D),
    onSurface = Color(0xFFE6E7EB),
    onSurfaceVariant = Color(0xFFA3A7B1),
    surfaceContainerLowest = Color(0xFF111317),
    surfaceContainerLow = Color(0xFF1A1C21),
    surfaceContainer = Color(0xFF1E2026),
    surfaceContainerHigh = Color(0xFF25282F),
    surfaceContainerHighest = Color(0xFF2F323A),
    outline = Color(0xFF5A5E68),
    outlineVariant = Color(0xFF33363E),
    error = Color(0xFFF2B8B5),
    tertiary = Color(0xFF81C995),
)

private val Light = lightColorScheme(
    primary = Color(0xFF1F5FBF),
    primaryContainer = Color(0xFFD8E4FF),
    onPrimaryContainer = Color(0xFF0B1B33),
    background = Color(0xFFFAFAFC),
    surface = Color(0xFFFAFAFC),
    surfaceContainerLow = Color(0xFFF3F4F7),
    surfaceContainer = Color(0xFFEEEFF3),
    surfaceContainerHigh = Color(0xFFE8E9EE),
    surfaceContainerHighest = Color(0xFFE1E3E9),
    tertiary = Color(0xFF1E8E3E),
)

@Composable
private fun OpenCrowTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** Green used for "done" checks; tertiary in both schemes. */
val MaterialTheme.success: Color @Composable get() = colorScheme.tertiary

@Composable
private fun App(vm: MainViewModel = viewModel()) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { vm.appVisible = true; vm.refreshPermissions() }
                Lifecycle.Event.ON_PAUSE -> vm.appVisible = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (!vm.hasApiKey || !vm.setupDone) {
        SetupScreen(vm)
        return
    }
    BackHandler(enabled = vm.screen != Screen.Chat) { vm.screen = Screen.Chat }
    when (vm.screen) {
        Screen.Chat -> HomeScreen(vm)
        Screen.Settings -> SettingsScreen(vm)
        Screen.Files -> FilesScreen(vm)
    }
}
