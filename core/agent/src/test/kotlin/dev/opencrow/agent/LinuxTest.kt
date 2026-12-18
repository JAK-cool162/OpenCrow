package dev.opencrow.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LinuxTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Builds a real .tar.gz with the system tar, so the extractor is tested against the genuine format. */
    private fun makeRootfs(): File {
        val src = tmp.newFolder("src")
        File(src, "bin").mkdirs(); File(src, "etc").mkdirs(); File(src, "usr/lib").mkdirs()
        File(src, "bin/busybox").apply { writeText("#!/bin/sh\necho hi\n"); setExecutable(true) }
        Files.createSymbolicLink(File(src, "bin/sh").toPath(), File("busybox").toPath())
        File(src, "etc/os-release").writeText("NAME=Alpine\n")
        val long = "usr/lib/" + "x".repeat(120) + ".so"
        File(src, long).writeText("long name")
        val out = File(tmp.root, "rootfs.tar.gz")
        val p = ProcessBuilder("tar", "-czf", out.path, "-C", src.path, ".").redirectErrorStream(true).start()
        assertEquals(0, p.waitFor())
        return out
    }

    @Test fun extractsFilesSymlinksExecBitsAndLongNames() {
        val archive = makeRootfs()
        val dest = File(tmp.root, "root")
        val n = archive.inputStream().use { TarGz.extract(it, dest) }
        assertTrue(n >= 3)
        assertEquals("NAME=Alpine\n", File(dest, "etc/os-release").readText())
        assertTrue(File(dest, "bin/busybox").canExecute())
        assertTrue(Files.isSymbolicLink(File(dest, "bin/sh").toPath()))
        assertEquals("busybox", Files.readSymbolicLink(File(dest, "bin/sh").toPath()).toString())
        assertEquals("long name", File(dest, "usr/lib/" + "x".repeat(120) + ".so").readText())
    }

    @Test fun linuxToolPassesCommandTimeoutAndWorkdir() {
        var got: Triple<String, Int, String?>? = null
        val t = LinuxTools { c, secs, wd -> got = Triple(c, secs, wd); ToolResult("ok\n[exit code: 0]") }
        val r = t.run("linux", """{"description":"install ffmpeg","command":"apk add ffmpeg","timeoutMs":600000,"workdir":"/workspace/video"}""")
        assertFalse(r.isError)
        assertEquals(Triple("apk add ffmpeg", 600, "/workspace/video"), got)
        assertTrue(Agent.defaultSystemPrompt("p", linux = true).contains("apk"))
        assertFalse(Agent.defaultSystemPrompt("p").contains("Alpine"))
    }
}
