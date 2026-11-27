package dev.opencrow.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencrow.agent.ChatMessage
import dev.opencrow.agent.ToolCall
import dev.opencrow.cost.DeepSeekPricing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Click without the Material ripple: DeepSeek Harness rows only change ink color. */
@Composable
fun Modifier.quietClick(onClick: () -> Unit): Modifier =
    this.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)

@Composable
fun HomeScreen(vm: MainViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var confirmNewChat by remember { mutableStateOf(false) }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { DrawerContent(vm) { scope.launch { drawer.close() } } },
    ) {
        Column(Modifier.fillMaxSize().background(Ds.bgBase).statusBarsPadding().imePadding()) {
            TopBar(vm, onMenu = { scope.launch { drawer.open() } }, onNewChat = { confirmNewChat = true })
            if (vm.project == null) {
                NoProject(vm, Modifier.weight(1f))
            } else {
                ChatList(vm, Modifier.weight(1f))
                StatusLine(vm)
                Composer(vm)
                StatsRow(vm)
            }
        }
    }
    if (confirmNewChat) {
        AlertDialog(
            onDismissRequest = { confirmNewChat = false },
            containerColor = Ds.layer1,
            title = { Text("Start a new chat?") },
            text = { Text("The conversation is cleared; the project's files stay. A new chat starts with an empty cache.", color = Ds.labelSecondary) },
            confirmButton = { Button(onClick = { confirmNewChat = false; vm.newChat() }) { Text("New chat") } },
            dismissButton = { TextButton(onClick = { confirmNewChat = false }) { Text("Cancel", color = Ds.labelSecondary) } },
        )
    }
    vm.pending?.let { ApprovalDialog(vm, it) }
}

// ---------------- top bar ----------------

@Composable
private fun TopBar(vm: MainViewModel, onMenu: () -> Unit, onNewChat: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenu) { SidebarGlyph(Ds.labelPrimary) }
        Text(
            vm.project ?: "OpenCrow", Modifier.weight(1f).padding(start = 4.dp),
            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium), color = Ds.labelPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (vm.project != null) {
            IconButton(onClick = { vm.screen = Screen.Files }) { Icon(Icons.AutoMirrored.Outlined.List, "Files", tint = Ds.labelPrimary) }
            IconButton(onClick = onNewChat, enabled = !vm.running && vm.messages.isNotEmpty()) {
                Icon(Icons.Outlined.Edit, "New chat", tint = if (!vm.running && vm.messages.isNotEmpty()) Ds.labelPrimary else Ds.labelCaption)
            }
        }
    }
}

/** Panel-with-sidebar glyph, like DSH's sidebar toggle. */
@Composable
private fun SidebarGlyph(color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val stroke = 1.8.dp.toPx()
        val r = 4.dp.toPx()
        drawRoundRect(color, cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
            topLeft = Offset(stroke / 2, stroke / 2 + 1.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke - 2.dp.toPx()))
        val x = size.width * 0.36f
        drawLine(color, Offset(x, 2.dp.toPx()), Offset(x, size.height - 2.dp.toPx()), stroke)
    }
}

// ---------------- drawer ----------------

@Composable
private fun DrawerContent(vm: MainViewModel, close: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    ModalDrawerSheet(drawerContainerColor = Ds.bgBase, drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 14.dp)) {
            Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                AppLogo(36)
                Text("OpenCrow", Modifier.padding(start = 12.dp), style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold), color = Ds.labelPrimary)
            }
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(16.dp)).background(Ds.labelPrimary).clickable { creating = true },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Add, null, tint = Ds.bgBase, modifier = Modifier.size(20.dp))
                Text("New project", Modifier.padding(start = 8.dp), color = Ds.bgBase, fontWeight = FontWeight.Medium)
            }
            (vm.update as? UpdateState.Available)?.let {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ds.layer1)
                        .border(0.5.dp, Ds.borderL2, RoundedCornerShape(16.dp))
                        .clickable { vm.screen = Screen.Settings; close() }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).background(Ds.accent, CircleShape))
                    Text("Update available · tap to install", Modifier.padding(start = 10.dp), fontSize = 14.sp, color = Ds.labelPrimary)
                }
            }
            Text("Projects", Modifier.padding(start = 8.dp, top = 22.dp, bottom = 6.dp), fontSize = 13.sp, color = Ds.labelCaption)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (vm.projects.isEmpty()) item {
                    Text("Your projects appear here.", Modifier.padding(8.dp), fontSize = 14.sp, color = Ds.labelTertiary)
                }
                items(vm.projects) { p ->
                    val selected = p == vm.project
                    Row(
                        Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Ds.layer2 else Color.Transparent)
                            .clickable { vm.openProject(p); close() }.padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(p, Modifier.weight(1f), fontSize = 15.sp, color = if (selected) Ds.labelPrimary else Ds.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { deleting = p }, Modifier.size(40.dp)) {
                            Icon(Icons.Outlined.Delete, "Delete", Modifier.size(18.dp), tint = Ds.labelCaption)
                        }
                    }
                }
            }
            CostCard(vm)
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).clickable { vm.screen = Screen.Settings; close() }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Settings, null, Modifier.size(20.dp), tint = Ds.labelSecondary)
                Text("Settings", Modifier.padding(start = 12.dp), fontSize = 15.sp, color = Ds.labelSecondary)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    if (creating) NewProjectDialog(vm, onDone = { creating = false; if (vm.project != null) close() })
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Ds.layer1,
            title = { Text("Delete \"$name\"?") },
            text = { Text("This deletes the project's files and chat from the phone.", color = Ds.labelSecondary) },
            confirmButton = { Button(onClick = { vm.deleteProject(name); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel", color = Ds.labelSecondary) } },
        )
    }
}

@Composable
private fun NewProjectDialog(vm: MainViewModel, onDone: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = Ds.layer1,
        title = { Text("New project") },
        text = {
            OutlinedTextField(
                name, { name = it; error = null }, singleLine = true, placeholder = { Text("my-app") },
                isError = error != null, supportingText = error?.let { { Text(it) } }, shape = RoundedCornerShape(14.dp),
            )
        },
        confirmButton = { Button(onClick = { error = vm.createProject(name); if (error == null) onDone() }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel", color = Ds.labelSecondary) } },
    )
}

@Composable
fun CostCard(vm: MainViewModel) {
    val c = vm.cost
    val u = c.usage
    val limit = vm.settings.limitUsd
    val frac = (c.costUsd / limit).toFloat().coerceIn(0f, 1f)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ds.layer1)
            .border(0.5.dp, Ds.borderL2, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(usd(c.costUsd), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ds.labelPrimary)
            Text("of ${usd(limit)}", fontSize = 13.sp, color = Ds.labelTertiary)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Ds.layer3)) {
            Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(CircleShape).background(if (frac > 0.8f) Ds.error else Ds.accent))
        }
        val rate = if (u.inputTokens == 0L) "–" else "%.0f%%".format(u.cacheHitRate * 100)
        Text(
            "Cache hit $rate" + if (c.uncachedUsd > c.costUsd) " · saved ${usd(c.uncachedUsd - c.costUsd)}" else "",
            fontSize = 12.sp, color = Ds.labelTertiary,
        )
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
        AppLogo(56)
        Spacer(Modifier.height(20.dp))
        Text("Create a project to start", fontSize = 22.sp, color = Ds.labelPrimary)
        Spacer(Modifier.height(6.dp))
        Text("Each project is a folder the agent works in, with its own chat.", fontSize = 14.sp, color = Ds.labelTertiary)
        Spacer(Modifier.height(24.dp))
        Button(onClick = { creating = true }) { Text("New project") }
    }
    if (creating) NewProjectDialog(vm) { creating = false }
}

// ---------------- transcript ----------------

/** One user message and everything the agent did in reply. */
private data class Turn(
    val ordinal: Int,
    val user: ChatMessage,
    val steps: List<ChatMessage>,
    val answer: ChatMessage?,
)

private fun turnsOf(messages: List<ChatMessage>): List<Turn> {
    val out = mutableListOf<Turn>()
    var user: ChatMessage? = null
    var steps = mutableListOf<ChatMessage>()
    fun close() {
        val u = user ?: return
        val assistants = steps.filter { it.role == "assistant" }
        val last = assistants.lastOrNull()
        val answer = last?.takeIf { it.toolCalls.isNullOrEmpty() && !it.content.isNullOrBlank() }
        out += Turn(out.size, u, steps.filter { it.role == "assistant" }, answer)
    }
    for (m in messages) {
        when (m.role) {
            "user" -> { close(); user = m; steps = mutableListOf() }
            "assistant" -> steps += m
        }
    }
    close()
    return out
}

@Composable
private fun ChatList(vm: MainViewModel, modifier: Modifier) {
    val list = rememberLazyListState()
    val turns = remember(vm.messages.size) { turnsOf(vm.messages) }
    val results = remember(vm.messages.size) { vm.messages.filter { it.role == "tool" }.associate { it.toolCallId to it.content.orEmpty() } }
    LaunchedEffect(turns.size, vm.messages.size, vm.streamingText.length / 160, vm.running) {
        if (turns.isNotEmpty()) list.animateScrollToItem(turns.size - 1, scrollOffset = 100_000)
    }
    if (turns.isEmpty() && !vm.running) {
        EmptyChat(vm, modifier)
        return
    }
    LazyColumn(
        modifier.fillMaxWidth(), state = list,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        items(turns, key = { it.ordinal }) { t ->
            val live = vm.running && t === turns.last()
            TurnView(vm, t, results, live)
        }
    }
}

@Composable
private fun EmptyChat(vm: MainViewModel, modifier: Modifier) {
    val ideas = buildList {
        add("Build a to-do app in one HTML file")
        add("Explain what's in this project")
        add("Write a script that tidies my Downloads folder")
        if (vm.storageReady) add("What's on my USB drive?")
    }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppLogo(48)
        Spacer(Modifier.height(18.dp))
        Text("What can I help you build?", fontSize = 22.sp, color = Ds.labelPrimary)
        Spacer(Modifier.height(24.dp))
        ideas.forEach { idea ->
            Text(
                idea,
                Modifier.padding(vertical = 4.dp).clip(RoundedCornerShape(999.dp))
                    .border(0.5.dp, Ds.borderL2, RoundedCornerShape(999.dp))
                    .clickable { vm.send(idea) }.padding(horizontal = 16.dp, vertical = 10.dp),
                fontSize = 14.sp, color = Ds.labelSecondary,
            )
        }
    }
}

@Composable
private fun TurnView(vm: MainViewModel, t: Turn, results: Map<String?, String>, live: Boolean) {
    Column {
        UserBubble(t.user.content.orEmpty())
        Spacer(Modifier.height(20.dp))
        var open by remember(t.ordinal) { mutableStateOf(false) }
        val expanded = open || live
        ProcessHeader(vm, t, live, expanded) { if (!live) open = !open }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!live) vm.turnUsage[t.ordinal]?.let { UsageRow(it) }
                t.steps.forEach { m ->
                    m.reasoningContent?.takeIf { it.isNotBlank() }?.let { ThoughtRow(it, live = false) }
                    if (m !== t.answer && !m.content.isNullOrBlank()) {
                        Text(m.content!!.trim(), Modifier.padding(start = 22.dp, top = 2.dp, bottom = 2.dp), fontSize = 14.sp, lineHeight = 22.sp, color = Ds.labelSecondary)
                    }
                    m.toolCalls.orEmpty().forEach { ToolRow(vm, it, results[it.id]) }
                }
                if (live && vm.streamingReasoning.isNotBlank() && vm.streamingText.isEmpty()) ThoughtRow(vm.streamingReasoning, live = true)
            }
        }
        val answer = if (live) vm.streamingText.takeIf { it.isNotEmpty() } else t.answer?.content
        if (!answer.isNullOrBlank()) {
            Spacer(Modifier.height(16.dp))
            Markdown(answer)
            if (!live) {
                Spacer(Modifier.height(12.dp))
                MessageActions(answer)
            }
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                text,
                Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp)).background(Ds.bubble)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                fontSize = 16.sp, lineHeight = 24.sp, color = Ds.labelPrimary,
            )
        }
    }
}

/** "Completed in 3s ⌄" / shimmering "Working · 5s", with a hairline underneath. */
@Composable
private fun ProcessHeader(vm: MainViewModel, t: Turn, live: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (live) LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val label = if (live) {
        val secs = ((now - vm.turnStartedAt) / 1000).coerceAtLeast(0)
        listOfNotNull(vm.activity ?: "Working", "${secs}s").joinToString(" · ")
    } else {
        val tu = vm.turnUsage[t.ordinal]
        val toolCount = t.steps.sumOf { it.toolCalls.orEmpty().size }
        val base = if (t.answer == null && t.steps.isNotEmpty()) "Stopped" else if (tu != null && tu.seconds > 0) "Completed in ${tu.seconds}s" else "Completed"
        listOfNotNull(
            base,
            if (toolCount > 0) "$toolCount ${if (toolCount == 1) "step" else "steps"}" else null,
            tu?.let { usd(it.costUsd) },
        ).joinToString(" · ")
    }
    Column(Modifier.fillMaxWidth().quietClick(onToggle)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (live) ShimmerText(label) else Text(label, fontSize = 14.sp, color = Ds.labelTertiary)
            if (!live) Icon(
                Icons.Outlined.KeyboardArrowDown, null,
                Modifier.padding(start = 4.dp).size(16.dp).rotate(if (expanded) 180f else 0f), tint = Ds.labelTertiary,
            )
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Ds.borderL2))
    }
}

@Composable
private fun ShimmerText(text: String) {
    val x by rememberInfiniteTransition(label = "shimmer").animateFloat(
        -300f, 900f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "x",
    )
    val brush = Brush.linearGradient(
        listOf(Ds.labelTertiary, Ds.labelPrimary, Ds.labelTertiary),
        start = Offset(x, 0f), end = Offset(x + 220f, 0f),
    )
    Text(text, style = LocalTextStyle.current.copy(brush = brush, fontSize = 14.sp))
}

/** Where this turn's money went: cached input, uncached input, output (thinking included). */
@Composable
private fun UsageRow(t: TurnUsage) {
    val u = t.usage
    val rate = if (u.inputTokens > 0) " (%.0f%% cached)".format(u.cacheHitRate * 100) else ""
    ProcessRow(glyph = { Text("$", fontSize = 12.sp, color = Ds.labelTertiary) }) {
        Text(
            "${compact(u.inputTokens)} in$rate · ${compact(u.outputTokens)} out · ${t.requests} ${if (t.requests == 1) "request" else "requests"} · ${usd(t.costUsd)}",
            fontSize = 13.sp, color = Ds.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "✦ Thought · first line…" — tap to read the whole reasoning. */
@Composable
private fun ThoughtRow(text: String, live: Boolean) {
    var open by remember { mutableStateOf(false) }
    val summary = text.trim().lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
    Column(Modifier.fillMaxWidth().quietClick { open = !open }) {
        ProcessRow(glyph = { Text("✦", fontSize = 12.sp, color = Ds.labelTertiary) }) {
            Text(if (live) "Thinking" else "Thought", fontSize = 13.sp, color = Ds.labelTertiary)
            if (!open) {
                Box(Modifier.padding(horizontal = 8.dp).size(2.dp).background(Ds.labelCaption, CircleShape))
                Text(summary, Modifier.weight(1f), fontSize = 13.sp, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AnimatedVisibility(open) {
            Text(
                text.trim(), Modifier.padding(start = 22.dp, top = 4.dp, bottom = 6.dp),
                fontSize = 13.sp, lineHeight = 20.sp, color = Ds.labelTertiary,
            )
        }
    }
}

/** One 24dp process row: 16dp leading glyph, 6dp gap, 13sp tertiary label. */
@Composable
private fun ProcessRow(glyph: @Composable () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { glyph() }
        Spacer(Modifier.width(6.dp))
        content()
    }
}

private fun args(call: ToolCall): JsonObject? = runCatching { Json.parseToJsonElement(call.function.arguments).jsonObject }.getOrNull()
private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull

private fun toolInfo(call: ToolCall): Triple<ImageVector, String, String> {
    val a = args(call)
    return when (call.function.name) {
        "read_file" -> Triple(Icons.Outlined.Info, "Read", a?.s("path") ?: "")
        "write_file" -> Triple(Icons.Outlined.Create, "Wrote", a?.s("path") ?: "")
        "edit_file" -> Triple(Icons.Outlined.Edit, "Edited", a?.s("path") ?: "")
        "list_dir" -> Triple(Icons.AutoMirrored.Outlined.List, "Listed", a?.s("path") ?: ".")
        "search" -> Triple(Icons.Outlined.Search, "Searched", a?.s("pattern") ?: "")
        "run_shell" -> Triple(Icons.Outlined.Build, "Ran", a?.s("command") ?: "")
        else -> Triple(Icons.Outlined.Build, call.function.name, "")
    }
}

@Composable
private fun ToolRow(vm: MainViewModel, call: ToolCall, result: String?) {
    var open by remember { mutableStateOf(false) }
    val (icon, verb, target) = toolInfo(call)
    val failed = result != null && (result.startsWith("Error") || result.contains("declined") || Regex("\\[exit code [1-9]").containsMatchIn(result))
    Column(Modifier.fillMaxWidth().quietClick { open = !open }) {
        ProcessRow(glyph = { Icon(icon, null, Modifier.size(14.dp), tint = Ds.labelTertiary) }) {
            Text(verb, fontSize = 13.sp, color = Ds.labelTertiary)
            Text(
                target.lineSequence().firstOrNull().orEmpty(), Modifier.weight(1f).padding(start = 6.dp),
                fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val htmlPath = target.takeIf { (call.function.name == "write_file" || call.function.name == "edit_file") && (it.endsWith(".html", true) || it.endsWith(".htm", true)) }
            when {
                result == null -> Box(Modifier.size(6.dp).background(Ds.accent, CircleShape))
                failed -> Text("failed", fontSize = 12.sp, color = Ds.error)
                htmlPath != null -> Text(
                    "Preview",
                    Modifier.clip(RoundedCornerShape(999.dp)).background(Ds.accent).clickable { vm.openPreview(htmlPath) }
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium,
                )
                else -> Unit
            }
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 22.dp, top = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val a = args(call)
                when (call.function.name) {
                    "write_file" -> a?.s("content")?.let { CodeBlock(a.s("path")?.substringAfterLast('.') ?: "", it.take(6000)) }
                    "edit_file" -> MonoBox("- ${a?.s("old_string")}\n+ ${a?.s("new_string")}")
                    "run_shell" -> MonoBox("$ ${a?.s("command")}\n\n${result.orEmpty()}")
                    else -> Unit
                }
                if (call.function.name != "run_shell") result?.let { MonoBox(it) }
            }
        }
    }
}

@Composable
private fun MonoBox(text: String) {
    SelectionContainer {
        Text(
            text.take(8000),
            Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)).background(Ds.layer1)
                .verticalScroll(rememberScrollState()).padding(12.dp),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, color = Ds.labelSecondary,
        )
    }
}

@Composable
private fun MessageActions(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).clickable { clipboard.setText(AnnotatedString(text)); copied = true },
            contentAlignment = Alignment.Center,
        ) {
            if (copied) Icon(Icons.Filled.Check, "Copied", Modifier.size(16.dp), tint = Ds.labelTertiary)
            else CopyIcon(Modifier.size(16.dp), Ds.labelTertiary)
        }
    }
}

// ---------------- composer ----------------

@Composable
private fun StatusLine(vm: MainViewModel) {
    val msg = vm.error ?: vm.notice ?: return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).quietClick { vm.error = null; vm.notice = null },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Warning, null, Modifier.size(15.dp), tint = if (vm.error != null) Ds.error else Ds.labelTertiary)
        Text(msg, Modifier.padding(start = 8.dp), fontSize = 13.sp, color = if (vm.error != null) Ds.error else Ds.labelTertiary)
    }
}

@Composable
private fun Composer(vm: MainViewModel) {
    var input by remember { mutableStateOf("") }
    var modelMenu by remember { mutableStateOf(false) }
    val canSend = input.isNotBlank() && !vm.running
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(28.dp)).background(Ds.input)
            .border(0.5.dp, Ds.borderL2, RoundedCornerShape(28.dp)).padding(top = 8.dp),
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 18.dp, vertical = 8.dp)) {
            if (input.isEmpty()) Text("Message or run a task…", fontSize = 16.sp, color = Ds.labelCaption)
            BasicTextField(
                input, { input = it }, Modifier.fillMaxWidth().heightIn(max = 160.dp),
                textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = Ds.labelPrimary),
                cursorBrush = SolidColor(Ds.accent),
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Row(
                    Modifier.clip(RoundedCornerShape(999.dp)).background(Ds.selector).clickable(enabled = !vm.running) { modelMenu = true }
                        .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        (if (vm.settings.model == DeepSeekPricing.PRO) "V4 Pro" else "Flash") + " · " +
                            when (vm.settings.thinking) { "off" -> "No thinking"; "low" -> "Think low"; else -> "Think high" },
                        fontSize = 13.sp, color = Ds.labelSecondary,
                    )
                    Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.padding(start = 2.dp).size(16.dp), tint = Ds.labelTertiary)
                }
                DropdownMenu(modelMenu, { modelMenu = false }, containerColor = Ds.layer1) {
                    Text("Model", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), fontSize = 12.sp, color = Ds.labelCaption)
                    DropdownMenuItem(
                        text = { Column { Text("DeepSeek Flash"); Text("Cheapest, good for most work", fontSize = 12.sp, color = Ds.labelTertiary) } },
                        onClick = { vm.setModel(DeepSeekPricing.FLASH); modelMenu = false },
                    )
                    DropdownMenuItem(
                        text = { Column { Text("DeepSeek V4 Pro"); Text("Smarter, about 4× the price", fontSize = 12.sp, color = Ds.labelTertiary) } },
                        onClick = { vm.setModel(DeepSeekPricing.PRO); modelMenu = false },
                    )
                    Text("Thinking", Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp), fontSize = 12.sp, color = Ds.labelCaption)
                    listOf(
                        Triple("high", "High", "Best results (default)"),
                        Triple("low", "Low", "Fewer thinking tokens, cheaper"),
                        Triple("off", "Off", "Cheapest and fastest; weaker on hard tasks"),
                    ).forEach { (id, title, desc) ->
                        DropdownMenuItem(
                            text = { Column { Text(title); Text(desc, fontSize = 12.sp, color = Ds.labelTertiary) } },
                            trailingIcon = { if (vm.settings.thinking == id) Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) },
                            onClick = { vm.setThinking(id); modelMenu = false },
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(36.dp).clip(CircleShape)
                    .background(if (vm.running || canSend) Ds.accent else Ds.layer3)
                    .clickable(enabled = vm.running || canSend) { if (vm.running) vm.stop() else { vm.send(input); input = "" } },
                contentAlignment = Alignment.Center,
            ) {
                if (vm.running) Box(Modifier.size(12.dp).background(Color.White, RoundedCornerShape(2.dp)))
                else ArrowUp(if (canSend) Color.White else Ds.labelCaption)
            }
        }
    }
}

@Composable
private fun ArrowUp(color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = 2.dp.toPx()
        val cx = size.width / 2
        drawLine(color, Offset(cx, size.height - 1.dp.toPx()), Offset(cx, 1.dp.toPx()), w, StrokeCap.Round)
        drawLine(color, Offset(cx, 1.dp.toPx()), Offset(cx - 5.dp.toPx(), 6.dp.toPx()), w, StrokeCap.Round)
        drawLine(color, Offset(cx, 1.dp.toPx()), Offset(cx + 5.dp.toPx(), 6.dp.toPx()), w, StrokeCap.Round)
    }
}

@Composable
private fun StatsRow(vm: MainViewModel) {
    val s = vm.chatStats
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Split by price class: cached input is ~1/50 of uncached and ~1/200 of output, so one
        // "tokens" total hides where the money goes.
        val u = s.usage
        Text("${s.turns} turns · ${s.steps} steps", fontSize = 12.sp, color = Ds.labelCaption)
        Spacer(Modifier.weight(1f))
        Text(
            "${compact(u.cacheHitTokens)} cached · ${compact(u.cacheMissTokens)} new · ${compact(u.outputTokens)} out · ${usd(s.costUsd)}",
            fontSize = 12.sp, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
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
        "write_file" -> "${a?.s("path")}\n\n" + (a?.s("content") ?: "").take(1200)
        "edit_file" -> "${a?.s("path")}\n\n- ${a?.s("old_string")}\n+ ${a?.s("new_string")}".take(1500)
        else -> p.call.function.arguments.take(1500)
    }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Ds.layer1,
        title = { Text(title, fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MonoBox(body)
                if (isShell) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.quietClick { always = !always }) {
                    Checkbox(always, { always = it })
                    Text("Don't ask again for commands", fontSize = 14.sp, color = Ds.labelSecondary)
                }
            }
        },
        confirmButton = { Button(onClick = { vm.answerApproval(true, alwaysShell = always) }) { Text("Allow") } },
        dismissButton = { TextButton(onClick = { vm.answerApproval(false) }) { Text("Deny", color = Ds.labelSecondary) } },
    )
}
