package dev.opencrow.app

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import java.net.ServerSocket
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.net.InetSocketAddress

/** In-memory stand-in: Robolectric has no AndroidKeyStore. */
@Implements(KeyVault::class)
class ShadowKeyVault {
    private var entry = ""
    @Implementation fun __constructor__(context: android.content.Context, entry: String) { this.entry = entry }
    @Implementation fun get(): String? = store[entry]
    @Implementation fun set(value: String?) { if (value.isNullOrBlank()) store.remove(entry) else store[entry] = value.trim() }
    companion object { val store = HashMap<String, String>() }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", shadows = [ShadowKeyVault::class])
class FrameWatchTest {
    @get:Rule val rule = createComposeRule()

    private fun sse(text: String) = "data: $text\n\n"
    private fun delta(field: String, v: String) =
        """{"choices":[{"index":0,"delta":{"$field":${kotlinx.serialization.json.JsonPrimitive(v)}}}]}"""

    @Test fun talkAndWatchEveryFrame() {
        val out = File(System.getProperty("frames.dir") ?: "/tmp/frames").apply { deleteRecursively(); mkdirs() }
        val reasoning = "The user says hello. I should greet them briefly and offer help. Keep it short and friendly. ".repeat(3).split(" ")
        val answer = "Hello! 👋 I'm OpenCrow.\n\nHere is what I can do:\n\n- **Write code** in your project\n- Run `shell` commands\n- Search the web\n\n```kotlin\nfun main() = println(\"hi\")\n```\n\nWhat shall we build?".split(" ")
        val server = ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val serving = Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        val inp = sock.getInputStream()
                        // Read headers, then the body by Content-Length.
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) head.append(inp.read().also { if (it < 0) return@runCatching }.toChar())
                        val len = Regex("(?i)content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                        repeat(len) { inp.read() }
                        val o = sock.getOutputStream()
                        o.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                        fun w(s: String) { o.write(sse(s).toByteArray()); o.flush() }
                        Thread.sleep(300)
                        reasoning.forEach { w(delta("reasoning_content", "$it ")); Thread.sleep(35) }
                        answer.forEach { w(delta("content", "$it ")); Thread.sleep(35) }
                        w("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":1200,"completion_tokens":180,"total_tokens":1380,"prompt_cache_hit_tokens":1000,"prompt_cache_miss_tokens":200}}""")
                        o.write("data: [DONE]\n\n".toByteArray()); o.flush(); sock.close()
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }
        try {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val vm = MainViewModel(app)
            vm.saveProvider(ProviderEntry("fake", "Fake", "http://127.0.0.1:${server.localPort}/v1", listOf("m")), "k")
            vm.setModel(ModelIds.of("fake", "m"))
            vm.finishSetup()
            rule.mainClock.autoAdvance = false
            rule.setContent { OpenCrowTheme(vm.settings) { HomeScreen(vm) } }
            var n = 0
            fun frame(tag: String) {
                rule.mainClock.advanceTimeBy(33)
                Thread.sleep(33)
                val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
                File(out, "f%04d_%s.png".format(n++, tag)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            repeat(10) { frame("idle") }
            vm.send("hello, who are you?")
            repeat(260) { frame(if (vm.running) "run" else "done") }
            println("FRAMES: $n, error=${vm.error}, running=${vm.running}")
        } finally { server.close() }
    }
}
