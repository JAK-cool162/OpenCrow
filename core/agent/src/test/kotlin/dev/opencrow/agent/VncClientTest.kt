package dev.opencrow.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Runs against a real Xvfb + x11vnc when they're installed (skipped otherwise). */
class VncClientTest {
    private val procs = mutableListOf<Process>()
    private val logs = mutableListOf<File>()
    @After fun stop() { procs.forEach { it.destroyForcibly() } }

    private fun sh(vararg cmd: String, env: Map<String, String> = emptyMap()) =
        ProcessBuilder(*cmd).redirectErrorStream(true).redirectOutput(File.createTempFile("vnc-" + cmd[0], ".log").also { logs += it }).apply { environment().putAll(env) }.start().also { procs += it }

    @Test fun seesTheScreenAndMovesTheMouse() {
        assumeTrue(File("/usr/bin/Xvfb").exists() && File("/usr/bin/x11vnc").exists() && File("/usr/bin/xdotool").exists())
        val display = ":77"; val port = 5977
        File("/tmp/.X77-lock").delete(); File("/tmp/.X11-unix/X77").delete()
        sh("Xvfb", display, "-screen", "0", "320x200x24", "-nolisten", "tcp")
        Thread.sleep(800)
        sh("x11vnc", "-display", display, "-localhost", "-listen", "127.0.0.1", "-noipv6", "-rfbport", "$port", "-forever", "-shared", "-nopw", "-quiet")
        var c = VncClient(port = port)
        val t0 = System.currentTimeMillis()
        while (true) {
            try { c.connect(); break } catch (e: Exception) {
                if (System.currentTimeMillis() - t0 > 15_000) throw AssertionError("alive=" + procs.map { it.isAlive } + " exit=" + procs.map { if (it.isAlive) null else it.exitValue() } + "\n" + logs.joinToString("\n") { it.name + ":\n" + it.readText().takeLast(800) }, e)
                Thread.sleep(300); c = VncClient(port = port)
            }
        }
        assertEquals(320, c.width); assertEquals(200, c.height)
        ProcessBuilder("xsetroot", "-solid", "#ff8000").apply { environment()["DISPLAY"] = display }.start().waitFor()

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline && c.snapshot().third[100 * 320 + 100] != 0xffff8000.toInt()) Thread.sleep(100)
        assertEquals("orange root window", Integer.toHexString(0xffff8000.toInt()), Integer.toHexString(c.snapshot().third[100 * 320 + 100]))
        c.click(123, 45)
        Thread.sleep(300)
        val loc = ProcessBuilder("xdotool", "getmouselocation").apply { environment()["DISPLAY"] = display }.start().inputStream.bufferedReader().readText()
        assertTrue(loc, loc.contains("x:123 y:45"))
        c.close()
    }
}
