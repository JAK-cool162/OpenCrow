package dev.opencrow.app

import android.app.Activity
import androidx.compose.foundation.border
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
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
import androidx.compose.material3.TextButton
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
                        WhatsNew(u.changes)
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

            Section("Linux environment") { LinuxSection(vm) }

            Section("GitHub") { GitHubSection(vm) }

            Section("Plugins") { PluginsSection(vm) }

            Section("Approvals") {
                ToggleRow(
                    "Full access",
                    if (s.fullAccess) "The agent never asks: shell commands, files anywhere it can reach, GitHub changes and plugins all run straight away."
                    else "Let the agent do everything without asking. Like DeepSeek Harness's full-access mode.",
                    s.fullAccess,
                ) { vm.saveSettings(s.copy(fullAccess = it), null) }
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

@Composable
private fun GitHubSection(vm: MainViewModel) {
    val ctx = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val login = vm.githubLogin
    when {
        login != null -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Signed in as $login", fontWeight = FontWeight.Medium)
                    Text("New chats can use workflows, clone and push. Changes on GitHub always ask first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = { vm.signOutGitHub() }) { Text("Sign out") }
            }
        }
        !vm.githubAvailable -> GitHubSetup(vm)
        else -> when (val st = vm.githubSignIn) {
            GitHubSignIn.Idle, is GitHubSignIn.Failed -> {
                Text("Lets the agent run workflows, read build logs, clone repositories and push commits.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (st is GitHubSignIn.Failed) Text(st.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { vm.signInGitHub() }) { Text("Sign in with GitHub") }
            }
            GitHubSignIn.Starting -> Text("Contacting GitHub…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            is GitHubSignIn.Waiting -> {
                Text("Enter this code on GitHub:", style = MaterialTheme.typography.bodyMedium)
                Text(
                    st.code.userCode,
                    fontSize = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 3.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
                Row {
                    Button(onClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(st.code.userCode))
                        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(st.code.verificationUri))) }
                    }) { Text("Copy code and open GitHub") }
                    Spacer(Modifier.padding(4.dp))
                    OutlinedButton(onClick = { vm.cancelGitHubSignIn() }) { Text("Cancel") }
                }
                Text("Waiting for you to approve… come back here afterwards.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PluginsSection(vm: MainViewModel) {
    var viewing by remember { mutableStateOf<dev.opencrow.agent.PluginTools.Plugin?>(null) }
    if (vm.plugins.isEmpty()) {
        Text(
            "None yet. Ask the agent to make one, e.g. \"create a plugin that zips the project\". New plugins appear in new chats.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    vm.plugins.forEach { p ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { viewing = p }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(p.name, fontWeight = FontWeight.Medium, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            Switch(p.enabled, { vm.setPluginEnabled(p.name, it) })
        }
    }
    viewing?.let { p ->
        val script = remember(p) { runCatching { p.script.readText() }.getOrElse { "(can't read script)" } }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { viewing = null },
            title = { Text(p.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(p.description, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        script.take(4000),
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(10.dp).scrollCapped(),
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 12.sp,
                    )
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { viewing = null }) { Text("Close") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { vm.deletePlugin(p.name); viewing = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        )
    }
}

@Composable
private fun Modifier.scrollCapped(): Modifier =
    this.then(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()))

/**
 * One-time setup: GitHub only lets registered apps ask for sign-in, so the owner registers
 * OpenCrow once (an OAuth app with device flow) and pastes its public Client ID here.
 */
@Composable
private fun GitHubSetup(vm: MainViewModel) {
    val ctx = LocalContext.current
    var id by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    Text("One-time setup so OpenCrow can ask GitHub for sign-in:", style = MaterialTheme.typography.bodyMedium)
    Text(
        "1. Open GitHub's new OAuth app page.\n" +
            "2. Name: OpenCrow. Homepage and callback URL: https://github.com/JAK-cool162/OpenCrow\n" +
            "3. Register, then tick Enable Device Flow and update.\n" +
            "4. Copy the Client ID (starts with Ov23) and paste it below. Don't create a client secret.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = {
        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/settings/applications/new"))) }
    }) { Text("Open GitHub") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            id, { id = it; err = null }, Modifier.weight(1f), singleLine = true,
            label = { Text("Client ID") }, placeholder = { Text("Ov23…") }, isError = err != null,
            supportingText = err?.let { { Text(it) } }, shape = RoundedCornerShape(14.dp),
        )
        Spacer(Modifier.padding(4.dp))
        Button(onClick = { err = vm.saveGitHubClientId(id) }, enabled = id.isNotBlank()) { Text("Save") }
    }
}

@Composable
private fun LinuxSection(vm: MainViewModel) {
    androidx.compose.runtime.LaunchedEffect(vm.linuxInstalled) { if (vm.linuxInstalled) vm.refreshLinuxSize() }
    val busy = vm.linuxProgress
    when {
        busy != null -> {
            Text(busy, style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
        }
        !vm.linux.supported -> Text(
            "Not available on this phone (needs a 64-bit ARM processor).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        vm.linuxInstalled -> {
            Text("Alpine Linux ${vm.linux.version().orEmpty()} is installed · %.0f MB used".format(vm.linuxSize / 1_048_576.0), fontWeight = FontWeight.Medium)
            Text(
                "The agent installs what it needs with apk (ffmpeg, python3, nodejs, git…). Packages stay until you remove Linux.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { vm.removeLinux() }) { Text("Remove Linux") }
        }
        else -> {
            Text(
                "A real Linux system for the agent: ffmpeg, Python, Node, git and thousands of other tools, installed only when a task needs them.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { vm.installLinux() }) { Text("Install Linux (4 MB)") }
        }
    }
}

/** "What's new": one entry per build newer than the installed one, newest first. */
@Composable
private fun WhatsNew(changes: List<Release>) {
    var expanded by remember { mutableStateOf(false) }
    val shown = if (expanded) changes else changes.take(2)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (changes.size == 1) "What's new" else "What's new in ${changes.size} updates",
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        shown.forEach { r ->
            val lines = r.notes.trim().lines()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(lines.firstOrNull().orEmpty().ifBlank { r.name }, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                val rest = lines.drop(1).joinToString("\n").trim()
                if (rest.isNotEmpty()) Markdown(rest)
                Text(r.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (changes.size > 2) TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Show less" else "Show all ${changes.size}")
        }
    }
}
