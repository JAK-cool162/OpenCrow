package dev.opencrow.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.material.icons.outlined.Person
import androidx.compose.ui.draw.scale
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.Crossfade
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DrawerValue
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
import androidx.compose.ui.graphics.asImageBitmap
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
import java.io.File
import kotlinx.serialization.json.jsonArray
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
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { DrawerContent(vm) { scope.launch { drawer.close() } } },
    ) {
        Column(Modifier.fillMaxSize().background(Ds.bgBase).statusBarsPadding().imePadding()) {
            TopBar(vm, onMenu = { scope.launch { drawer.open() } }, onNewChat = { vm.newChat() })
            if (vm.project == null) {
                NoProject(vm, Modifier.weight(1f))
            } else {
                ChatList(vm, Modifier.weight(1f))
                StatusLine(vm)
                if (!vm.onPc && !vm.running && vm.messages.none { it.role == "user" }) ModeToggle(vm)
                Composer(vm)
                if (!vm.onPc) StatsRow(vm)
            }
        }
    }
    vm.pending?.let { ApprovalDialog(vm, it) }
}

// ---------------- top bar ----------------

@Composable
private fun TopBar(vm: MainViewModel, onMenu: () -> Unit, onNewChat: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenu) { SidebarGlyph(Ds.labelPrimary) }
        Column(Modifier.weight(1f).padding(start = 2.dp)) {
            Text(
                if (vm.project == null) "OpenCrow" else vm.chatTitle ?: "New chat",
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium), color = Ds.labelPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            vm.project?.let { Text(it, fontSize = 12.sp, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (vm.project != null) {
            if (!vm.onPc) {
                if (vm.linuxInstalled) IconButton(onClick = { vm.screen = Screen.Display }) { MonitorGlyph(Ds.labelPrimary) }
                IconButton(onClick = { vm.screen = Screen.Files }) { Icon(Icons.AutoMirrored.Outlined.List, "Files", tint = Ds.labelPrimary) }
            }
            val canNew = !vm.running && vm.messages.any { it.role == "user" }
            IconButton(onClick = onNewChat, enabled = canNew) {
                Icon(Icons.Outlined.Edit, "New chat", tint = if (canNew) Ds.labelPrimary else Ds.labelCaption)
            }
        }
    }
}

/** A small monitor: opens the Linux screen. */
@Composable
private fun MonitorGlyph(color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val stroke = 1.8.dp.toPx()
        val r = 3.dp.toPx()
        drawRoundRect(color, cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
            topLeft = Offset(stroke / 2, 2.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height * 0.62f))
        val baseY = size.height * 0.62f + 2.dp.toPx() + stroke
        drawLine(color, Offset(size.width / 2, baseY), Offset(size.width / 2, size.height - 3.dp.toPx()), stroke)
        drawLine(color, Offset(size.width * 0.3f, size.height - 2.dp.toPx()), Offset(size.width * 0.7f, size.height - 2.dp.toPx()), stroke, StrokeCap.Round)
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
    var tab by remember { mutableStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var deletingProject by remember { mutableStateOf<String?>(null) }
    var deletingChat by remember { mutableStateOf<ChatInfo?>(null) }
    ModalDrawerSheet(drawerContainerColor = Ds.bgBase, drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 14.dp)) {
            Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                AppLogo(34)
                Text("OpenCrow", Modifier.padding(start = 12.dp), style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold), color = Ds.labelPrimary)
            }
            PrimaryAction(if (tab == 0) "New chat" else "New project", enabled = tab == 1 || (vm.project != null && !vm.running)) {
                if (tab == 0) { vm.newChat(); close() } else creating = true
            }
            (vm.update as? UpdateState.Available)?.let {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ds.layer1)
                        .border(0.5.dp, Ds.borderL2, RoundedCornerShape(14.dp))
                        .clickable { vm.screen = Screen.Settings; close() }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).background(Ds.accent, CircleShape))
                    Column(Modifier.padding(start = 10.dp)) {
                        Text("Update available · tap to see what's new", fontSize = 14.sp, color = Ds.labelPrimary)
                        it.changes.firstOrNull()?.notes?.lineSequence()?.firstOrNull()?.takeIf { l -> l.isNotBlank() }?.let { l ->
                            Text(l, fontSize = 12.sp, color = Ds.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Segmented(listOf("Chats", "Projects"), tab) { tab = it }
            Spacer(Modifier.height(10.dp))
            Crossfade(tab, Modifier.weight(1f), animationSpec = tween(180), label = "drawerTab") { shownTab ->
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (shownTab == 0) {
                    vm.project?.let { p ->
                        item { Text(p, Modifier.padding(start = 10.dp, bottom = 4.dp), fontSize = 12.sp, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if (vm.chats.isEmpty()) item { EmptyNote(if (vm.project == null) "Create a project first." else if (vm.onPc) "No chats on the PC yet." else "No chats yet.") }
                    items(vm.chats, key = { it.id }) { c ->
                        DrawerRow(
                            title = c.title ?: if (c.id == vm.chatId) "New chat" else "Untitled chat",
                            subtitle = ago(c.updated),
                            selected = c.id == vm.chatId,
                            onClick = { vm.openChat(c.id); close() },
                            onDelete = if (vm.onPc) null else ({ deletingChat = c }),
                        )
                    }
                } else {
                    if (vm.pcAddress != null) item {
                        DrawerRow(title = vm.pcName, subtitle = "DeepSeek Harness on your PC", selected = vm.onPc, onClick = { vm.openPc(); tab = 0 }, onDelete = null)
                    }
                    if (vm.projects.isEmpty() && vm.pcAddress == null) item { EmptyNote("Your projects appear here.") }
                    items(vm.projects, key = { it }) { p ->
                        DrawerRow(
                            title = p, subtitle = null, selected = !vm.onPc && p == vm.project,
                            onClick = { vm.openProject(p); tab = 0 },
                            onDelete = { deletingProject = p },
                        )
                    }
                }
            }
            }
            CostCard(vm)
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(12.dp)).clickable { vm.screen = Screen.Settings; close() }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Settings, null, Modifier.size(20.dp), tint = Ds.labelSecondary)
                Text("Settings", Modifier.padding(start = 12.dp), fontSize = 15.sp, color = Ds.labelSecondary)
            }
            Spacer(Modifier.height(6.dp))
        }
    }
    if (creating) NewProjectDialog(vm, onDone = { creating = false; if (vm.project != null) tab = 0 })
    deletingProject?.let { name ->
        ConfirmDialog("Delete project \"$name\"?", "This deletes its files and all its chats from the phone.", "Delete", { vm.deleteProject(name) }) { deletingProject = null }
    }
    deletingChat?.let { c ->
        ConfirmDialog("Delete this chat?", "\"${c.title ?: "Untitled chat"}\" is removed. The project's files stay.", "Delete", { vm.deleteChat(c.id) }) { deletingChat = null }
    }
}

@Composable
private fun PrimaryAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(14.dp))
            .background(if (enabled) Ds.labelPrimary else Ds.layer2).clickable(enabled = enabled, onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Add, null, tint = if (enabled) Ds.bgBase else Ds.labelCaption, modifier = Modifier.size(20.dp))
        Text(text, Modifier.padding(start = 8.dp), color = if (enabled) Ds.bgBase else Ds.labelCaption, fontWeight = FontWeight.Medium, fontSize = 15.sp)
    }
}

/** Pill segmented control, like DSH's Code / Chat switch. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)).background(Ds.layer1).padding(4.dp)) {
        options.forEachIndexed { i, label ->
            Box(
                Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(999.dp))
                    .background(animateColorAsState(if (i == selected) Ds.layer3 else Color.Transparent, tween(200), label = "seg").value).quietClick { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) { Text(label, fontSize = 14.sp, color = if (i == selected) Ds.labelPrimary else Ds.labelTertiary, fontWeight = if (i == selected) FontWeight.Medium else FontWeight.Normal) }
        }
    }
}

@Composable
private fun DrawerRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit, onDelete: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) Ds.layer2 else Color.Transparent)
            .clickable(onClick = onClick).padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = if (selected) Ds.labelPrimary else Ds.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, fontSize = 12.sp, color = Ds.labelCaption) }
        }
        if (onDelete != null) IconButton(onClick = onDelete, Modifier.size(40.dp)) { Icon(Icons.Outlined.Delete, "Delete", Modifier.size(17.dp), tint = Ds.labelCaption) }
        else Spacer(Modifier.width(12.dp))
    }
}

@Composable
private fun EmptyNote(text: String) = Text(text, Modifier.padding(10.dp), fontSize = 14.sp, color = Ds.labelTertiary)

@Composable
private fun ConfirmDialog(title: String, body: String, action: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ds.layer1,
        title = { Text(title, fontSize = 18.sp) },
        text = { Text(body, color = Ds.labelSecondary) },
        confirmButton = { Button(onClick = { onConfirm(); onDismiss() }) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Ds.labelSecondary) } },
    )
}

/** "just now", "5 min ago", "3 h ago", "2 d ago". */
fun ago(epochMs: Long): String {
    val s = (System.currentTimeMillis() - epochMs) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86_400 -> "${s / 3600} h ago"
        else -> "${s / 86_400} d ago"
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
    val toolMsgs = remember(vm.messages.size) { vm.messages.filter { it.role == "tool" }.associateBy { it.toolCallId } }
    val results = remember(toolMsgs) { toolMsgs.mapValues { it.value.content.orEmpty() } }
    val toolImages = remember(toolMsgs) { toolMsgs.mapValues { it.value.images.orEmpty() }.filterValues { it.isNotEmpty() } }
    // Follow the newest output while at the bottom; scrolling up yourself pauses it until you
    // come back down (or tap the down button).
    var follow by remember { mutableStateOf(true) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Jump buttons show only for scrolls by your finger (not the chat following the agent),
    // and fade a moment after the scroll settles.
    var touching by remember { mutableStateOf(false) }
    var showJump by remember { mutableStateOf(false) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect {
            when (it) {
                is androidx.compose.foundation.interaction.DragInteraction.Start -> { follow = false; touching = true; showJump = true }
                is androidx.compose.foundation.interaction.DragInteraction.Stop,
                is androidx.compose.foundation.interaction.DragInteraction.Cancel -> touching = false
            }
        }
    }
    LaunchedEffect(touching, list.isScrollInProgress) {
        if (!touching && !list.isScrollInProgress && showJump) { kotlinx.coroutines.delay(1800); showJump = false }
    }
    LaunchedEffect(list) {
        androidx.compose.runtime.snapshotFlow { list.canScrollForward }.collect { more -> if (!more) follow = true }
    }
    LaunchedEffect(turns.size) { if (turns.isNotEmpty() && follow) list.animateScrollToItem(turns.size - 1, scrollOffset = 100_000) }
    LaunchedEffect(vm.messages.size, vm.streamingText.length / 80, vm.streamingReasoning.length / 120, vm.liveOutput.length / 200, vm.running) {
        if (turns.isNotEmpty() && follow && list.canScrollForward) list.scrollToItem(turns.size - 1, scrollOffset = 100_000)
    }
    if (turns.isEmpty() && !vm.running) {
        EmptyChat(vm, modifier)
        return
    }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            items(turns, key = { it.ordinal }) { t ->
                val live = vm.running && t === turns.last()
                Box(Modifier.animateItem(fadeInSpec = tween(260), placementSpec = spring(stiffness = Spring.StiffnessMediumLow))) {
                    TurnView(vm, t, results, toolImages, live)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AnimatedVisibility(showJump && list.canScrollBackward, enter = fadeIn(tween(150)), exit = fadeOut(tween(250))) {
                JumpButton(up = true) { follow = false; scope.launch { list.animateScrollToItem(0) } }
            }
            AnimatedVisibility(list.canScrollForward && (showJump || !follow), enter = fadeIn(tween(150)), exit = fadeOut(tween(250))) {
                JumpButton(up = false) { follow = true; scope.launch { if (turns.isNotEmpty()) list.animateScrollToItem(turns.size - 1, scrollOffset = 100_000) } }
            }
        }
    }
}

@Composable
private fun JumpButton(up: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(38.dp).clip(CircleShape).background(Ds.layer3).border(0.5.dp, Ds.borderL2, CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (up) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            if (up) "Jump to top" else "Jump to latest", Modifier.size(22.dp), tint = Ds.labelPrimary,
        )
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
private fun TurnView(vm: MainViewModel, t: Turn, results: Map<String?, String>, toolImages: Map<String?, List<String>>, live: Boolean) {
    if (dev.opencrow.agent.Compaction.isSummary(t.user) && t.steps.isEmpty()) {
        SummaryRow(t.user.content.orEmpty())
        return
    }
    Column {
        UserBubble(t.user.content.orEmpty(), t.user.images.orEmpty())
        Spacer(Modifier.height(20.dp))
        var open by remember(t.ordinal) { mutableStateOf(false) }
        val expanded = open || live
        ProcessHeader(vm, t, live, expanded) { if (!live) open = !open }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 10.dp).animateContentSize(tween(220)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!live && open) vm.turnUsage[t.ordinal]?.let { UsageRow(it) } // not while collapsing, or it flashes in
                t.steps.forEach { m ->
                    m.reasoningContent?.takeIf { it.isNotBlank() }?.let { ThoughtRow(it, live = false) }
                    if (m !== t.answer && !m.content.isNullOrBlank()) {
                        Text(m.content!!.trim(), Modifier.padding(start = 22.dp, top = 2.dp, bottom = 2.dp), fontSize = 14.sp, lineHeight = 22.sp, color = Ds.labelSecondary)
                    }
                    m.toolCalls.orEmpty().forEach { ToolRow(vm, it, results[it.id], toolImages[it.id].orEmpty()) }
                }
                // Stays put when the answer starts (it only stops spinning), so the text below doesn't slide up.
                if (live && vm.streamingReasoning.isNotBlank()) ThoughtRow(vm.streamingReasoning, live = vm.streamingText.isEmpty())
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
        // Files the agent handed over with `present`, as cards under the answer.
        val artifacts = remember(t.steps.size, vm.workspaceDir) { presented(t.steps, vm.workspaceDir) }
        if (artifacts.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("Artifacts", Modifier.padding(bottom = 8.dp), fontSize = 13.sp, color = Ds.labelCaption)
            ArtifactCards(vm, artifacts)
        }
    }
}

private fun presented(steps: List<ChatMessage>, root: File?): List<Artifact> = steps.flatMap { m ->
    m.toolCalls.orEmpty().filter { it.function.name == "present" }.flatMap { call ->
        val files = runCatching { Json.parseToJsonElement(call.function.arguments).jsonObject["files"]!!.jsonArray }.getOrNull().orEmpty()
        files.mapNotNull { el ->
            val o = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val path = o.s("path") ?: return@mapNotNull null
            val f = File(path).let { if (it.isAbsolute || root == null) it else File(root, path) }
            Artifact(f, o.s("description"))
        }
    }
}.distinctBy { it.file.path }

@Composable
private fun UserBubble(text: String, images: List<String> = emptyList()) {
    val shown = text.substringBefore("\n\n[Attached: ").let { if ((it == "(image)" && images.isNotEmpty()) || it == "(file)") "" else it }
    val attached = text.substringAfter("\n\n[Attached: ", "").substringBefore("]").split(", ").filter { it.isNotBlank() }
        .filter { it.substringAfterLast('.').lowercase() !in setOf("jpg", "jpeg", "png", "gif", "webp") }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        attached.forEach { FileChip(it.substringAfterLast('/'), onRemove = null) }
        if (images.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            images.forEach { DataUrlImage(it, Modifier.size(if (images.size == 1) 180.dp else 96.dp).clip(RoundedCornerShape(14.dp))) }
        }
        if (shown.isNotBlank()) SelectionContainer {
            Text(
                shown,
                Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp)).background(Ds.bubble)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                fontSize = 16.sp, lineHeight = 24.sp, color = Ds.labelPrimary,
            )
        }
    }
}

/** Decodes a data: URL image once and shows it cropped to the given box. */
@Composable
private fun DataUrlImage(url: String, modifier: Modifier, fit: Boolean = false) {
    val bmp = remember(url.length, url.hashCode()) {
        runCatching {
            val bytes = android.util.Base64.decode(url.substringAfter(";base64,", url.substringAfter(",")), android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }
    if (bmp != null) androidx.compose.foundation.Image(
        bmp, null, modifier,
        contentScale = if (fit) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop,
    )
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
                Modifier.padding(start = 4.dp).size(16.dp).rotate(animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "chevron").value), tint = Ds.labelTertiary,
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

/** "Thought · first line…" with a spark glyph; tap to read the whole reasoning. */
@Composable
private fun ThoughtRow(text: String, live: Boolean) {
    var open by remember { mutableStateOf(false) }
    val summary = text.trim().lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
    Column(Modifier.fillMaxWidth().quietClick { open = !open }) {
        ProcessRow(glyph = {
            val spin = if (live) rememberInfiniteTransition(label = "spark").animateFloat(0f, 360f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "spin").value else 0f
            val pulse = if (live) rememberInfiniteTransition(label = "pulse").animateFloat(0.75f, 1.15f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "scale").value else 1f
            Box(Modifier.rotate(spin).scale(pulse)) { SparkGlyph(if (live) Ds.accent else Ds.labelTertiary) }
        }) {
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
        "read" -> Triple(Icons.Outlined.Info, "Read", a?.s("file_path") ?: "")
        "write" -> Triple(Icons.Outlined.Create, "Wrote", a?.s("file_path") ?: "")
        "edit" -> Triple(Icons.Outlined.Edit, "Edited", a?.s("file_path") ?: "")
        "apply_patch" -> Triple(Icons.Outlined.Edit, "Patched", patchFiles(a?.s("input")).joinToString(", "))
        "glob" -> Triple(Icons.Outlined.Search, "Found", a?.s("pattern") ?: "")
        "grep" -> Triple(Icons.Outlined.Search, "Searched", a?.s("pattern") ?: "")
        "bash" -> Triple(Icons.Outlined.Build, "Ran", a?.s("command") ?: "")
        "linux" -> Triple(Icons.Outlined.Build, "Linux", a?.s("command") ?: "")
        "web_fetch" -> Triple(Icons.Outlined.Search, if (a?.s("save_to") != null) "Downloaded" else "Fetched", a?.s("url") ?: "")
        "read_image" -> Triple(Icons.Outlined.Info, "Viewed", a?.s("file_path") ?: "")
        "record_html" -> Triple(Icons.Outlined.Create, "Recorded", a?.s("file_path") ?: "")
        "encode_video" -> Triple(Icons.Outlined.Create, "Encoded", a?.s("out") ?: "")
        "present" -> Triple(Icons.Outlined.Share, "Artifact", Regex("\"path\"\\s*:\\s*\"([^\"]+)\"").findAll(call.function.arguments).joinToString(", ") { it.groupValues[1].substringAfterLast('/') })
        "github_api" -> Triple(Icons.Outlined.Share, "GitHub", "${a?.s("method") ?: "GET"} ${a?.s("path").orEmpty()}")
        "github_clone" -> Triple(Icons.Outlined.Share, "Cloned", a?.s("repo") ?: "")
        "github_push" -> Triple(Icons.Outlined.Share, "Pushed to", "${a?.s("repo").orEmpty()}:${a?.s("branch").orEmpty()}")
        "create_plugin" -> Triple(Icons.Outlined.Add, "Created plugin", a?.s("name") ?: "")
        "fetch" -> Triple(Icons.Outlined.Search, if (a?.s("save_to") != null) "Downloaded" else "Fetched", a?.s("url") ?: "")
        "view_image" -> Triple(Icons.Outlined.Info, "Viewed", a?.s("path") ?: "")
        "subagent" -> Triple(Icons.Outlined.Person, "Subagent", a?.s("description") ?: "")
        else -> if (call.function.name.startsWith("mcp__")) {
            val rest = call.function.name.removePrefix("mcp__")
            Triple(Icons.Outlined.Share, rest.substringBefore("__"), rest.substringAfter("__", rest))
        } else Triple(Icons.Outlined.Build, "Plugin", call.function.name)
    }
}

@Composable
private fun ToolRow(vm: MainViewModel, call: ToolCall, result: String?, images: List<String> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    val (icon, verb, target) = toolInfo(call)
    val failed = result != null && (result.startsWith("Error") || result.contains("declined") || Regex("\\[exit code:? [1-9]").containsMatchIn(result))
    Column(Modifier.fillMaxWidth().quietClick { open = !open }) {
        ProcessRow(glyph = { Icon(icon, null, Modifier.size(14.dp), tint = Ds.labelTertiary) }) {
            Text(verb, fontSize = 13.sp, color = Ds.labelTertiary)
            Text(
                target.lineSequence().firstOrNull().orEmpty(), Modifier.weight(1f).padding(start = 6.dp),
                fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val htmlPath = target.takeIf { call.function.name in setOf("write_file", "edit_file", "write", "edit") && (it.endsWith(".html", true) || it.endsWith(".htm", true)) }
            when {
                result == null && vm.liveCallId == call.id -> {
                    var now by remember { mutableStateOf(System.currentTimeMillis()) }
                    LaunchedEffect(call.id) { while (true) { kotlinx.coroutines.delay(1000); now = System.currentTimeMillis() } }
                    val secs = ((now - vm.liveStartedAt) / 1000).coerceAtLeast(0)
                    Text(
                        if (secs < 60) "${secs}s" else "${secs / 60}m ${secs % 60}s",
                        Modifier.padding(end = 6.dp), fontSize = 12.sp, color = Ds.labelCaption, fontFamily = FontFamily.Monospace,
                    )
                    Box(Modifier.size(6.dp).background(Ds.accent, CircleShape))
                }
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
        // While a command runs, show what it prints as it prints it.
        val running = result == null && vm.liveCallId == call.id
        if (running && !open && vm.liveOutput.isNotBlank()) {
            Box(Modifier.padding(start = 22.dp, top = 4.dp, bottom = 6.dp)) { MonoBox(vm.liveOutput.takeLast(3000), follow = true) }
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 22.dp, top = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val a = args(call)
                when (call.function.name) {
                    "write_file", "write" -> a?.s("content")?.let { CodeBlock((a.s("path") ?: a.s("file_path"))?.substringAfterLast('.') ?: "", it.take(6000)) }
                    "edit_file", "edit" -> MonoBox("- ${a?.s("old_string")}\n+ ${a?.s("new_string")}")
                    "apply_patch" -> CodeBlock("patch", a?.s("input").orEmpty().take(8000))
                    "run_shell", "bash", "linux" -> {
                        val cmd = a?.s("command").orEmpty()
                        // Piped into tail/head: nothing shows until the command ends. Say so instead of looking stuck.
                        val held = running && vm.liveOutput.isEmpty() && Regex("\\|\\s*(tail|head)\\b").containsMatchIn(cmd)
                        val live = if (held) "(still running; output is piped into ${Regex("\\|\\s*(tail|head)").find(cmd)?.groupValues?.get(1)}, so it appears when the command finishes)" else vm.liveOutput.takeLast(3000)
                        MonoBox("$ $cmd\n\n${result ?: if (running) live else ""}", follow = running)
                    }
                    else -> Unit
                }
                if (call.function.name !in setOf("run_shell", "bash", "linux")) result?.let { MonoBox(it) }
            }
        }
        // Images a tool returned (read_image, MCP screenshots): always visible, tap the row for details.
        images.forEach { img ->
            DataUrlImage(
                img,
                Modifier.padding(start = 22.dp, top = 4.dp, bottom = 6.dp).fillMaxWidth(0.75f).heightIn(max = 360.dp)
                    .clip(RoundedCornerShape(12.dp)),
                fit = true,
            )
        }
    }
}

@Composable
private fun MonoBox(text: String, follow: Boolean = false) {
    val scroll = rememberScrollState()
    // Live output: keep the newest lines in view.
    if (follow) LaunchedEffect(text.length) { scroll.scrollTo(scroll.maxValue) }
    SelectionContainer {
        Text(
            text.take(8000),
            Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)).background(Ds.layer1)
                .verticalScroll(scroll).padding(12.dp),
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

/** On a new chat: Build (the agent can use tools) or Talk (plain chat, cheaper). Fixed after the first message. */
@Composable
private fun ModeToggle(vm: MainViewModel) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(RoundedCornerShape(999.dp)).background(Ds.layer1).padding(3.dp)) {
            listOf("build" to "Build", "talk" to "Talk").forEach { (mode, label) ->
                val on = vm.chatMode == mode
                Text(
                    label,
                    Modifier.clip(RoundedCornerShape(999.dp)).background(if (on) Ds.layer3 else Color.Transparent)
                        .clickable { vm.chooseChatMode(mode) }.padding(horizontal = 14.dp, vertical = 6.dp),
                    fontSize = 13.sp, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    color = if (on) Ds.labelPrimary else Ds.labelTertiary,
                )
            }
        }
        Text(
            if (vm.chatMode == "talk") "Just chat: no tools, cheaper" else "The agent can build, run and use tools",
            Modifier.padding(start = 10.dp), fontSize = 12.sp, color = Ds.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** An attached file: name with a document glyph, and ✕ to remove while it's pending. */
@Composable
private fun FileChip(name: String, onRemove: (() -> Unit)?) {
    Row(
        Modifier.widthIn(max = 260.dp).clip(RoundedCornerShape(12.dp)).background(Ds.layer3).padding(start = 10.dp, end = if (onRemove != null) 4.dp else 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, null, Modifier.size(15.dp), tint = Ds.labelTertiary)
        Text(name, Modifier.padding(start = 6.dp).weight(1f, fill = false), fontSize = 13.sp, color = Ds.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onRemove != null) Box(Modifier.padding(start = 4.dp).size(22.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Text("\u2715", fontSize = 11.sp, color = Ds.labelTertiary)
        }
    }
}

@Composable
private fun Composer(vm: MainViewModel) {
    var input by remember { mutableStateOf("") }
    // Messages still queued when you pressed Stop come back here instead of being sent later.
    LaunchedEffect(vm.restoreInput) {
        vm.restoreInput?.let { back -> input = if (input.isBlank()) back else back + "\n" + input; vm.restoreInput = null }
    }
    var modelMenu by remember { mutableStateOf(false) }
    val canSend = (input.isNotBlank() || vm.pendingImages.isNotEmpty() || vm.pendingFiles.isNotEmpty()) && !vm.running && !vm.addingImages
    // While the agent works, typed text is queued instead (the button turns back into Stop when empty).
    val canQueue = vm.running && input.isNotBlank()
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(4),
    ) { uris -> vm.addImages(uris) }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> vm.addFiles(uris) }
    var addMenu by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).animateContentSize(tween(160)).clip(RoundedCornerShape(28.dp)).background(Ds.input)
            .border(0.5.dp, Ds.borderL2, RoundedCornerShape(28.dp)).padding(top = 8.dp),
    ) {
        if (vm.queued.isNotEmpty()) Column(
            Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            vm.queued.forEachIndexed { i, q ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ds.layer3).padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Queued", fontSize = 11.sp, color = Ds.accent, fontWeight = FontWeight.Medium)
                    Text(q, Modifier.weight(1f).padding(horizontal = 8.dp), fontSize = 13.sp, color = Ds.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.size(26.dp).clip(CircleShape).clickable { vm.unqueue(i) }, contentAlignment = Alignment.Center) {
                        Text("\u2715", fontSize = 11.sp, color = Ds.labelTertiary)
                    }
                }
            }
        }
        if (vm.pendingFiles.isNotEmpty()) Row(
            Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            vm.pendingFiles.forEach { f -> FileChip(f.name) { vm.removePendingFile(f) } }
        }
        if (vm.pendingImages.isNotEmpty() || vm.addingImages) Row(
            Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            vm.pendingImages.forEach { p ->
                Box {
                    DataUrlImage(p.dataUrl, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)))
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp).clip(CircleShape).background(Color(0xAA000000))
                            .clickable { vm.removePendingImage(p) },
                        contentAlignment = Alignment.Center,
                    ) { Text("\u2715", fontSize = 11.sp, color = Color.White) }
                }
            }
            if (vm.addingImages) Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Ds.layer3), contentAlignment = Alignment.Center) {
                Text("…", color = Ds.labelTertiary)
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 18.dp, vertical = 8.dp)) {
            if (input.isEmpty()) Text(if (vm.running) "Add a message for the agent…" else "Message or run a task…", fontSize = 16.sp, color = Ds.labelCaption)
            BasicTextField(
                input, { input = it }, Modifier.fillMaxWidth().heightIn(max = 160.dp),
                textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = Ds.labelPrimary),
                cursorBrush = SolidColor(Ds.accent),
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Box(
                    Modifier.padding(end = 8.dp).size(34.dp).clip(CircleShape).background(Ds.selector)
                        .clickable(enabled = !vm.running) { addMenu = true },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.Add, "Attach", Modifier.size(18.dp), tint = Ds.labelSecondary) }
                androidx.compose.material3.DropdownMenu(addMenu, { addMenu = false }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Photos") }, enabled = vm.pendingImages.size < 4,
                        onClick = {
                            addMenu = false
                            picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Files") },
                        onClick = { addMenu = false; filePicker.launch(arrayOf("*/*")) },
                    )
                }
            }
            Row(
                Modifier.clip(RoundedCornerShape(999.dp)).background(Ds.selector).clickable(enabled = !vm.running) { modelMenu = true }
                    .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (vm.onPc) "PC" else if (vm.settings.router) "Auto" else ModelIds.short(vm.settings.model), fontSize = 13.sp, color = Ds.labelPrimary, fontWeight = FontWeight.Medium)
                if (vm.onPc || (!vm.settings.router && ModelIds.isDeepSeek(vm.settings.model))) Text(
                    "  " + if (vm.thinking == "off") "No thinking" else "Think " + Thinking.of(vm.thinking).label.lowercase(),
                    fontSize = 13.sp, color = Ds.labelTertiary,
                )
                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.padding(start = 2.dp).size(16.dp), tint = Ds.labelTertiary)
            }
            if (modelMenu) ModelSheet(vm) { modelMenu = false }
            PeakBadge()
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(36.dp).scale(animateFloatAsState(if (canSend || vm.running) 1f else 0.9f, spring(dampingRatio = 0.5f), label = "send").value)
                    .clip(CircleShape)
                    .background(animateColorAsState(if (vm.running || canSend) Ds.accent else Ds.layer3, tween(180), label = "sendColor").value)
                    .clickable(enabled = vm.running || canSend) {
                        when {
                            canQueue -> { vm.queue(input); input = "" }
                            vm.running -> vm.stop()
                            else -> { vm.send(input); input = "" }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (canQueue) ArrowUp(Color.White)
                else if (vm.running) Box(Modifier.size(12.dp).background(Color.White, RoundedCornerShape(2.dp)))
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
    val st = vm.chatStats
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp).quietClick { open = true },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val parts = buildList {
            add("${st.turns} ${if (st.turns == 1) "turn" else "turns"}")
            st.hitRate?.let { add("%.0f%% cached".format(it * 100)) }
            add(usd(st.costUsd))
        }
        Text(parts.joinToString("  ·  "), fontSize = 12.sp, color = Ds.labelCaption)
        Icon(Icons.Outlined.KeyboardArrowDown, "Details", Modifier.padding(start = 2.dp).size(14.dp).rotate(180f), tint = Ds.labelCaption)
    }
    if (open) ChatStatsSheet(vm) { open = false }
}

/** Where this chat's money went, by DeepSeek's three price classes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatStatsSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    val st = vm.chatStats
    val u = st.usage
    val p = DeepSeekPricing.price(vm.settings.model, java.time.Instant.now())
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Ds.layer1, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("This chat", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ds.labelPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Spent", usd(st.costUsd), Modifier.weight(1f))
                StatTile("Cached", st.hitRate?.let { "%.0f%%".format(it * 100) } ?: "–", Modifier.weight(1f))
                StatTile("Requests", st.steps.toString(), Modifier.weight(1f))
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ds.layer2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PriceLine("Input, cached", u.cacheHitTokens, "$%.3f / 1M now".format(p.inputCacheHitPerMillion))
                PriceLine("Input, new", u.cacheMissTokens, "$%.2f / 1M now".format(p.inputCacheMissPerMillion))
                PriceLine("Output and thinking", u.outputTokens, "$%.2f / 1M now".format(p.outputPerMillion))
            }
            Text(
                if (DeepSeekPricing.isPeak(java.time.Instant.now())) "Peak hours now (01–04 and 06–10 UTC on weekdays): DeepSeek charges double."
                else "Off-peak now: DeepSeek prices are half.",
                fontSize = 13.sp, color = Ds.labelTertiary,
            )
            Text(
                "Refresh tools",
                Modifier.clip(RoundedCornerShape(999.dp)).border(0.5.dp, Ds.borderL2, RoundedCornerShape(999.dp))
                    .clickable(enabled = !vm.running) { vm.refreshChatTools(); onDismiss() }.padding(horizontal = 16.dp, vertical = 9.dp),
                fontSize = 14.sp, color = Ds.labelSecondary,
            )
            Text(
                "Give this chat the newest tools (artifacts, video recording...). The next message costs a little more once.",
                fontSize = 12.sp, color = Ds.labelCaption,
            )
            Text(
                "Request log",
                Modifier.clip(RoundedCornerShape(999.dp)).border(0.5.dp, Ds.borderL2, RoundedCornerShape(999.dp))
                    .clickable { onDismiss(); vm.screen = Screen.Usage }.padding(horizontal = 16.dp, vertical = 9.dp),
                fontSize = 14.sp, color = Ds.labelSecondary,
            )
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(Ds.layer2).padding(14.dp)) {
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ds.labelPrimary)
        Text(label, fontSize = 12.sp, color = Ds.labelTertiary)
    }
}

@Composable
private fun PriceLine(label: String, tokens: Long, price: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, color = Ds.labelPrimary)
            Text(price, fontSize = 12.sp, color = Ds.labelCaption)
        }
        Text("%,d".format(tokens), fontSize = 14.sp, fontFamily = FontFamily.Monospace, color = Ds.labelSecondary)
    }
}

/** Model and thinking level, as a bottom sheet with two groups of choices. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Ds.layer1, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (vm.onPc) Text(
                "Running on your PC with DeepSeek Harness" + (if (vm.pcModel.isNotBlank()) " (${vm.pcModel})" else "") + ". The model is chosen there.",
                fontSize = 13.sp, color = Ds.labelTertiary, modifier = Modifier.padding(start = 4.dp),
            ) else Text("Model", fontSize = 13.sp, color = Ds.labelCaption, modifier = Modifier.padding(start = 4.dp))
            if (!vm.onPc) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceCard("Flash", "Cheapest. Good for most work.", vm.settings.model == DeepSeekPricing.FLASH, Modifier.weight(1f)) { vm.setModel(DeepSeekPricing.FLASH) }
                ChoiceCard("V4 Pro", "Smarter, about 4× the price.", vm.settings.model == DeepSeekPricing.PRO, Modifier.weight(1f)) { vm.setModel(DeepSeekPricing.PRO) }
            }
            val others = if (vm.onPc) emptyList() else vm.allModels.filter { !ModelIds.isDeepSeek(it) }
            if (others.isNotEmpty()) {
                Text("Other providers", fontSize = 13.sp, color = Ds.labelCaption, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    others.forEach { id ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).quietClick { vm.setModel(id) }.padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(vm.modelLabel(id), Modifier.weight(1f), fontSize = 14.sp, color = Ds.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (vm.settings.model == id) Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = Ds.accent)
                        }
                    }
                }
            }
            if (!vm.onPc && vm.settings.router) Text(
                "Auto router is on: it chooses between your fast and smart models per message (Settings > Models).",
                fontSize = 12.sp, color = Ds.labelCaption, modifier = Modifier.padding(start = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            if (vm.onPc || ModelIds.isDeepSeek(vm.settings.model)) Text("Thinking", fontSize = 13.sp, color = Ds.labelCaption, modifier = Modifier.padding(start = 4.dp))
            if (vm.onPc || ModelIds.isDeepSeek(vm.settings.model)) Segmented(Thinking.levels.map { it.label }, Thinking.levels.indexOf(Thinking.of(vm.thinking))) { vm.setThinking(Thinking.levels[it].id) }
            Text(
                Thinking.of(vm.thinking).blurb,
                fontSize = 13.sp, color = Ds.labelTertiary, modifier = Modifier.padding(start = 4.dp),
            )
            Text(
                "Thinking is billed as output. Keep one setting per chat so the cache stays warm.",
                fontSize = 12.sp, color = Ds.labelCaption, modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun ChoiceCard(title: String, desc: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(if (selected) Ds.layer3 else Ds.layer2)
            .border(if (selected) 1.dp else 0.5.dp, if (selected) Ds.accent else Ds.borderL1, RoundedCornerShape(16.dp))
            .quietClick(onClick).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ds.labelPrimary)
            if (selected) Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = Ds.accent)
        }
        Text(desc, fontSize = 12.sp, color = Ds.labelTertiary, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun ApprovalDialog(vm: MainViewModel, p: PendingApproval) {
    var always by remember { mutableStateOf(false) }
    val a = args(p.call)
    val isShell = p.call.function.name in setOf("run_shell", "bash", "linux")
    val canAlways = isShell && !vm.onPc
    val title = when {
        isShell -> "Run this command?"
        p.call.function.name == "github_push" -> "Push to GitHub?"
        p.call.function.name == "github_api" -> "Change something on GitHub?"
        p.call.function.name == "github_clone" -> "Download from GitHub?"
        p.call.function.name == "create_plugin" -> "Install this plugin?"
        p.call.function.name == "fetch" -> "Save a download outside the project?"
        p.outsideProject -> "Change a file outside the project?"
        p.call.function.name == "apply_patch" -> "Apply this patch?"
        p.call.function.name == "web_fetch" -> "Save a download outside the project?"
        p.call.function.name !in setOf("write_file", "edit_file", "write", "edit") -> "Run plugin ${p.call.function.name}?"
        else -> "Allow ${p.call.function.name}?"
    }
    val body = when (p.call.function.name) {
        "run_shell", "bash", "linux" -> "$ " + (a?.s("command") ?: p.call.function.arguments)
        "write" -> "${a?.s("file_path")}\n\n" + (a?.s("content") ?: "").take(1200)
        "edit" -> "${a?.s("file_path")}\n\n- ${a?.s("old_string")}\n+ ${a?.s("new_string")}".take(1500)
        "apply_patch" -> a?.s("input").orEmpty().take(3000)
        "web_fetch" -> "Download ${a?.s("url")}\nto ${a?.s("save_to")}"
        "write_file" -> "${a?.s("path")}\n\n" + (a?.s("content") ?: "").take(1200)
        "edit_file" -> "${a?.s("path")}\n\n- ${a?.s("old_string")}\n+ ${a?.s("new_string")}".take(1500)
        "github_api" -> "${a?.s("method") ?: "GET"} ${a?.s("path")}" + (a?.get("body")?.let { "\n\n$it" } ?: "")
        "github_push" -> "Repository: ${a?.s("repo")}\nBranch: ${a?.s("branch")}\nMessage: ${a?.s("message")}\nFiles: ${a?.get("paths")}" + (a?.s("dir")?.let { "\nFrom folder: $it" } ?: "")
        "fetch" -> "Download ${a?.s("url")}\nto ${a?.s("save_to")}"
        "github_clone" -> "${a?.s("repo")}${a?.s("ref")?.let { "@$it" } ?: ""} into ${a?.s("dir") ?: a?.s("repo")?.substringAfter('/')}/"
        "create_plugin" -> "${a?.s("name")}: ${a?.s("description")}\n\n${a?.s("script")}".take(3000)
        else -> p.call.function.arguments.take(1500)
    }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Ds.layer1,
        title = { Text(title, fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                p.note?.let { Text(it, fontSize = 13.sp, color = Ds.labelSecondary) }
                MonoBox(body)
                if (canAlways) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.quietClick { always = !always }) {
                    Checkbox(always, { always = it })
                    Text("Don't ask again for commands", fontSize = 14.sp, color = Ds.labelSecondary)
                }
            }
        },
        confirmButton = { Button(onClick = { vm.answerApproval(true, alwaysShell = always) }) { Text("Allow") } },
        dismissButton = { TextButton(onClick = { vm.answerApproval(false) }) { Text("Deny", color = Ds.labelSecondary) } },
    )
}

/** "Peak x2" while DeepSeek charges double (01-04 and 06-10 UTC on weekdays); rechecked every minute. */
@Composable
private fun PeakBadge() {
    var peak by remember { mutableStateOf(DeepSeekPricing.isPeak(java.time.Instant.now())) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); peak = DeepSeekPricing.isPeak(java.time.Instant.now()) } }
    AnimatedVisibility(peak) {
        Text(
            "Peak \u00d72",
            Modifier.padding(start = 8.dp).clip(RoundedCornerShape(999.dp)).background(Ds.error.copy(alpha = 0.15f))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            fontSize = 12.sp, color = Ds.error, fontWeight = FontWeight.Medium,
        )
    }
}

/** Files an apply_patch touches, for its one-line label. */
private fun patchFiles(patch: String?): List<String> =
    Regex("(?m)^\\*\\*\\* (?:Add File|Update File|Delete File): (.+)$").findAll(patch.orEmpty()).map { it.groupValues[1].trim() }.toList()

/** Marks where older messages were replaced by a summary; tap to read it. */
@Composable
private fun SummaryRow(text: String) {
    var open by remember { mutableStateOf(false) }
    val body = text.substringAfter(dev.opencrow.agent.Compaction.SUMMARY_OPEN).substringBefore(dev.opencrow.agent.Compaction.SUMMARY_CLOSE).trim()
    Column(Modifier.fillMaxWidth().quietClick { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(0.5.dp).background(Ds.borderL2))
            Text(
                "Earlier conversation summarized",
                Modifier.padding(horizontal = 10.dp), fontSize = 13.sp, color = Ds.labelTertiary,
            )
            Icon(
                Icons.Outlined.KeyboardArrowDown, null,
                Modifier.size(16.dp).rotate(animateFloatAsState(if (open) 180f else 0f, tween(200), label = "sum").value), tint = Ds.labelTertiary,
            )
            Box(Modifier.weight(1f).padding(start = 10.dp).height(0.5.dp).background(Ds.borderL2))
        }
        AnimatedVisibility(open) {
            Box(Modifier.padding(top = 10.dp)) { Markdown(body) }
        }
    }
}
