package dev.opencrow.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenToolsTest {
    private class Fake : ScreenController {
        val log = mutableListOf<String>()
        var running = false
        override fun start(): String? { if (!running) log += "start"; running = true; return null }
        override fun stop() { log += "stop"; running = false }
        override fun size() = if (running) 1280 to 720 else null
        override fun launch(command: String): String? { log += "launch $command"; return null }
        override fun screenshot() = EncodedImage("image/png", byteArrayOf(1))
        override fun click(x: Int, y: Int, button: Int, count: Int) { log += "click $x $y $button $count" }
        override fun drag(x1: Int, y1: Int, x2: Int, y2: Int) { log += "drag $x1 $y1 $x2 $y2" }
        override fun move(x: Int, y: Int) { log += "move $x $y" }
        override fun scroll(x: Int, y: Int, amount: Int) { log += "scroll $x $y $amount" }
        override fun type(text: String) { log += "type $text" }
        override fun key(combo: String): String? = if (ScreenTools.combo(combo) == null) "unknown key" else { log += "key $combo"; null }
    }

    @Test fun actionsReachTheScreenAndStartItOnDemand() {
        val f = Fake(); val t = ScreenTools(f)
        assertTrue(t.run("screen", """{"action":"click","x":5000,"y":10,"button":"right","double":true}""").text.contains("1279,10"))
        assertEquals(listOf("start", "click 1279 10 3 2"), f.log)
        val shot = t.run("screen", """{"action":"screenshot"}""")
        assertEquals("data:image/png;base64,AQ==", shot.images!!.single())
        assertTrue(t.run("screen", """{"action":"key","key":"ctrl+shift+t"}""").text.startsWith("Pressed"))
        assertTrue(t.run("screen", """{"action":"key","key":"ctrl+nope"}""").isError)
        assertEquals(1, t.run("screen", """{"action":"type","text":"hi","look":true}""").images?.size)
        t.run("screen", """{"action":"stop"}""")
        assertEquals("stop", f.log.last())
        assertTrue(t.isReadOnly("screen", AgentJson.parseToJsonElement("""{"action":"screenshot"}""").let { it as kotlinx.serialization.json.JsonObject }))
    }

    @Test fun keysyms() {
        assertEquals(listOf(0xffe3, 's'.code), ScreenTools.combo("ctrl+s"))
        assertEquals(listOf(0xffe9, 0xffc1), ScreenTools.combo("alt+F4"))
        assertEquals(listOf(0xff0d), ScreenTools.combo("Return"))
        assertEquals(0x01000000 + 'ก'.code, ScreenTools.keysym("ก"))
    }
}
