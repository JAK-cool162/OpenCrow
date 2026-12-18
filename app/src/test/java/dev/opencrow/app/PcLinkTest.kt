package dev.opencrow.app

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The phone side of "OpenCrow on a PC": the real bridge script with a stand-in for dsh, driven through the view model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowKeyVault::class, ShadowPermissions::class])
class PcLinkTest {
    private fun await(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    @Test fun talkToThePcThroughTheBridge() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "tools/opencrow-bridge/opencrow-bridge.js").exists() }
        assumeTrue("repo root not found", dir != null)
        val node = runCatching { ProcessBuilder("node", "--version").start().also { it.waitFor() }.exitValue() == 0 }.getOrDefault(false)
        assumeTrue("node is not installed", node)
        val bridgeDir = File(dir, "tools/opencrow-bridge")
        val state = File(System.getProperty("java.io.tmpdir"), "pc-link-" + System.nanoTime()).apply { mkdirs() }
        val proc = ProcessBuilder("node", File(bridgeDir, "opencrow-bridge.js").path, "--cwd", state.path, "--state", state.path, "--port", "0",
            "--dsh", "node " + File(bridgeDir, "test/mock-dsh.js").path).redirectErrorStream(true).start()
        try {
            val out = StringBuilder()
            val reader = proc.inputStream.bufferedReader()
            var link: String? = null
            val t0 = System.currentTimeMillis()
            while (link == null && System.currentTimeMillis() - t0 < 10_000) {
                val line = reader.readLine() ?: break
                out.appendLine(line)
                Regex("Pair link\\s*:\\s*(\\S+)").find(line)?.let { link = it.groupValues[1] }
            }
            assertTrue("bridge did not start:\n$out", link != null)
            Thread { reader.forEachLine { } }.apply { isDaemon = true; start() } // keep draining

            val app = ApplicationProvider.getApplicationContext<Application>()
            app.applicationInfo.nativeLibraryDir = File(app.cacheDir, "native").apply { mkdirs() }.path
            shadowOf(app.packageManager).setPackagesForUid(android.os.Process.myUid(), app.packageName)
            val vm = MainViewModel(app)

            vm.connectPc("opencrow-remote://127.0.0.1:1/?token=nope", "")
            await("a readable error for a bad address") { vm.pcStatus?.startsWith("Can't reach") == true }
            assertNull(vm.pcAddress)

            vm.connectPc(link!!, "")
            await("paired and on the PC") { vm.onPc && vm.pcAddress != null }
            assertEquals(null, vm.workspaceDir)

            // A message shows at once, then the answer; the chat gets listed.
            vm.send("hello")
            await("the answer") { vm.messages.any { it.content == "answer:yes" } && !vm.running }
            assertEquals(listOf("user", "assistant"), vm.messages.map { it.role })
            assertEquals("hmm", vm.messages.last().reasoningContent)
            await("the chat on the list") { vm.chats.size == 1 }

            // A question from the PC reaches the phone, and the answer goes back.
            vm.send("ask")
            await("an approval") { vm.pending != null }
            assertEquals("bash", vm.pending!!.call.function.name)
            assertEquals("needs more access", vm.pending!!.note)
            vm.answerApproval(true)
            await("the allowed answer") { vm.messages.any { it.content == "answer:allowed-once" } && !vm.running }
            assertNull(vm.pending)

            // Stop ends a turn that never finishes; the chat is still usable.
            vm.send("hang")
            await("running") { vm.running }
            vm.stop()
            await("stopped") { !vm.running }
            vm.send("again")
            await("answer after stop") { vm.messages.count { it.content == "answer:yes" } == 2 && !vm.running }

            // Thinking goes to the PC.
            vm.setThinking("max")
            await("effort") { vm.pcEffort == "max" }

            // Reopening the chat replays it from the bridge.
            val id = vm.chatId!!
            vm.newChat()
            assertEquals(0, vm.messages.size)
            vm.openChat(id)
            await("history replayed") { vm.messages.count { it.role == "user" } == 4 }
        } finally { proc.destroy() }
    }
}
