package dev.opencrow.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Screen mode: the Linux environment's virtual screen.
 *
 * Touch mode: tap = click there, long press = right click, drag = drag.
 * Trackpad mode: drag moves the cursor, tap = click, tap-and-hold then move = drag,
 * two-finger tap = right click, two-finger drag = scroll.
 * Both: pinch to zoom (two fingers pan while zoomed). Frames are drawn in step with the display.
 */
@Composable
fun DisplayScreen(vm: MainViewModel) {
    val display = vm.display
    val activity = LocalContext.current as? Activity
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var connected by remember { mutableStateOf(display.running) }
    LaunchedEffect(Unit) {
        error = withContext(Dispatchers.IO) { display.start() }
        connected = display.running
    }
    var landscape by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            display.touch()
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // The screen comes straight from Xvfb's framebuffer file, copied once per display frame.
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(connected) {
        var bmp: Bitmap? = null
        var buf: IntArray? = null
        var lastCheck = 0L
        while (true) {
            withFrameNanos { }
            val f = withContext(Dispatchers.Default) { display.readFrame(buf) }
            if (f != null) {
                val (w, h, px) = f
                buf = px
                if (bmp == null || bmp.width != w || bmp.height != h) { bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); frame = bmp.asImageBitmap() }
                bmp.setPixels(px, 0, w, 0, 0, w, h)
                tick++
            } else delay(100)
            val now = System.currentTimeMillis()
            if (now - lastCheck > 1000) {
                lastCheck = now
                display.touch()
                val c = display.client
                if (c != null && !c.connected && connected) { connected = false; error = c.lastError ?: "the screen closed" }
            }
        }
    }

    // View transform: fit scale x zoom, plus pan (in view pixels).
    var box by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var trackpad by remember { mutableStateOf(display.trackpad) }
    // The mouse position in screen pixels (drawn by us: Xvfb's framebuffer has no cursor).
    var curX by remember { mutableFloatStateOf(100f) }
    var curY by remember { mutableFloatStateOf(100f) }

    fun fit(img: ImageBitmap) = minOf(box.width.toFloat() / img.width, box.height.toFloat() / img.height)
    fun scale(img: ImageBitmap) = fit(img) * zoom
    fun origin(img: ImageBitmap): Offset {
        val s = scale(img)
        return Offset((box.width - img.width * s) / 2 + panX, (box.height - img.height * s) / 2 + panY)
    }
    fun toScreen(p: Offset): Pair<Float, Float>? {
        val img = frame ?: return null
        val o = origin(img); val s = scale(img)
        return ((p.x - o.x) / s).coerceIn(0f, img.width - 1f) to ((p.y - o.y) / s).coerceIn(0f, img.height - 1f)
    }
    /** Keep the pan inside the image, and in trackpad mode keep the cursor in view. */
    fun clampPan(followCursor: Boolean) {
        val img = frame ?: return
        val s = scale(img)
        val maxX = maxOf(0f, (img.width * s - box.width) / 2); val maxY = maxOf(0f, (img.height * s - box.height) / 2)
        if (followCursor && zoom > 1f) {
            val o = origin(img)
            val cx = o.x + curX * s; val cy = o.y + curY * s
            val margin = 60f
            if (cx < margin) panX += margin - cx
            if (cx > box.width - margin) panX -= cx - (box.width - margin)
            if (cy < margin) panY += margin - cy
            if (cy > box.height - margin) panY -= cy - (box.height - margin)
        }
        panX = panX.coerceIn(-maxX, maxX); panY = panY.coerceIn(-maxY, maxY)
    }
    fun pointer(mask: Int) { val x = curX.toInt(); val y = curY.toInt(); display.post { it.pointer(x, y, mask) } }

    // If XFCE failed and the screen fell back to Openbox, say why.
    var desktopProblem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(connected) {
        if (connected) repeat(20) { delay(1500); desktopProblem = withContext(Dispatchers.IO) { display.desktopProblem() }; if (desktopProblem != null) return@LaunchedEffect }
    }
    var keyboard by remember { mutableStateOf(false) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var runText by remember { mutableStateOf("") }
    var logText by remember { mutableStateOf<String?>(null) }

    fun sendKeys(keysyms: List<Int>) {
        val mods = buildList { if (ctrl) add(0xffe3); if (alt) add(0xffe9) }
        display.post { it.combo(mods + keysyms) }
        ctrl = false; alt = false
    }

    val chrome = !landscape
    Column(Modifier.fillMaxSize().background(Color.Black).then(if (chrome) Modifier.statusBarsPadding() else Modifier).navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().height(if (landscape) 40.dp else 52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = Screen.Chat }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Text(
                vm.displayStatus ?: if (connected) display.resolution + if (zoom > 1.01f) "  ×%.1f".format(zoom) else "" else "",
                Modifier.weight(1f).padding(start = 4.dp), color = Color(0xFF81858C), fontSize = 12.sp, maxLines = 1,
            )
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ToolbarText(if (trackpad) "Trackpad" else "Touch", on = trackpad) { trackpad = !trackpad; display.trackpad = trackpad }
                ToolbarText(if (landscape) "Portrait" else "Landscape") {
                    landscape = !landscape
                    activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                if (zoom > 1.01f) ToolbarText("Fit") { zoom = 1f; panX = 0f; panY = 0f }
                ToolbarText("Run") { running = true }
                ToolbarText("Logs") { scope.launch { logText = withContext(Dispatchers.IO) { display.logs() } } }
                ToolbarText(if (keyboard) "Hide keys" else "Keys") { keyboard = !keyboard }
            }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it }
                .pointerInput(trackpad, frame) {
                    // One finger: touch or trackpad. Two fingers: pinch-zoom and pan (or scroll in
                    // trackpad mode when not zoomed). Two-finger tap = right click.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = down.position
                        val t0 = down.uptimeMillis
                        var moved = false
                        var maxPointers = 1
                        var held = false
                        var longDone = false
                        var lastSpan = 0f
                        var lastCentroid = Offset.Zero
                        var scrollAcc = 0f
                        val slop = viewConfiguration.touchSlop
                        if (!trackpad) toScreen(start)?.let { (x, y) -> curX = x; curY = y; pointer(0) }
                        while (true) {
                            val waitLong = !moved && !longDone && maxPointers == 1
                            val left = 450L - (android.os.SystemClock.uptimeMillis() - t0)
                            val ev = if (waitLong) withTimeoutOrNull(maxOf(1L, left)) { awaitPointerEvent() } else awaitPointerEvent()
                            if (ev == null) {
                                longDone = true
                                if (trackpad) { held = true; pointer(1) } else { val x = curX.toInt(); val y = curY.toInt(); display.post { it.click(x, y, 3) } }
                                continue
                            }
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            maxPointers = maxOf(maxPointers, pressed.size)
                            val img = frame
                            if (pressed.size >= 2 && img != null) {
                                val a = pressed[0].position; val b = pressed[1].position
                                val centroid = Offset((a.x + b.x) / 2, (a.y + b.y) / 2)
                                val span = hypot(a.x - b.x, a.y - b.y)
                                if (lastSpan > 0f) {
                                    val factor = span / lastSpan
                                    val d = centroid - lastCentroid
                                    if (abs(factor - 1f) > 0.002f) {
                                        // Zoom around the fingers.
                                        val before = toScreen(centroid)
                                        zoom = (zoom * factor).coerceIn(1f, 5f)
                                        if (zoom <= 1.001f) { panX = 0f; panY = 0f }
                                        else if (before != null) {
                                            val o = origin(img); val sc = scale(img)
                                            panX += centroid.x - (o.x + before.first * sc); panY += centroid.y - (o.y + before.second * sc)
                                        }
                                    }
                                    if (trackpad && zoom <= 1.01f) {
                                        scrollAcc += d.y
                                        while (abs(scrollAcc) >= 40f) {
                                            val up = scrollAcc > 0
                                            val x = curX.toInt(); val y = curY.toInt()
                                            display.post { it.scroll(x, y, if (up) -1 else 1) }
                                            scrollAcc -= if (up) 40f else -40f
                                        }
                                    } else { panX += d.x; panY += d.y }
                                    clampPan(false)
                                    if (d.getDistance() > 1f || abs(factor - 1f) > 0.01f) moved = true
                                }
                                lastSpan = span; lastCentroid = centroid
                            } else if (maxPointers == 1 && img != null) {
                                val c = pressed[0]
                                if (!moved && (c.position - start).getDistance() > slop) moved = true
                                if (moved) {
                                    if (trackpad) {
                                        val d = (c.position - c.previousPosition) * (1.4f / scale(img))
                                        curX = (curX + d.x).coerceIn(0f, img.width - 1f); curY = (curY + d.y).coerceIn(0f, img.height - 1f)
                                        pointer(if (held) 1 else 0)
                                        clampPan(true)
                                    } else {
                                        if (!held && !longDone) { held = true; pointer(1) }
                                        toScreen(c.position)?.let { (x, y) -> curX = x; curY = y; pointer(if (held) 1 else 0) }
                                    }
                                }
                            }
                            ev.changes.forEach { it.consume() }
                        }
                        when {
                            held -> pointer(0)
                            !moved && !longDone && maxPointers == 1 -> { val x = curX.toInt(); val y = curY.toInt(); display.post { it.click(x, y) } }
                            !moved && maxPointers == 2 -> { val x = curX.toInt(); val y = curY.toInt(); display.post { it.click(x, y, 3) } }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val img = frame
            if (img != null && connected) {
                Canvas(Modifier.fillMaxSize()) {
                    tick // redraw on every new frame
                    val s = scale(img); val o = origin(img)
                    drawImage(
                        img, dstOffset = IntOffset(o.x.toInt(), o.y.toInt()),
                        dstSize = IntSize((img.width * s).toInt(), (img.height * s).toInt()),
                        filterQuality = if (s >= 1f) FilterQuality.None else FilterQuality.Medium,
                    )
                    // Arrow cursor at the mouse position.
                    val cx = o.x + curX * s; val cy = o.y + curY * s
                    val k = 1.6f * density
                    val arrow = Path().apply {
                        moveTo(cx, cy); lineTo(cx, cy + 14 * k); lineTo(cx + 4 * k, cy + 10.5f * k)
                        lineTo(cx + 7 * k, cy + 16 * k); lineTo(cx + 9 * k, cy + 15 * k); lineTo(cx + 6.2f * k, cy + 9.6f * k)
                        lineTo(cx + 11 * k, cy + 9.6f * k); close()
                    }
                    drawPath(arrow, Color.White)
                    drawPath(arrow, Color.Black, style = Stroke(1.2f * density))
                }
            } else {
                Text(
                    error?.let { "Couldn't start the screen: $it" } ?: vm.displayStatus
                        ?: if (connected) "Waiting for the picture…" + (display.frameProblem?.let { "\n($it; trying the slower way)" } ?: "") else "Starting the screen…",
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
                    Text(t, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = { TextButton(onClick = { logText = null }) { Text("Close") } },
        )
    }

    if (running) {
        AlertDialog(
            onDismissRequest = { running = false },
            title = { Text("Run on the screen") },
            text = { OutlinedTextField(runText, { runText = it }, singleLine = true, placeholder = { Text("xterm, firefox, python3 game.py…") }) },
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
private fun ToolbarText(label: String, on: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color(0xFF26324A) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 9.dp, vertical = 8.dp),
        color = Color.White, fontSize = 13.sp, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
    )
}

@Composable
private fun KeyChip(label: String, on: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color(0xFF4176E6) else Color(0xFF2C2C2E)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(label, color = Color.White, fontSize = 13.sp) }
}
