package dev.opencrow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencrow.agent.ChatMessage
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(vm: MainViewModel) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("OpenCrow") }, actions = { TextButton(onClick = { vm.screen = Screen.Settings }) { Text("Settings") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize().imePadding()) {
            CostBar(vm)
            Spacer(Modifier.padding(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it; error = null }, Modifier.weight(1f), label = { Text("New project") }, singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = { error = vm.createProject(name); if (error == null) name = "" }) { Text("Create") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.padding(8.dp))
            if (vm.projects.isEmpty()) Text("No projects yet. Create one to start.", style = MaterialTheme.typography.bodyMedium)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.projects) { p ->
                    Card(Modifier.fillMaxWidth().clickable { vm.openProject(p) }) { Text(p, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

@Composable
fun CostBar(vm: MainViewModel) {
    val c = vm.cost
    val u = c.usage
    val rate = if (u.inputTokens == 0L) "–" else "%.0f%%".format(u.cacheHitRate * 100)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            if (c.pricesSet) {
                Text("Spent $%.4f of $%.2f limit".format(c.costUsd, vm.settings.limitUsd), fontWeight = FontWeight.SemiBold)
                Text("Without cache it would be $%.4f".format(c.uncachedUsd), style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Set prices in Settings to see costs and enable the spending limit", style = MaterialTheme.typography.bodySmall)
            }
            Text("Cache hit rate $rate · ${fmt(u.cacheHitTokens)} cached · ${fmt(u.cacheMissTokens)} uncached · ${fmt(u.outputTokens)} out", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun fmt(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "%.1fk".format(n / 1e3)
    else -> n.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: MainViewModel) {
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val visible = vm.messages.filter { it.role != "system" }
    LaunchedEffect(visible.size, vm.streamingText.length / 200) {
        val count = visible.size + (if (vm.streamingText.isNotEmpty()) 1 else 0)
        if (count > 0) list.animateScrollToItem(count - 1)
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(vm.project ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { TextButton(onClick = { vm.screen = Screen.Projects }) { Text("Back") } },
            actions = {
                TextButton(onClick = { vm.screen = Screen.Files }) { Text("Files") }
                TextButton(onClick = { vm.newChat() }, enabled = !vm.running) { Text("New chat") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible) { MessageItem(it) }
                if (vm.streamingText.isNotEmpty()) item { Bubble(vm.streamingText, fromUser = false) }
            }
            val hit = vm.lastHitRate
            val line = listOfNotNull(vm.status, hit?.let { "last request: %.0f%% cached".format(it * 100) }).joinToString(" · ")
            if (line.isNotEmpty()) Text(line, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Ask the agent…") }, maxLines = 6)
                Spacer(Modifier.width(8.dp))
                if (vm.running) Button(onClick = { vm.stop() }) { Text("Stop") }
                else Button(onClick = { vm.send(input); input = "" }, enabled = input.isNotBlank()) { Text("Send") }
            }
        }
    }
    vm.pending?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Allow ${p.call.function.name}?") },
            text = { Text(prettyArgs(p.call.function.arguments), fontFamily = FontFamily.Monospace, fontSize = 13.sp) },
            confirmButton = { Button(onClick = { vm.answerApproval(true) }) { Text("Allow") } },
            dismissButton = { OutlinedButton(onClick = { vm.answerApproval(false) }) { Text("Deny") } },
        )
    }
}

private fun prettyArgs(json: String): String =
    Regex("\"command\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)?.replace("\\n", "\n")?.replace("\\\"", "\"")
        ?: json.take(1500)

@Composable
private fun MessageItem(m: ChatMessage) {
    when (m.role) {
        "user" -> Bubble(m.content.orEmpty(), fromUser = true)
        "assistant" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!m.content.isNullOrBlank()) Bubble(m.content!!, fromUser = false)
            m.toolCalls.orEmpty().forEach { ToolChip("▶ ${it.function.name}", summarize(it.function.arguments)) }
        }
        "tool" -> ToolChip("↳ result", m.content.orEmpty())
    }
}

private fun summarize(args: String) = args.replace(Regex("\\s+"), " ").take(160)

@Composable
private fun Bubble(text: String, fromUser: Boolean) {
    val bg = if (fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.fillMaxWidth(), contentAlignment = if (fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        SelectionContainer {
            Text(text, Modifier.background(bg, RoundedCornerShape(12.dp)).padding(12.dp))
        }
    }
}

@Composable
private fun ToolChip(title: String, body: String) {
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(8.dp))
            .clickable { open = !open }.padding(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        Text(
            if (open) body else body.lineSequence().firstOrNull().orEmpty().take(120),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val s = vm.settings
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(s.model) }
    var baseUrl by remember { mutableStateOf(s.baseUrl) }
    var hit by remember { mutableStateOf(num(s.priceHit)) }
    var miss by remember { mutableStateOf(num(s.priceMiss)) }
    var out by remember { mutableStateOf(num(s.priceOut)) }
    var limit by remember { mutableStateOf(num(s.limitUsd)) }
    var shell by remember { mutableStateOf(s.autoApproveShell) }
    var writes by remember { mutableStateOf(s.autoApproveWrites) }
    var saved by remember { mutableStateOf(false) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = { TextButton(onClick = { vm.screen = Screen.Projects }) { Text("Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("DeepSeek API", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                key, { key = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(if (vm.hasApiKey) "API key (saved, type to replace)" else "API key") },
                visualTransformation = PasswordVisualTransformation(),
            )
            OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Model") })
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { vm.loadModels() }) { Text("Load models") }
            }
            if (vm.models.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.models.forEach { m -> OutlinedButton(onClick = { model = m }) { Text(m) } }
            }
            OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("API base URL") })
            Text("Keep one model per chat: switching models starts a cold cache.", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            Text("Prices (USD per 1M tokens)", style = MaterialTheme.typography.titleMedium)
            Text("Copy these from DeepSeek's pricing page for your model.", style = MaterialTheme.typography.bodySmall)
            NumberField("Input, cache hit", hit) { hit = it }
            NumberField("Input, cache miss", miss) { miss = it }
            NumberField("Output", out) { out = it }
            NumberField("Spending limit (USD)", limit) { limit = it }
            CostBar(vm)
            OutlinedButton(onClick = { vm.resetSpending() }) { Text("Reset spending counter") }

            HorizontalDivider()
            Text("Approvals", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Run file writes and edits without asking", writes) { writes = it }
            ToggleRow("Run shell commands without asking", shell) { shell = it }

            Button(onClick = {
                vm.saveSettings(
                    AppSettings(
                        model = model.trim().ifEmpty { AppSettings().model },
                        baseUrl = baseUrl.trim().ifEmpty { AppSettings().baseUrl },
                        priceHit = hit.toDoubleOrNull() ?: 0.0,
                        priceMiss = miss.toDoubleOrNull() ?: 0.0,
                        priceOut = out.toDoubleOrNull() ?: 0.0,
                        limitUsd = (limit.toDoubleOrNull() ?: 1.0).coerceAtLeast(0.01),
                        autoApproveShell = shell,
                        autoApproveWrites = writes,
                    ),
                    apiKey = key.takeIf { it.isNotBlank() },
                )
                key = ""; saved = true
            }, Modifier.fillMaxWidth()) { Text("Save") }
            if (saved) Text("Saved.", color = MaterialTheme.colorScheme.primary)
            vm.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

private fun num(d: Double) = if (d == 0.0) "" else d.toBigDecimal().stripTrailingZeros().toPlainString()

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, { onChange(it.filter { c -> c.isDigit() || c == '.' }) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(vm: MainViewModel) {
    val root = vm.workspaceDir ?: return
    var dir by remember { mutableStateOf(root) }
    var open by remember { mutableStateOf<File?>(null) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(open?.name ?: dir.relativeTo(root).path.ifEmpty { vm.project ?: "" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                TextButton(onClick = {
                    when {
                        open != null -> open = null
                        dir != root -> dir = dir.parentFile ?: root
                        else -> vm.screen = Screen.Chat
                    }
                }) { Text("Back") }
            },
        )
    }) { pad ->
        val f = open
        if (f != null) {
            val text = remember(f) { if (f.length() > 500_000) "(file too large to show)" else runCatching { f.readText() }.getOrElse { "(cannot read)" } }
            SelectionContainer {
                Text(text, Modifier.padding(pad).padding(12.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        } else {
            val entries = remember(dir, vm.messages.size) { dir.listFiles().orEmpty().sortedWith(compareBy({ !it.isDirectory }, { it.name })) }
            LazyColumn(Modifier.padding(pad)) {
                item { Text("Stored at ${root.path}", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall) }
                if (entries.isEmpty()) item { Text("Empty", Modifier.padding(16.dp)) }
                items(entries) { e ->
                    Text(
                        if (e.isDirectory) "${e.name}/" else e.name,
                        Modifier.fillMaxWidth().clickable { if (e.isDirectory) dir = e else open = e }.padding(16.dp),
                        fontFamily = FontFamily.Monospace,
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
