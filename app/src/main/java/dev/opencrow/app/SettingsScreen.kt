package dev.opencrow.app

import android.app.Activity
import androidx.compose.foundation.border
import kotlinx.coroutines.launch
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Segmented(listOf("Models", "Providers", "Theme", "Misc"), vm.settingsTab) { vm.settingsTab = it }
            }
            androidx.compose.animation.Crossfade(vm.settingsTab, label = "settingsTab") { tab ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (tab) {
                        0 -> ModelsTab(vm)
                        1 -> ProvidersTab(vm)
                        2 -> ThemeTab(vm)
                        else -> MiscTab(vm)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

// ---------------- Models ----------------

@Composable
private fun ModelsTab(vm: MainViewModel) {
    val s = vm.settings
    Section("Model") {
        vm.allModels.forEach { id -> ModelOption(vm, id, vm.modelLabel(id), modelDescription(vm, id)) }
        if (vm.providers.isEmpty()) Text(
            "Add other providers (OpenAI, OpenRouter, Gemini, Claude...) in the Providers tab.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Switching model starts the next message with a cold cache.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (ModelIds.isDeepSeek(s.model)) Section("Thinking (DeepSeek)") {
        Segmented(Thinking.levels.map { it.label }, Thinking.levels.indexOf(Thinking.of(s.thinking))) { vm.setThinking(Thinking.levels[it].id) }
        Text(Thinking.of(s.thinking).blurb + " Thinking is billed as output.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Section("Auto router") {
        ToggleRow(
            "Pick the model per message",
            "Uses the fast model, and moves a chat to the smart one when a message looks hard (long, debugging, design, review...). " +
                "A chat never moves back, because switching models throws away the cache.",
            s.router,
        ) { vm.saveSettings(s.copy(router = it), null) }
        if (s.router) {
            ModelPicker(vm, "Fast model", s.routerFast) { vm.saveSettings(s.copy(routerFast = it), null) }
            ModelPicker(vm, "Smart model", s.routerSmart) { vm.saveSettings(s.copy(routerSmart = it), null) }
        }
    }
}

private fun modelDescription(vm: MainViewModel, id: String): String = when (id) {
    DeepSeekPricing.FLASH -> "Cheapest. Good for most coding work. Sees images."
    DeepSeekPricing.PRO -> "Smarter on hard problems, about 4x the price."
    else -> if (vm.hasPrices(id)) "Prices set" else "No prices set: spending isn't counted for this model"
}

@Composable
private fun ModelPicker(vm: MainViewModel, label: String, value: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { open = true }) { Text(vm.modelLabel(value), maxLines = 1) }
            androidx.compose.material3.DropdownMenu(open, { open = false }) {
                vm.allModels.forEach { id ->
                    androidx.compose.material3.DropdownMenuItem(text = { Text(vm.modelLabel(id)) }, onClick = { onPick(id); open = false })
                }
            }
        }
    }
}

// ---------------- Providers ----------------

@Composable
private fun ProvidersTab(vm: MainViewModel) {
    var key by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    Section("DeepSeek") {
        Text(if (vm.hasApiKey) "Key saved (encrypted)." else "No key yet.", fontWeight = FontWeight.Medium)
        OutlinedTextField(
            key, { key = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(if (vm.hasApiKey) "Replace key" else "API key") }, placeholder = { Text("sk-…") },
            visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(14.dp),
        )
        FilledTonalButton(onClick = { if (vm.saveApiKey(key.trim())) { key = ""; note = "DeepSeek key saved." } }, enabled = key.isNotBlank()) { Text("Save key") }
        Text("Built-in prices and cache handling. Recommended for the lowest cost.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        note?.let { Text(it, color = MaterialTheme.success, style = MaterialTheme.typography.bodySmall) }
    }
    vm.providers.forEach { p -> ProviderCard(vm, p) }
    AddProvider(vm)
}

@Composable
private fun ProviderCard(vm: MainViewModel, p: ProviderEntry) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var key by remember(p.id) { mutableStateOf("") }
    var url by remember(p.id) { mutableStateOf(p.baseUrl) }
    var manual by remember(p.id) { mutableStateOf("") }
    var status by remember(p.id) { mutableStateOf<String?>(null) }
    var priceFor by remember(p.id) { mutableStateOf<String?>(null) }
    Section(p.name) {
        Text(if (vm.providerHasKey(p.id)) "Key saved (encrypted)" else "No key saved", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("API key") },
            visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(14.dp))
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Base URL") }, shape = RoundedCornerShape(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { vm.saveProvider(p.copy(baseUrl = url.trim()), key); key = ""; status = "Saved." }) { Text("Save") }
            OutlinedButton(onClick = { status = "Loading models…"; scope.launch { status = vm.loadProviderModels(p.id) ?: "Models loaded." } }) { Text("Load models") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("Models (${p.models.size}). Tap one to use it; long-press to set its prices.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        p.models.take(60).forEach { m ->
            val id = ModelIds.of(p.id, m)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .combinedClickableCompat(onClick = { vm.setModel(id) }, onLongClick = { priceFor = m })
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(vm.settings.model == id, { vm.setModel(id) })
                Column(Modifier.weight(1f)) {
                    Text(m, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Text(p.prices[m]?.let { "$%.3f in · $%.3f cached · $%.3f out /1M".format(it.inputCacheMissPerMillion, it.inputCacheHitPerMillion, it.outputPerMillion) } ?: "no prices",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (p.models.size > 60) Text("…and ${p.models.size - 60} more. Add the one you want by name:", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(manual, { manual = it }, Modifier.weight(1f), singleLine = true, label = { Text("Add model by name") }, shape = RoundedCornerShape(14.dp))
            Spacer(Modifier.padding(4.dp))
            FilledTonalButton(onClick = { vm.saveProvider(p.copy(models = (listOf(manual.trim()) + p.models).distinct()), null); manual = "" }, enabled = manual.isNotBlank()) { Text("Add") }
        }
        androidx.compose.material3.TextButton(onClick = { vm.removeProvider(p.id) }) { Text("Remove ${p.name}", color = MaterialTheme.colorScheme.error) }
    }
    priceFor?.let { m -> PriceDialog(vm, p, m) { priceFor = null } }
}

@Composable
private fun PriceDialog(vm: MainViewModel, p: ProviderEntry, model: String, onDone: () -> Unit) {
    val cur = p.prices[model]
    var miss by remember { mutableStateOf(cur?.inputCacheMissPerMillion?.toString() ?: "") }
    var hit by remember { mutableStateOf(cur?.inputCacheHitPerMillion?.toString() ?: "") }
    var out by remember { mutableStateOf(cur?.outputPerMillion?.toString() ?: "") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Prices for $model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("USD per 1M tokens, from the provider's price page. Needed for the spending limit.", style = MaterialTheme.typography.bodySmall)
                listOf(Triple("Input", miss) { v: String -> miss = v }, Triple("Cached input", hit) { v: String -> hit = v }, Triple("Output", out) { v: String -> out = v })
                    .forEach { (label, value, set) ->
                        OutlinedTextField(value, { set(it.filter { c -> c.isDigit() || c == '.' }) }, singleLine = true, label = { Text(label) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    }
            }
        },
        confirmButton = {
            Button(onClick = {
                val t = dev.opencrow.cost.PriceTable(hit.toDoubleOrNull() ?: (miss.toDoubleOrNull() ?: 0.0), miss.toDoubleOrNull() ?: 0.0, out.toDoubleOrNull() ?: 0.0)
                vm.saveProvider(p.copy(prices = p.prices + (model to t)), null); onDone()
            }) { Text("Save") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
private fun AddProvider(vm: MainViewModel) {
    var custom by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    Section("Add a provider") {
        Text("Any OpenAI-compatible API works.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PROVIDER_PRESETS.filter { pr -> vm.providers.none { it.id == pr.id } }.forEach { pr ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.saveProvider(ProviderEntry(pr.id, pr.name, pr.baseUrl), null) }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(pr.name, fontWeight = FontWeight.Medium)
                    if (pr.note.isNotEmpty()) Text(pr.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Add", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
            }
        }
        if (!custom) OutlinedButton(onClick = { custom = true }) { Text("Custom provider") } else {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") }, shape = RoundedCornerShape(14.dp))
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Base URL (ends in /v1)") }, shape = RoundedCornerShape(14.dp))
            FilledTonalButton(onClick = {
                val id = "custom" + (vm.providers.count { it.id.startsWith("custom") } + 1)
                vm.saveProvider(ProviderEntry(id, name.trim(), url.trim()), null); custom = false; name = ""; url = ""
            }, enabled = name.isNotBlank() && url.startsWith("http")) { Text("Add") }
        }
    }
}

/** Click and long-click without the experimental API annotation at every call site. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.then(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick))

// ---------------- Theme ----------------

@Composable
private fun ThemeTab(vm: MainViewModel) {
    val s = vm.settings
    Section("Appearance") {
        val modes = listOf("system" to "System", "light" to "Light", "dark" to "Dark", "amoled" to "AMOLED")
        Segmented(modes.map { it.second }, modes.indexOfFirst { it.first == s.theme }.coerceAtLeast(0)) {
            vm.saveSettings(s.copy(theme = modes[it].first), null)
        }
        Text("AMOLED uses pure black, which saves battery on OLED screens.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Section("Accent colour") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ACCENTS.forEach { (name, argb) ->
                val selected = s.accent == name
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(argb))
                        .border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.onBackground, CircleShape)
                        .clickable { vm.saveSettings(s.copy(accent = name), null) },
                )
            }
        }
    }
    Section("Text size") {
        val sizes = listOf(0.9f to "Small", 1f to "Default", 1.15f to "Large", 1.3f to "Larger")
        Segmented(sizes.map { it.second }, sizes.indexOfFirst { kotlin.math.abs(it.first - s.textScale) < 0.01f }.coerceAtLeast(1)) {
            vm.saveSettings(s.copy(textScale = sizes[it].first), null)
        }
    }
}

// ---------------- Misc ----------------

@Composable
private fun MiscTab(vm: MainViewModel) {
    val activity = LocalContext.current as Activity
    val s = vm.settings
    var limit by remember { mutableStateOf(s.limitUsd.toBigDecimal().stripTrailingZeros().toPlainString()) }
    var savedNote by remember { mutableStateOf<String?>(null) }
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
                Text("Your keys, projects and chats are kept.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            "DeepSeek prices are built in (with half-price off-peak hours). Other providers use the prices you set per model.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        savedNote?.let { Text(it, color = MaterialTheme.success) }
    }
    Section("Keep awake") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("Keep working with the screen off", fontWeight = FontWeight.Medium)
                Text(
                    "Like Termux's wakelock: holds the CPU and Wi-Fi awake, even between tasks, so long renders and Linux jobs don't pause. Uses more battery; release it from here or the notification.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(vm.keepAwake, { vm.changeKeepAwake(it) })
        }
        if (vm.keepAwake && vm.perms[Perm.Battery] != true) Text(
            "Also allow \"Run in background\" below, or the phone may still stop OpenCrow.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }
    Section("Your PC (DeepSeek Harness)") { PcSection(vm) }
    Section("Approvals") {
        ToggleRow(
            "Full access",
            if (s.fullAccess) "The agent never asks: shell commands, files anywhere it can reach, GitHub changes and plugins all run straight away."
            else "Let the agent do everything without asking. Like DeepSeek Harness's full-access mode.",
            s.fullAccess,
        ) { vm.saveSettings(s.copy(fullAccess = it), null) }
        ToggleRow("File writes and edits", "Run inside the project without asking.", s.autoApproveWrites) { vm.saveSettings(s.copy(autoApproveWrites = it), null) }
        ToggleRow("Shell commands", "Run without asking.", s.autoApproveShell) { vm.saveSettings(s.copy(autoApproveShell = it), null) }
    }
    Section("Linux environment") { LinuxSection(vm) }
    if (vm.linuxInstalled) Section("Screen") { ScreenSection(vm) }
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
    Section("GitHub") { GitHubSection(vm) }
    Section("Plugins") { PluginsSection(vm) }
    Section("MCP servers") { McpSection(vm) }
    Section("Permissions") {
        Perm.entries.forEach { p ->
            SetupCard({ PermIcon(p) }, p.title, null, p.why, vm.perms[p] == true) { Permissions.request(activity, p) }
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
            .clickable { vm.setModel(id) }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, { vm.setModel(id) })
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
            androidx.compose.runtime.LaunchedEffect(login) { vm.checkGitHub() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Signed in as $login", fontWeight = FontWeight.Medium)
                    Text("New chats can use workflows, clone and push. Changes on GitHub always ask first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = { vm.signOutGitHub() }) { Text("Sign out") }
            }
            if (vm.githubExpired) {
                Text(
                    "GitHub no longer accepts this sign-in (it expired or was revoked). Sign in again; chats keep working with the new sign-in.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = { vm.signOutGitHub(); vm.signInGitHub() }) { Text("Sign in again") }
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
            "None yet. Ask the agent to make one (e.g. \"make a plugin that resizes images with Python\"), or install one from GitHub below. The agent can use new plugins right away.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    var source by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            source, { source = it }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text("GitHub owner/repo or .zip URL") }, textStyle = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { vm.installPlugin(source); source = "" }, enabled = source.isNotBlank()) { Text("Install") }
    }
    vm.pluginInstallStatus?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("Error")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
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
        // Linux plugins may have no run.sh: show the command and the plugin's files instead.
        val script = remember(p) {
            val files = p.folder.walkTopDown().filter { it.isFile && !it.name.startsWith(".") && it.name != "disabled" }.toList()
            buildString {
                if (p.runtime == "linux") appendLine("runs in Linux: ${p.command.orEmpty()}")
                p.setup?.let { appendLine("setup: $it") }
                files.filter { it.name != "plugin.json" }.forEach { f ->
                    appendLine("--- ${f.relativeTo(p.folder).path}")
                    appendLine(runCatching { f.readText().take(3000) }.getOrDefault("(binary)"))
                }
            }.trim()
        }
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

/**
 * MCP servers: ready-made tool packs (Notion, Slack, databases, browsers, memory...).
 * A remote URL, or a command run in the Linux environment.
 */
@Composable
private fun McpSection(vm: MainViewModel) {
    var adding by remember { mutableStateOf(false) }
    Text(
        "Connect ready-made tools for the agent. Use a server's URL, or a command like npx -y @modelcontextprotocol/server-memory" +
            (if (vm.linuxInstalled) " (commands run in your Linux environment)." else " (install the Linux environment above to run npx or uvx servers).") +
            " Servers' tools appear in new chats.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    vm.mcpServers.forEach { srv ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(srv.id, fontWeight = FontWeight.Medium, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    Text(
                        srv.url ?: srv.command.orEmpty(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
                Switch(srv.enabled, { vm.setMcpEnabled(srv.id, it) })
            }
            vm.mcpStatus[srv.id]?.let { st ->
                Text(
                    st, style = MaterialTheme.typography.bodySmall,
                    color = if (st.startsWith("Error")) MaterialTheme.colorScheme.error else if (st.contains("tool")) MaterialTheme.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                )
            }
            Row {
                androidx.compose.material3.TextButton(onClick = { vm.testMcpServer(srv) }, enabled = srv.enabled) { Text("Test") }
                androidx.compose.material3.TextButton(onClick = { vm.removeMcpServer(srv.id) }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (!adding) {
        OutlinedButton(onClick = { adding = true }) { Text("Add server") }
    } else {
        var name by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("") }
        var token by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        val remote = target.trim().startsWith("http")
        OutlinedTextField(name, { name = it; err = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") }, placeholder = { Text("memory") })
        OutlinedTextField(
            target, { target = it; err = null }, Modifier.fillMaxWidth(), label = { Text("URL or command") },
            placeholder = { Text("https://… or npx -y @modelcontextprotocol/server-memory") },
        )
        if (remote) OutlinedTextField(
            token, { token = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Token (optional)") },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            supportingText = { Text("Sent as Authorization: Bearer. Stored encrypted.") },
        )
        err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { err = vm.saveMcpServer(name, target, token); if (err == null) adding = false }) { Text("Save and test") }
            androidx.compose.material3.TextButton(onClick = { adding = false }) { Text("Cancel") }
        }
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

/** Pair with the OpenCrow bridge (tools/opencrow-bridge) running next to DeepSeek Harness on a PC or server. */
@Composable
private fun PcSection(vm: MainViewModel) {
    var address by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    if (vm.pcAddress != null) {
        Text("Paired with ${vm.pcName}", style = MaterialTheme.typography.bodyMedium)
        Text(vm.pcAddress.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.openPc(); vm.screen = Screen.Chat }, enabled = !vm.running) { Text("Open") }
            OutlinedButton(onClick = { vm.forgetPc() }, enabled = !(vm.running && vm.onPc)) { Text("Forget this PC") }
        }
    } else {
        Text(
            "Run DeepSeek Harness on your PC or a server and use OpenCrow as its phone screen. " +
                "On the PC run: node opencrow-bridge.js (from tools/opencrow-bridge in the repo), then paste what it prints here.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Pair link or address") }, placeholder = { Text("opencrow-remote://… or 192.168.1.5:8787") }, shape = RoundedCornerShape(14.dp),
        )
        OutlinedTextField(
            token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Token (not needed with a pair link)") }, shape = RoundedCornerShape(14.dp),
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        )
        Button(onClick = { vm.connectPc(address, token) }, enabled = address.isNotBlank() && vm.pcStatus != "Connecting…") { Text("Connect") }
    }
    vm.pcStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.endsWith("…")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) }
    Text(
        "The token is a remote shell on that PC. Only use it over Tailscale, your own Wi-Fi, or HTTPS.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
            if (vm.linux.gpuSupported) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text("GPU acceleration (experimental)", fontWeight = FontWeight.Medium)
                        Text(
                            "Any OpenGL program in Linux draws on the phone's GPU (through the app). Downloads a 7 MB driver the first time. New chats are told about it.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(vm.gpuEnabled, { vm.setGpu(it) })
                }
                if (vm.gpuEnabled) TextButton(onClick = { vm.testGpu() }) { Text("Test GPU") }
                vm.gpuStatus?.let { st ->
                    androidx.compose.foundation.text.selection.SelectionContainer { Text(
                        st, style = MaterialTheme.typography.bodySmall, maxLines = 40,
                        fontFamily = if (st.startsWith("Working") || st.startsWith("Testing")) null else androidx.compose.ui.text.font.FontFamily.Monospace,
                        color = when {
                            st.startsWith("Working") -> MaterialTheme.success
                            st.startsWith("Error") || st.startsWith("Not") -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ) }
                }
            }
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

/**
 * The Linux virtual screen: opened from here or the chat's top bar, started only when used.
 * XFCE (a full desktop) is installed only from here, by the user.
 */
@Composable
private fun ScreenSection(vm: MainViewModel) {
    Text(
        "A virtual screen for GUI programs (games, apps, browsers). It starts only when you open it or the agent uses it, and stops after 10 idle minutes.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = { vm.screen = Screen.Display }) { Text("Open screen") }
    Text("Size", style = MaterialTheme.typography.labelLarge)
    val phone = remember { vm.display.phoneResolution() }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("1280x720" to "720p", "1920x1080" to "1080p", phone to "Phone (${phone.substringBefore('x')}p wide)", "720x1280" to "Tall").distinctBy { it.first }.forEach { (r, label) ->
            androidx.compose.material3.FilterChip(vm.screenResolution == r, { vm.changeScreenResolution(r) }, label = { Text(label) })
        }
    }
    Text(
        "Higher sizes are sharper; pinch to zoom in the Screen. Big sizes draw a little slower.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("Desktop", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.FilterChip(vm.screenDesktop == "openbox", { vm.changeScreenDesktop("openbox") }, label = { Text("Light (Openbox)") })
        androidx.compose.material3.FilterChip(vm.screenDesktop == "xfce", { if (vm.xfceInstalled) vm.changeScreenDesktop("xfce") }, enabled = vm.xfceInstalled, label = { Text("XFCE") })
    }
    if (vm.xfceInstalled) {
        TextButton(onClick = { vm.removeXfce() }) { Text("Remove XFCE", color = MaterialTheme.colorScheme.error) }
    } else {
        Text(
            "XFCE is a full desktop with a taskbar, menus and a file manager. It takes about 200 MB, so only you can install it.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = { vm.installXfce() }, enabled = vm.displayStatus == null) { Text("Install XFCE (200 MB)") }
    }
    vm.displayStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
