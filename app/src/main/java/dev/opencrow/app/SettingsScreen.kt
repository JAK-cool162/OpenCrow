package dev.opencrow.app

import android.app.Activity
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.opencrow.cost.DeepSeekPricing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val activity = LocalContext.current as Activity
    val s = vm.settings
    var key by remember { mutableStateOf("") }
    var limit by remember { mutableStateOf(s.limitUsd.toBigDecimal().stripTrailingZeros().toPlainString()) }
    var savedNote by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = { vm.screen = Screen.Chat }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section("Updates") {
                Text("Version ${vm.versionName}", style = MaterialTheme.typography.bodyMedium)
                when (val u = vm.update) {
                    UpdateState.Idle -> OutlinedButton(onClick = { vm.checkForUpdate() }) { Text("Check for updates") }
                    UpdateState.Checking -> Text("Checking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    UpdateState.UpToDate -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("You're up to date.", Modifier.weight(1f), color = MaterialTheme.success)
                        OutlinedButton(onClick = { vm.checkForUpdate() }) { Text("Check again") }
                    }
                    is UpdateState.Available -> {
                        Text("${u.release.name} is available.", fontWeight = FontWeight.SemiBold)
                        Text("Your API key, projects and chats are kept.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { if (!vm.installUpdate()) Permissions.request(activity, Perm.Install) }) { Text("Download and install") }
                        if (vm.perms[Perm.Install] != true) Text(
                            "Android will ask you once to allow OpenCrow to install updates.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is UpdateState.Downloading -> {
                        Text("Downloading… %.0f%%".format(u.progress * 100))
                        LinearProgressIndicator(progress = { u.progress }, Modifier.fillMaxWidth().clip(CircleShape))
                    }
                    UpdateState.Installing -> Text("Confirm the install in the Android dialog.")
                    is UpdateState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(u.message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { vm.checkForUpdate() }) { Text("Retry") }
                    }
                }
            }

            Section("Model") {
                ModelOption(vm, DeepSeekPricing.FLASH, "DeepSeek Flash", "Cheapest. Good for most coding work.")
                ModelOption(vm, DeepSeekPricing.PRO, "DeepSeek V4 Pro", "Smarter on hard problems, about 4× the price.")
                Text("Switching model starts the next message with a cold cache.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Section("Spending") {
                CostCard(vm)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        limit, { limit = it.filter { c -> c.isDigit() || c == '.' } }, Modifier.weight(1f), singleLine = true,
                        label = { Text("Stop at (USD)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        shape = RoundedCornerShape(14.dp),
                    )
                    Spacer(Modifier.padding(6.dp))
                    FilledTonalButton(onClick = {
                        vm.saveSettings(s.copy(limitUsd = (limit.toDoubleOrNull() ?: 1.0).coerceAtLeast(0.01)), null)
                        savedNote = "Limit saved."
                    }) { Text("Save") }
                }
                Row {
                    OutlinedButton(onClick = { vm.screen = Screen.Usage }) { Text("Request log") }
                    Spacer(Modifier.padding(4.dp))
                    OutlinedButton(onClick = { vm.resetSpending() }) { Text("Reset counter") }
                }
                Text(
                    "Prices are built in from DeepSeek's price list, including half-price off-peak hours.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("Storage and USB drives") {
                val granted = vm.perms[Perm.Storage] == true
                ToggleRow(
                    "Let the agent use phone storage",
                    if (granted) "Reads /storage/emulated/0 and USB drives at /storage/<ID>. Writes outside a project always ask."
                    else "Needs the \"All files access\" permission first.",
                    s.storageAccess && granted,
                    enabled = granted,
                ) { vm.saveSettings(s.copy(storageAccess = it), null) }
                if (!granted) FilledTonalButton(onClick = { Permissions.request(activity, Perm.Storage) }) { Text("Allow all files access") }
            }

            Section("Approvals") {
                ToggleRow("File writes and edits", "Run inside the project without asking.", s.autoApproveWrites) {
                    vm.saveSettings(s.copy(autoApproveWrites = it), null)
                }
                ToggleRow("Shell commands", "Run without asking.", s.autoApproveShell) {
                    vm.saveSettings(s.copy(autoApproveShell = it), null)
                }
            }

            Section("Permissions") {
                Perm.entries.forEach { p ->
                    SetupCard({ PermIcon(p) }, p.title, null, p.why, vm.perms[p] == true) { Permissions.request(activity, p) }
                }
            }

            Section("DeepSeek API key") {
                OutlinedTextField(
                    key, { key = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Replace key") }, placeholder = { Text("sk-…") },
                    visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(14.dp),
                )
                FilledTonalButton(onClick = { if (vm.saveApiKey(key.trim())) { key = ""; savedNote = "Key replaced." } }, enabled = key.isNotBlank()) {
                    Text("Save key")
                }
                Text("The current key is stored encrypted and kept across updates.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            savedNote?.let { Text(it, color = MaterialTheme.success) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
        }
    }
}

@Composable
private fun ModelOption(vm: MainViewModel, id: String, title: String, desc: String) {
    val selected = vm.settings.model == id
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .border(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .clickable { vm.saveSettings(vm.settings.copy(model = id), null) }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, { vm.saveSettings(vm.settings.copy(model = id), null) })
        Column(Modifier.padding(start = 6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ToggleRow(title: String, desc: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange, enabled = enabled)
    }
}
