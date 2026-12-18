package dev.opencrow.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            OpenCrowTheme(vm.settings) { App(vm) }
        }
    }
}

/**
 * Colors taken from DeepSeek Harness's design tokens
 * (packages/client/ui-theme/src/styles/design-platform.css).
 */
data class DsColors(
    val bgBase: Color,
    val layer1: Color,
    val layer2: Color,
    val layer3: Color,
    val bubble: Color,
    val input: Color,
    val selector: Color,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val labelCaption: Color,
    val borderL1: Color,
    val borderL2: Color,
    val accent: Color,
    val success: Color,
    val error: Color,
    val hover: Color,
)

private val DsDark = DsColors(
    bgBase = Color(0xFF151517), layer1 = Color(0xFF232324), layer2 = Color(0xFF2C2C2E), layer3 = Color(0xFF353638),
    bubble = Color(0xFF2C2C2E), input = Color(0xFF2C2C2E), selector = Color(0xFF353638),
    labelPrimary = Color(0xFFF9FAFB), labelSecondary = Color(0xFFCFD3D6), labelTertiary = Color(0xFFADB2B8), labelCaption = Color(0xFF81858C),
    borderL1 = Color(0x0FFFFFFF), borderL2 = Color(0x1FFFFFFF),
    accent = Color(0xFF4176E6), success = Color(0xFF22C55E), error = Color(0xFFF25A5A), hover = Color(0x14FFFFFF),
)

private val DsLight = DsColors(
    bgBase = Color(0xFFFFFFFF), layer1 = Color(0xFFFFFFFF), layer2 = Color(0xFFF5F6F7), layer3 = Color(0xFFF1F3F5),
    bubble = Color(0xFFEDF3FE), input = Color(0xFFFFFFFF), selector = Color(0xFFF5F6F7),
    labelPrimary = Color(0xFF0F1115), labelSecondary = Color(0xFF61666B), labelTertiary = Color(0xFF81858C), labelCaption = Color(0xFFADB2B8),
    borderL1 = Color(0x0A000000), borderL2 = Color(0x1A000000),
    accent = Color(0xFF4176E6), success = Color(0xFF22C55E), error = Color(0xFFEC1313), hover = Color(0x0F263148),
)

/** AMOLED: pure black background and near-black layers, so unlit pixels stay off. */
private val DsAmoled = DsDark.copy(
    bgBase = Color(0xFF000000), layer1 = Color(0xFF0B0B0C), layer2 = Color(0xFF141415), layer3 = Color(0xFF1C1C1E),
    bubble = Color(0xFF161618), input = Color(0xFF0E0E10), selector = Color(0xFF1C1C1E),
)

val LocalDs = staticCompositionLocalOf { DsDark }

/** Shortcut: `Ds.labelTertiary` etc. inside composables. */
val Ds: DsColors @Composable get() = LocalDs.current

private fun scheme(d: DsColors, dark: Boolean) = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = d.labelPrimary,
    onPrimary = d.bgBase,
    primaryContainer = d.layer2,
    onPrimaryContainer = d.labelPrimary,
    secondaryContainer = d.layer3,
    onSecondaryContainer = d.labelPrimary,
    tertiary = d.success,
    background = d.bgBase,
    onBackground = d.labelPrimary,
    surface = d.bgBase,
    onSurface = d.labelPrimary,
    onSurfaceVariant = d.labelTertiary,
    surfaceContainerLowest = d.bgBase,
    surfaceContainerLow = d.layer1,
    surfaceContainer = d.layer1,
    surfaceContainerHigh = d.layer2,
    surfaceContainerHighest = d.layer3,
    outline = d.labelCaption,
    outlineVariant = d.borderL2,
    error = d.error,
    errorContainer = if (dark) Color(0xFF3A1D1D) else Color(0xFFFEE2E2),
    onErrorContainer = d.labelPrimary,
)

@Composable
internal fun OpenCrowTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.theme) { "light" -> false; "dark", "amoled" -> true; else -> systemDark }
    val accent = Color(ACCENTS[settings.accent] ?: ACCENTS.getValue("blue"))
    val ds = (if (settings.theme == "amoled") DsAmoled else if (dark) DsDark else DsLight).copy(accent = accent)
    val density = androidx.compose.ui.platform.LocalDensity.current
    CompositionLocalProvider(
        LocalDs provides ds,
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, density.fontScale * settings.textScale),
    ) {
        MaterialTheme(colorScheme = scheme(ds, dark)) {
        // Root surface: sets the default text color (LocalContentColor) to DSH's primary label,
        // so text drawn outside a Surface isn't Android's default black.
        Surface(Modifier.fillMaxSize(), color = ds.bgBase, contentColor = ds.labelPrimary, content = content)
    }
    }
}

/** Green used for "done" checks. */
val MaterialTheme.success: Color @Composable get() = Ds.success

@Composable
private fun App(vm: MainViewModel) {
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
    if (!vm.setupDone) {
        SetupScreen(vm)
        return
    }
    BackHandler(enabled = vm.screen != Screen.Chat) { vm.screen = when (vm.screen) { Screen.Preview -> vm.previewReturn; Screen.Usage -> Screen.Settings; else -> Screen.Chat } }
    vm.recording?.let { req ->
        RecordOverlay(vm, req)
        return
    }
    // Sub-screens slide in from the right and back out; chat is the base screen.
    AnimatedContent(
        targetState = vm.screen,
        transitionSpec = {
            val forward = targetState != Screen.Chat
            (slideInHorizontally(tween(260)) { w -> if (forward) w / 4 else -w / 4 } + fadeIn(tween(220))) togetherWith
                (slideOutHorizontally(tween(260)) { w -> if (forward) -w / 6 else w / 6 } + fadeOut(tween(180)))
        },
        label = "screen",
    ) { screen ->
        when (screen) {
            Screen.Chat -> HomeScreen(vm)
            Screen.Settings -> SettingsScreen(vm)
            Screen.Files -> FilesScreen(vm)
            Screen.Preview -> PreviewScreen(vm)
            Screen.Usage -> UsageScreen(vm)
            Screen.Display -> DisplayScreen(vm)
        }
    }
}
