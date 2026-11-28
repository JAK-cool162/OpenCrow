package dev.opencrow.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencrow.agent.ScreenTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screen mode: the Linux environment's virtual screen. Tap = click, long press = right click,
 * double tap = double click, drag = drag with the left button. The keyboard sends keys, with
 * sticky Ctrl/Alt and a row of special keys.
 */
@Composable
fun DisplayScreen(vm: MainViewModel) {
    val display = vm.display
    var error by remember { mutableStateOf<String?>(null) }
    var connected by remember { mutableStateOf(display.running) }
    LaunchedEffect(Unit) {
        error = withContext(Dispatchers.IO) { display.start() }
        connected = display.running
    }
    DisposableEffect(Unit) { onDispose { display.touch() } }

    // Copy the framebuffer into a bitmap whenever it changes (at most ~30 times a second).
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(connected) {
        // Read the screen straight from Xvfb's framebuffer file, ~30 times a second.
        var bmp: Bitmap? = null
        var buf: IntArray? = null
        while (true) {
            val f = withContext(Dispatchers.Default) { display.readFrame(buf) }
            if (f != null) {
                val (w, h, px) = f
                buf = px
                if (bmp == null || bmp.width != w || bmp.height != h) { bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); frame = bmp.asImageBitmap() }
                bmp.setPixels(px, 0, w, 0, 0, w, h)
                tick++
            }
            val c = display.client
            if (c != null && !c.connected && connected) { connected = false; error = c.lastError ?: "the screen closed" }
            display.touch()
            delay(33)
        }
    }

    var box by remember { mutableStateOf(IntSize.Zero) }
    fun toScreen(p: Offset): Pair<Int, Int>? {
        val img = frame ?: return null
        val s = minOf(box.width.toFloat() / img.width, box.height.toFloat() / img.height)
        val ox = (box.width - img.width * s) / 2; val oy = (box.height - img.height * s) / 2
        return ((p.x - ox) / s).toInt().coerceIn(0, img.width - 1) to ((p.y - oy) / s).toInt().coerceIn(0, img.height - 1)
    }

    // If XFCE failed and the screen fell back to Openbox, say why.
    var desktopProblem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(connected) {
        if (connected) repeat(20) { delay(1500); desktopProblem = withContext(Dispatchers.IO) { display.desktopProblem() }; if (desktopProblem != null) return@LaunchedEffect }
    }
    var keyboard by remember { mutableStateOf(false) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var runText by remember { mutableStateOf("") }
    var last by remember { mutableStateOf(0 to 0) }

    fun sendKeys(keysyms: List<Int>) {
        val mods = buildList { if (ctrl) add(0xffe3); if (alt) add(0xffe9) }
        display.post { it.combo(mods + keysyms) }
        ctrl = false; alt = false
    }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = Screen.Chat }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Text("Screen", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text(
                vm.displayStatus ?: if (connected) "  ${display.resolution}" else "",
                Modifier.weight(1f).padding(start = 8.dp), color = Color(0xFF81858C), fontSize = 12.sp, maxLines = 1,
            )
            ToolbarText("Logs") { scope.launch { logText = withContext(Dispatchers.IO) { display.logs() } } }
            ToolbarText("Run") { running = true }
            ToolbarText("▲") { display.post { it.scroll(last.first, last.second, -3) } }
            ToolbarText("▼") { display.post { it.scroll(last.first, last.second, 3) } }
            ToolbarText(if (keyboard) "Hide keys" else "Keys") { keyboard = !keyboard }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it }
                .pointerInput(frame) {
                    detectTapGestures(
                        onTap = { p -> toScreen(p)?.let { (x, y) -> last = x to y; display.post { c -> c.click(x, y) } } },
                        onDoubleTap = { p -> toScreen(p)?.let { (x, y) -> last = x to y; display.post { c -> c.click(x, y, 1, 2) } } },
                        onLongPress = { p -> toScreen(p)?.let { (x, y) -> last = x to y; display.post { c -> c.click(x, y, 3) } } },
                    )
                }
                .pointerInput(frame) {
                    var cur = Offset.Zero
                    detectDragGestures(
                        onDragStart = { p -> cur = p; toScreen(p)?.let { (x, y) -> display.post { c -> c.pointer(x, y, 0); c.pointer(x, y, 1) } } },
                        onDrag = { change, delta -> change.consume(); cur += delta; toScreen(cur)?.let { (x, y) -> last = x to y; display.post { c -> c.pointer(x, y, 1) } } },
                        onDragEnd = { toScreen(cur)?.let { (x, y) -> display.post { c -> c.pointer(x, y, 0) } } },
                        onDragCancel = { toScreen(cur)?.let { (x, y) -> display.post { c -> c.pointer(x, y, 0) } } },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            val img = frame
            if (img != null && connected) {
                Canvas(Modifier.fillMaxSize()) {
                    tick // redraw when the framebuffer changes
                    val s = minOf(size.width / img.width, size.height / img.height)
                    val w = (img.width * s).toInt(); val h = (img.height * s).toInt()
                    drawImage(
                        img, dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
                        dstSize = IntSize(w, h), filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,
                    )
                }
            } else {
                Text(
                    error?.let { "Couldn't start the screen: $it" } ?: vm.displayStatus ?: "Starting the screen…",
                    Modifier.padding(24.dp), color = if (error != null) Color(0xFFF25A5A) else Color(0xFFADB2B8), fontSize = 14.sp,
                )
            }
        }
        desktopProblem?.let {
            Text(
                "XFCE didn't start, so this is the light desktop instead. XFCE said:\n$it",
                Modifier.fillMaxWidth().background(Color(0xFF2A1A1A)).padding(10.dp).clickable { desktopProblem = null },
                color = Color(0xFFF2A0A0), fontSize = 11.sp, maxLines = 10,
            )
        }
        if (keyboard) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyChip("Esc") { sendKeys(listOf(0xff1b)) }
                KeyChip("Tab") { sendKeys(listOf(0xff09)) }
                KeyChip("Ctrl", on = ctrl) { ctrl = !ctrl }
                KeyChip("Alt", on = alt) { alt = !alt }
                KeyChip("←") { sendKeys(listOf(0xff51)) }
                KeyChip("↑") { sendKeys(listOf(0xff52)) }
                KeyChip("↓") { sendKeys(listOf(0xff54)) }
                KeyChip("→") { sendKeys(listOf(0xff53)) }
                KeyChip("Enter") { sendKeys(listOf(0xff0d)) }
                KeyChip("⌫") { sendKeys(listOf(0xff08)) }
            }
            // A one-space field: typing adds characters after the space, Backspace removes it.
            val focus = remember { FocusRequester() }
            var field by remember { mutableStateOf(" ") }
            BasicTextField(
                field,
                { v ->
                    when {
                        v.isEmpty() -> sendKeys(listOf(0xff08))
                        v.length > 1 -> v.drop(1).forEach { ch -> ScreenTools.keysym(if (ch == '\n') "Return" else ch.toString())?.let { sendKeys(listOf(it)) } }
                    }
                    field = " "
                },
                Modifier.fillMaxWidth().height(1.dp).focusRequester(focus),
                textStyle = TextStyle(color = Color.Transparent),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }

    logText?.let { t ->
        AlertDialog(
            onDismissRequest = { logText = null },
            title = { Text("Screen logs") },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(t, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                }
            },
            confirmButton = { TextButton(onClick = { logText = null }) { Text("Close") } },
        )
    }

    if (running) {
        AlertDialog(
            onDismissRequest = { running = false },
            title = { Text("Run on the screen") },
            text = {
                OutlinedTextField(runText, { runText = it }, singleLine = true, placeholder = { Text("xterm, firefox, python3 game.py…") })
            },
            confirmButton = {
                TextButton(onClick = {
                    val cmd = runText.trim(); running = false
                    if (cmd.isNotEmpty()) display.post { display.launch(cmd) }
                }) { Text("Run") }
            },
            dismissButton = { TextButton(onClick = { running = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ToolbarText(label: String, onClick: () -> Unit) {
    Text(label, Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 9.dp, vertical = 8.dp), color = Color.White, fontSize = 13.sp)
}

@Composable
private fun KeyChip(label: String, on: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color(0xFF4176E6) else Color(0xFF2C2C2E)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(label, color = Color.White, fontSize = 13.sp) }
}
