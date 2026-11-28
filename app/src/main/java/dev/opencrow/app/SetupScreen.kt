package dev.opencrow.app

import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun AppLogo(size: Int = 56) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size / 4).dp)).background(androidx.compose.ui.graphics.Color(0xFF16181D))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape((size / 4).dp)),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size((size * 1.4).dp))
    }
}

/** First-run setup: API key (required) plus optional permissions, like a checklist. */
@Composable
fun SetupScreen(vm: MainViewModel) {
    val activity = LocalContext.current as Activity
    var key by remember { mutableStateOf("") }
    var keyError by remember { mutableStateOf<String?>(null) }
    val done = (if (vm.hasApiKey) 1 else 0) + Perm.entries.count { vm.perms[it] == true }
    val total = 1 + Perm.entries.size

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Spacer(Modifier.height(24.dp))
                AppLogo(64)
                Text("Welcome to OpenCrow", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "A coding agent on your phone. Add your DeepSeek key to start; everything else is optional.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("$done of $total done", style = MaterialTheme.typography.labelLarge)
                LinearProgressIndicator(progress = { done.toFloat() / total }, Modifier.fillMaxWidth().clip(CircleShape))
                Spacer(Modifier.height(4.dp))

                SetupCard(
                    icon = { Icon(Icons.Filled.Lock, null) },
                    title = "DeepSeek API key",
                    tag = "Required",
                    body = if (vm.hasApiKey) "Saved and encrypted on this phone." else "Get one at platform.deepseek.com. It's stored encrypted and kept across updates.",
                    granted = vm.hasApiKey,
                ) {}
                if (!vm.hasApiKey) {
                    OutlinedTextField(
                        key, { key = it; keyError = null }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("sk-…") }, visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(16.dp), isError = keyError != null,
                        supportingText = keyError?.let { { Text(it) } },
                    )
                    FilledTonalButton(
                        onClick = { if (!vm.saveApiKey(key.trim())) keyError = "Could not save the key." },
                        enabled = key.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                    ) { Text("Save key") }
                }

                Perm.entries.forEach { p ->
                    SetupCard(
                        icon = { PermIcon(p) },
                        title = p.title,
                        tag = "Optional",
                        body = p.why,
                        granted = vm.perms[p] == true,
                    ) { Permissions.request(activity, p) }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (vm.hasApiKey) "You can change all of this later in Settings." else "Add your API key to start.",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                if (!vm.hasApiKey) androidx.compose.material3.TextButton(onClick = { vm.finishSetup(); vm.settingsTab = 1; vm.screen = Screen.Settings }) {
                    Text("Use another provider")
                }
                Button(onClick = { vm.finishSetup() }, enabled = vm.hasApiKey) { Text("Start") }
            }
        }
    }
}

@Composable
fun SetupCard(
    icon: @Composable () -> Unit,
    title: String,
    tag: String?,
    body: String,
    granted: Boolean,
    onGrant: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (tag != null) Text("  $tag", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                body, style = MaterialTheme.typography.bodySmall,
                color = if (granted) MaterialTheme.success else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Box(Modifier.size(30.dp).background(MaterialTheme.success, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, "Done", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.background)
            }
        } else if (tag != "Required") {
            FilledTonalButton(onClick = onGrant) { Text("Allow") }
        }
    }
}

@Composable
fun PermIcon(p: Perm) {
    when (p) {
        Perm.Storage -> FolderGlyph(MaterialTheme.colorScheme.onSurface, 20.dp)
        Perm.Notifications -> Icon(Icons.Filled.Notifications, null)
        Perm.Install -> Icon(Icons.Filled.Refresh, null)
        Perm.Battery -> BatteryGlyph(MaterialTheme.colorScheme.onSurface)
        Perm.Overlay -> Icon(Icons.Filled.PlayArrow, null)
    }
}
