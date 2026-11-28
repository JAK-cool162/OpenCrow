package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Controls the Linux environment's virtual screen (X display shown in the app's Screen mode).
 * The app implements it with a VNC connection; nothing runs until something asks for it.
 */
interface ScreenController {
    /** Starts the screen if needed; returns an error message or null. */
    fun start(): String?
    fun stop()
    /** Width and height in pixels, or null when not running. */
    fun size(): Pair<Int, Int>?
    /** Starts a GUI program on the screen (it keeps running after this returns). */
    fun launch(command: String): String?
    /** The current screen as an image, or null. */
    fun screenshot(): EncodedImage?
    fun click(x: Int, y: Int, button: Int, count: Int)
    fun drag(x1: Int, y1: Int, x2: Int, y2: Int)
    fun move(x: Int, y: Int)
    fun scroll(x: Int, y: Int, amount: Int)
    fun type(text: String)
    /** A key or combination such as "Return", "ctrl+s", "alt+F4". Returns an error for unknown names. */
    fun key(combo: String): String?
}

class ScreenTools(private val screen: ScreenController) : ToolProvider {
    override fun definitions(): List<JsonObject> = listOf(DEF)
    override fun handles(name: String) = name == "screen"
    override fun isReadOnly(name: String, args: JsonObject) =
        args["action"]?.jsonPrimitive?.contentOrNull in setOf("screenshot", "size")

    override fun run(name: String, argumentsJson: String): ToolResult {
        val a = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        val action = a.s("action") ?: return ToolResult("Error: missing 'action'", true)
        if (action == "stop") { screen.stop(); return ToolResult("Screen stopped.") }
        screen.start()?.let { return ToolResult("Error: the screen didn't start: $it", true) }
        val (w, h) = screen.size() ?: return ToolResult("Error: the screen isn't running", true)
        fun xy(kx: String = "x", ky: String = "y"): Pair<Int, Int>? {
            val x = a.i(kx) ?: return null; val y = a.i(ky) ?: return null
            return x.coerceIn(0, w - 1) to y.coerceIn(0, h - 1)
        }
        val done: String = when (action) {
            "start", "size" -> "Screen is running, ${w}x$h."
            "screenshot" -> return shot("Screen ${w}x$h.")
            "launch" -> {
                val cmd = a.s("command") ?: return ToolResult("Error: missing 'command'", true)
                screen.launch(cmd)?.let { return ToolResult("Error: $it", true) }
                Thread.sleep(((a.i("wait") ?: 2).coerceIn(0, 30)) * 1000L)
                "Launched: $cmd"
            }
            "click" -> {
                val (x, y) = xy() ?: return ToolResult("Error: click needs x and y", true)
                val button = when (a.s("button")) { "right" -> 3; "middle" -> 2; else -> 1 }
                screen.click(x, y, button, if (a["double"]?.jsonPrimitive?.booleanOrNull == true) 2 else 1)
                "Clicked at $x,$y."
            }
            "move" -> { val (x, y) = xy() ?: return ToolResult("Error: move needs x and y", true); screen.move(x, y); "Moved to $x,$y." }
            "drag" -> {
                val (x1, y1) = xy() ?: return ToolResult("Error: drag needs x, y, to_x, to_y", true)
                val (x2, y2) = xy("to_x", "to_y") ?: return ToolResult("Error: drag needs x, y, to_x, to_y", true)
                screen.drag(x1, y1, x2, y2); "Dragged $x1,$y1 to $x2,$y2."
            }
            "scroll" -> {
                val (x, y) = xy() ?: (w / 2 to h / 2)
                val amount = a.i("amount") ?: 3
                screen.scroll(x, y, amount); "Scrolled ${if (amount > 0) "down" else "up"} ${kotlin.math.abs(amount)} at $x,$y."
            }
            "type" -> { val t = a.s("text") ?: return ToolResult("Error: missing 'text'", true); screen.type(t); "Typed ${t.length} characters." }
            "key" -> {
                val k = a.s("key") ?: return ToolResult("Error: missing 'key'", true)
                screen.key(k)?.let { return ToolResult("Error: $it", true) }
                "Pressed $k."
            }
            else -> return ToolResult("Error: unknown action '$action'", true)
        }
        // Optionally look right after acting, so the model sees the effect in the same step.
        if (a["look"]?.jsonPrimitive?.booleanOrNull == true) { Thread.sleep(400); return shot(done) }
        return ToolResult(done)
    }

    private fun shot(text: String): ToolResult {
        val img = screen.screenshot() ?: return ToolResult("Error: couldn't capture the screen", true)
        return ToolResult(text, images = listOf("data:${img.mime};base64," + java.util.Base64.getEncoder().encodeToString(img.bytes)))
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.i(k: String) = this[k]?.jsonPrimitive?.intOrNull

    companion object {
        private val DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"screen","description":"The Linux environment's virtual screen, which the user can watch in OpenCrow's Screen mode. Use it to run and check GUI programs (games, apps, browsers). Actions: start; launch {command} (a GUI program, keeps running; use this, not the linux tool, for anything with a window); screenshot (see the screen); click {x,y,button?,double?}; move {x,y}; drag {x,y,to_x,to_y}; scroll {x?,y?,amount: + down / - up}; type {text}; key {key: e.g. Return, ctrl+s, alt+F4}; stop. Coordinates are screen pixels as in the screenshot. Add look:true to an action to get a screenshot right after it. The screen starts on first use and stops when idle.","parameters":{"type":"object","properties":{"action":{"type":"string","enum":["start","launch","screenshot","click","move","drag","scroll","type","key","stop"]},"command":{"type":"string"},"x":{"type":"integer"},"y":{"type":"integer"},"to_x":{"type":"integer"},"to_y":{"type":"integer"},"button":{"type":"string","enum":["left","right","middle"]},"double":{"type":"boolean"},"amount":{"type":"integer"},"text":{"type":"string"},"key":{"type":"string"},"wait":{"type":"integer","description":"launch: seconds to wait before returning (default 2)"},"look":{"type":"boolean"}},"required":["action"]}}}"""
            ).jsonObject
        }

        /** X11 keysyms for key names; single characters map to their own keysym. */
        fun keysym(name: String): Int? {
            val n = name.trim()
            if (n.length == 1) return n[0].code.let { if (it <= 0xff) it else 0x01000000 + it }
            NAMED[n.lowercase()]?.let { return it }
            Regex("f([0-9]{1,2})").matchEntire(n.lowercase())?.let { val k = it.groupValues[1].toInt(); if (k in 1..12) return 0xffbe + k - 1 }
            return null
        }

        val MODIFIERS = mapOf("ctrl" to 0xffe3, "control" to 0xffe3, "shift" to 0xffe1, "alt" to 0xffe9, "super" to 0xffeb, "meta" to 0xffeb, "win" to 0xffeb)

        private val NAMED = mapOf(
            "return" to 0xff0d, "enter" to 0xff0d, "escape" to 0xff1b, "esc" to 0xff1b, "tab" to 0xff09,
            "backspace" to 0xff08, "delete" to 0xffff, "del" to 0xffff, "insert" to 0xff63, "home" to 0xff50, "end" to 0xff57,
            "pageup" to 0xff55, "page_up" to 0xff55, "pagedown" to 0xff56, "page_down" to 0xff56,
            "left" to 0xff51, "up" to 0xff52, "right" to 0xff53, "down" to 0xff54, "space" to 0x20,
        ) + MODIFIERS

        /** "ctrl+shift+t" -> modifier keysyms then the key, or null if a part is unknown. */
        fun combo(combo: String): List<Int>? {
            val parts = combo.split('+').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(combo) }
            return parts.map { keysym(it) ?: return null }
        }
    }
}
