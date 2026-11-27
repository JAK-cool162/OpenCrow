package dev.opencrow.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencrow.agent.ChatMessage
import dev.opencrow.agent.ToolCall
import dev.opencrow.cost.DeepSeekPricing
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: MainViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var confirmNewChat by remember { mutableStateOf(false) }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { DrawerContent(vm) { scope.launch { drawer.close() } } },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    navigationIcon = { IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, "Projects") } },
                    title = {
                        Column {
                            Text(vm.project ?: "OpenCrow", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (vm.settings.model == DeepSeekPricing.PRO) "DeepSeek V4 Pro" else "DeepSeek Flash",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    actions = {
                        if (vm.project != null) {
                            IconButton(onClick = { vm.screen = Screen.Files }) { Icon(Icons.AutoMirrored.Filled.List, "Files") }
                            IconButton(onClick = { confirmNewChat = true }, enabled = !vm.running && vm.messages.isNotEmpty()) {
                                Icon(Icons.Filled.Edit, "New chat")
                            }
                        }
                    },
                )
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
                if (vm.project == null) {
                    NoProject(vm, Modifier.weight(1f))
                } else {
                    ChatList(vm, Modifier.weight(1f))
                    Banners(vm)
                    Composer(vm)
                    StatsRow(vm)
                }
            }
        }
    }
    if (confirmNewChat) {
        AlertDialog(
            onDismissRequest = { confirmNewChat = false },
            title = { Text("Start a new chat?") },
            text = { Text("The current conversation is cleared. Files in the project stay. A new chat starts with an empty cache.") },
            confirmButton = { Button(onClick = { confirmNewChat = false; vm.newChat() }) { Text("New chat") } },
            dismissButton = { TextButton(onClick = { confirmNewChat = false }) { Text("Cancel") } },
        )
    }
    vm.pending?.let { ApprovalDialog(vm, it) }
}

// ---------------- drawer ----------------

@Composable
private fun DrawerContent(vm: MainViewModel, close: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Row(Modifier.padding(vertical = 18.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AppLogo(40)
                Text("OpenCrow", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
            }
            Button(onClick = { creating = true }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(18.dp)) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text("New project")
            }
            (vm.update as? UpdateState.Available)?.let {
                Spacer(Modifier.height(10.dp))
                Surface(
                    Modifier.fillMaxWidth().clickable { vm.screen = Screen.Settings; close() },
                    shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text("Update available: ${it.release.name}. Tap to install.", Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("Projects", Modifier.padding(start = 8.dp, top = 20.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f)) {
                if (vm.projects.isEmpty()) item {
                    Text("Your projects appear here.", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(vm.projects) { p ->
                    NavigationDrawerItem(
                        label = { Text(p, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        selected = p == vm.project,
                        onClick = { vm.openProject(p); close() },
                        badge = {
                            IconButton(onClick = { deleting = p }, Modifier.size(32.dp)) {
                                Icon(Icons.Filled.Delete, "Delete", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                    )
                }
            }
            CostCard(vm)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { vm.screen = Screen.Settings; close() }, Modifier.fillMaxWidth().height(50.dp).navigationBarsPadding(), shape = RoundedCornerShape(18.dp)) {
                Icon(Icons.Filled.Settings, null); Spacer(Modifier.width(8.dp)); Text("Settings")
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    if (creating) NewProjectDialog(vm, onDone = { creating = false; if (vm.project != null) close() })
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"$name\"?") },
            text = { Text("This deletes the project's files and chat from the phone.") },
            confirmButton = { Button(onClick = { vm.deleteProject(name); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NewProjectDialog(vm: MainViewModel, onDone: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("New project") },
        text = {
            OutlinedTextField(
                name, { name = it; error = null }, singleLine = true, placeholder = { Text("my-app") },
                isError = error != null, supportingText = error?.let { { Text(it) } }, shape = RoundedCornerShape(14.dp),
            )
        },
        confirmButton = { Button(onClick = { error = vm.createProject(name); if (error == null) onDone() }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
fun CostCard(vm: MainViewModel) {
    val c = vm.cost
    val u = c.usage
    val limit = vm.settings.limitUsd
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Spent ${usd(c.costUsd)}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Text("of ${usd(limit)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            androidx.compose.material3.LinearProgressIndicator(
                progress = { (c.costUsd / limit).toFloat().coerceIn(0f, 1f) },
                Modifier.fillMaxWidth().clip(CircleShape),
            )
            val rate = if (u.inputTokens == 0L) "–" else "%.0f%%".format(u.cacheHitRate * 100)
            Text(
                "Cache hit $rate" + if (c.uncachedUsd > c.costUsd) " · saved ${usd(c.uncachedUsd - c.costUsd)}" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

fun usd(d: Double) = if (d > 0 && d < 0.01) "$%.4f".format(d) else "$%.2f".format(d)

fun compact(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "%.1fK".format(n / 1e3)
    else -> n.toString()
}

@Composable
private fun NoProject(vm: MainViewModel, modifier: Modifier) {
    var creating by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        AppLogo(72)
        Spacer(Modifier.height(20.dp))
        Text("Create a project to start", style = MaterialTheme.typography.titleLarge)
        Text("Each project is a folder the agent works in, with its own chat.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(20.dp))
        Button(onClick = { creating = true }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text("New project") }
    }
    if (creating) NewProjectDialog(vm) { creating = false }
}

// ---------------- chat ----------------

@Composable
private fun ChatList(vm: MainViewModel, modifier: Modifier) {
    val list = rememberLazyListState()
    val visible = vm.messages.filter { it.role == "user" || it.role == "assistant" }
    val results = remember(vm.messages.size) { vm.messages.filter { it.role == "tool" }.associateBy { it.toolCallId } }
    LaunchedEffect(visible.size, vm.running, vm.streamingText.length / 120, vm.activity) {
        val count = visible.size + if (vm.running) 1 else 0
        if (count > 0) list.animateScrollToItem(count - 1, scrollOffset = Int.MAX_VALUE / 2)
    }
    if (visible.isEmpty() && !vm.running) {
        EmptyChat(vm, modifier)
        return
    }
    LazyColumn(modifier.fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(visible) { m ->
            if (m.role == "user") UserBubble(m.content.orEmpty())
            else AssistantMessage(m, results, isLast = m === visible.last() && !vm.running)
        }
        if (vm.running) item { LiveTurn(vm) }
    }
}

@Composable
private fun EmptyChat(vm: MainViewModel, modifier: Modifier) {
    val ideas = listOf(
        "Build a to-do web app in one HTML file",
        "Explain what's in this project",
        "Write a shell script that backs up my photos folder",
    ) + if (vm.storageReady) listOf("List what's on my USB drive") else emptyList()
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("What should we build?", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))
        ideas.forEach { idea ->
            Surface(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { vm.send(idea) },
                shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer,
            ) { Text(idea, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                text,
                Modifier.widthIn(max = 320.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
private fun AssistantMessage(m: ChatMessage, results: Map<String?, ChatMessage>, isLast: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        m.reasoningContent?.takeIf { it.isNotBlank() }?.let { ThinkingBlock(it, live = false) }
        m.toolCalls.orEmpty().forEach { ToolCard(it, results[it.id]?.content) }
        if (!m.content.isNullOrBlank()) {
            Markdown(m.content!!)
            if (isLast) MessageActions(m.content!!)
        }
    }
}

@Composable
private fun LiveTurn(vm: MainViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vm.streamingReasoning.isNotBlank()) ThinkingBlock(vm.streamingReasoning, live = vm.streamingText.isEmpty())
        if (vm.streamingText.isNotEmpty()) Markdown(vm.streamingText)
        vm.activity?.let { ActivityRow(it) }
    }
}

@Composable
private fun ActivityRow(text: String) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha",
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Text("$text…", Modifier.padding(start = 10.dp).alpha(pulse), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ThinkingBlock(text: String, live: Boolean) {
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { open = !open }
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (live) "Thinking" else "Thought", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Text(
                text.trim(), Modifier.padding(top = 6.dp).heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun args(call: ToolCall): JsonObject? = runCatching { Json.parseToJsonElement(call.function.arguments).jsonObject }.getOrNull()
private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull

private fun toolTitle(call: ToolCall): Pair<String, String> {
    val a = args(call)
    return when (call.function.name) {
        "read_file" -> "Read" to (a?.s("path") ?: "")
        "write_file" -> "Wrote" to (a?.s("path") ?: "")
        "edit_file" -> "Edited" to (a?.s("path") ?: "")
        "list_dir" -> "Listed" to (a?.s("path") ?: ".")
        "search" -> "Searched" to (a?.s("pattern") ?: "")
        "run_shell" -> "Ran" to (a?.s("command") ?: "")
        else -> call.function.name to ""
    }
}

@Composable
private fun ToolCard(call: ToolCall, result: String?) {
    var open by remember { mutableStateOf(false) }
    val (verb, target) = toolTitle(call)
    val failed = result != null && (result.startsWith("Error") || result.contains("declined") || Regex("\\[exit code [1-9]").containsMatchIn(result))
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable { open = !open }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Build, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(verb, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(
                target.lineSequence().firstOrNull().orEmpty(), Modifier.weight(1f).padding(start = 8.dp),
                fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                result == null -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                failed -> Icon(Icons.Filled.Close, "Failed", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                else -> Icon(Icons.Filled.Check, "Done", Modifier.size(16.dp), tint = MaterialTheme.success)
            }
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val a = args(call)
                val detail = when (call.function.name) {
                    "write_file" -> a?.s("content")
                    "edit_file" -> "- ${a?.s("old_string")}\n+ ${a?.s("new_string")}"
                    "run_shell" -> "$ ${a?.s("command")}"
                    else -> null
                }
                detail?.let { MonoBox(it) }
                result?.let { MonoBox(it) }
            }
        }
    }
}

@Composable
private fun MonoBox(text: String) {
    SelectionContainer {
        Text(
            text.take(8000),
            Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())
                .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(10.dp)).padding(10.dp),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
        )
    }
}

@Composable
private fun MessageActions(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    Row {
        IconButton(onClick = { clipboard.setText(AnnotatedString(text)); copied = true }, Modifier.size(36.dp)) {
            if (copied) Icon(Icons.Filled.Check, "Copied", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            else CopyIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Banners(vm: MainViewModel) {
    val err = vm.error
    val note = vm.notice
    if (err == null && note == null) return
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (err != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, null, Modifier.size(18.dp))
            Text(err ?: note!!, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.bodySmall)
            IconButton(onClick = { vm.error = null; vm.notice = null }, Modifier.size(32.dp)) { Icon(Icons.Filled.Close, "Dismiss", Modifier.size(16.dp)) }
        }
    }
}

@Composable
private fun Composer(vm: MainViewModel) {
    var input by remember { mutableStateOf("") }
    Surface(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp),
        shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
            TextField(
                input, { input = it }, Modifier.weight(1f),
                placeholder = { Text("Message or ask for a task…") },
                maxLines = 6,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            val canSend = input.isNotBlank() && !vm.running
            Box(
                Modifier.padding(bottom = 6.dp).size(44.dp).clip(CircleShape)
                    .background(if (vm.running || canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest)
                    .clickable(enabled = vm.running || canSend) {
                        if (vm.running) vm.stop() else { vm.send(input); input = "" }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (vm.running) Box(Modifier.size(14.dp).background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(3.dp)))
                else Icon(
                    Icons.AutoMirrored.Filled.Send, "Send", Modifier.size(20.dp),
                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatsRow(vm: MainViewModel) {
    val s = vm.chatStats
    val parts = buildList {
        add("${s.turns} turns · ${s.steps} steps")
        add("${compact(s.tokens)} tok")
        s.hitRate?.let { add("%.0f%% cached".format(it * 100)) }
        add(usd(s.costUsd))
    }
    Text(
        parts.joinToString("  ·  "),
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ApprovalDialog(vm: MainViewModel, p: PendingApproval) {
    var always by remember { mutableStateOf(false) }
    val a = args(p.call)
    val isShell = p.call.function.name == "run_shell"
    val title = when {
        isShell -> "Run this command?"
        p.outsideProject -> "Change a file outside the project?"
        else -> "Allow ${p.call.function.name}?"
    }
    val body = when (p.call.function.name) {
        "run_shell" -> "$ " + (a?.s("command") ?: p.call.function.arguments)
        "write_file" -> "Write ${a?.s("path")}\n\n" + (a?.s("content") ?: "").take(1200)
        "edit_file" -> "Edit ${a?.s("path")}\n\n- ${a?.s("old_string")}\n+ ${a?.s("new_string")}".take(1500)
        else -> p.call.function.arguments.take(1500)
    }
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Filled.Warning, null) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MonoBox(body)
                if (isShell) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { always = !always }) {
                    Checkbox(always, { always = it })
                    Text("Don't ask again for commands", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { Button(onClick = { vm.answerApproval(true, alwaysShell = always) }) { Text("Allow") } },
        dismissButton = { FilledTonalButton(onClick = { vm.answerApproval(false) }) { Text("Deny") } },
    )
}
