package dev.opencrow.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Runs against a real Xvfb when installed (skipped otherwise). */
class XvfbFramebufferTest {
    private var xvfb: Process? = null
    @After fun stop() { xvfb?.destroyForcibly() }

    @Test fun readsTheScreenFromXvfbsFile() {
        assumeTrue(File("/usr/bin/Xvfb").exists() && File("/usr/bin/xsetroot").exists())
        File("/tmp/.X89-lock").delete(); File("/tmp/.X11-unix/X89").delete()
        val dir = File.createTempFile("xfb", "").apply { delete(); mkdirs() }
        xvfb = ProcessBuilder("Xvfb", ":89", "-screen", "0", "320x200x24", "-fbdir", dir.path, "-nolisten", "tcp", "-noreset")
            .redirectErrorStream(true).redirectOutput(File(dir, "log")).start()
        val file = File(dir, "Xvfb_screen0")
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && !(file.exists() && file.length() > 256_000)) Thread.sleep(100)
        fun paint(color: String) = ProcessBuilder("xsetroot", "-solid", color).apply { environment()["DISPLAY"] = ":89" }.start().waitFor()
        XvfbFramebuffer(file).use { fb ->
            assertEquals(320, fb.width); assertEquals(200, fb.height)
            // The file exists before the server takes connections: paint until it shows.
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 10_000 && fb.snapshot()[100 * 320 + 100] != 0xffff8000.toInt()) { paint("#ff8000"); Thread.sleep(200) }
            assertEquals(Integer.toHexString(0xffff8000.toInt()), Integer.toHexString(fb.snapshot()[100 * 320 + 100]))
            paint("#0040ff")
            Thread.sleep(300)
            // Same mapping, new pixels: the file is live.
            assertEquals(Integer.toHexString(0xff0040ff.toInt()), Integer.toHexString(fb.snapshot()[5]))
        }
    }
}
