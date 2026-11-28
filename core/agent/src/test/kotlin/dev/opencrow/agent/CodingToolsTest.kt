package dev.opencrow.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CodingToolsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var ws: Workspace
    private fun tools(): CodingTools { ws = Workspace(tmp.newFolder("p")); return CodingTools(ws) }
    private fun file(path: String) = File(ws.root, path)
    private fun put(path: String, text: String) = file(path).apply { parentFile.mkdirs(); writeText(text) }

    private fun patch(vararg lines: String) = """{"input":${kotlinx.serialization.json.JsonPrimitive((listOf("*** Begin Patch") + lines + "*** End Patch").joinToString("\n"))}}"""

    @Test fun applyPatchChangesSeveralFilesAndPlacesInOneCall() {
        val t = tools()
        put("src/a.kt", "fun a() {\n    return 1\n}\n\nfun b() {\n    return 2\n}\n")
        put("src/old.kt", "old\n")
        put("gone.txt", "bye\n")
        val r = t.run("apply_patch", patch(
            "*** Update File: src/a.kt",
            "@@ fun a() {",
            "-    return 1",
            "+    return 10",
            "@@ fun b() {",
            "-    return 2",
            "+    return 20",
            "*** Add File: src/new.kt",
            "+fun c() = 3",
            "*** Update File: src/old.kt",
            "*** Move to: src/renamed.kt",
            "@@",
            "-old",
            "+renamed",
            "*** Delete File: gone.txt",
        ))
        assertFalse(r.text, r.isError)
        assertEquals("fun a() {\n    return 10\n}\n\nfun b() {\n    return 20\n}\n", file("src/a.kt").readText())
        assertEquals("fun c() = 3\n", file("src/new.kt").readText())
        assertEquals("renamed\n", file("src/renamed.kt").readText())
        assertFalse(file("src/old.kt").exists())
        assertFalse(file("gone.txt").exists())
        assertTrue(r.text, r.text.contains("Updated src/a.kt (+2 -2)"))
    }

    @Test fun rejectedPatchChangesNothing() {
        val t = tools()
        put("a.txt", "one\ntwo\n")
        val r = t.run("apply_patch", patch(
            "*** Update File: a.txt",
            "-one",
            "+ONE",
            "*** Update File: a.txt",
            "-does not exist",
            "+x",
        ))
        assertTrue(r.isError)
        assertTrue(r.text, r.text.contains("weren't found"))
        assertEquals("one\ntwo\n", file("a.txt").readText())
    }

    @Test fun patchToleratesTrailingSpacesAndAppendsAtEnd() {
        val t = tools()
        put("a.txt", "keep   \nlast\n")
        val r = t.run("apply_patch", patch(
            "*** Update File: a.txt",
            " keep",
            "-last",
            "+LAST",
            "*** Update File: a.txt",
            "+appended",
            "*** End of File",
        ))
        assertFalse(r.text, r.isError)
        assertEquals("keep   \nLAST\nappended\n", file("a.txt").readText())
    }

    @Test fun malformedPatchIsExplained() {
        val t = tools()
        assertTrue(t.run("apply_patch", """{"input":"no header"}""").text.contains("Begin Patch"))
        put("a.txt", "x\n")
        assertTrue(t.run("apply_patch", patch("*** Add File: a.txt", "+y")).text.contains("already exists"))
    }

    @Test fun globMatchesByNameAnywhereOrByAnchoredPath() {
        val t = tools()
        put("src/main/App.kt", ""); put("src/test/AppTest.kt", ""); put("README.md", ""); put("build/out.kt", "")
        val all = t.run("glob", """{"pattern":"*.kt"}""").text.lines().toSet()
        assertEquals(setOf("src/main/App.kt", "src/test/AppTest.kt"), all) // build/ skipped
        assertEquals("src/test/AppTest.kt", t.run("glob", """{"pattern":"src/test/**/*.kt"}""").text)
        assertEquals("README.md", t.run("glob", """{"pattern":"*.{md,txt}"}""").text)
    }

    @Test fun grepGroupsByFileAndFilters() {
        val t = tools()
        put("a.kt", "val x = 1\nval needle = 2\n"); put("b.js", "needle()\n"); put("c.kt", "nothing\n")
        val r = t.run("grep", """{"pattern":"needle","include":"*.kt"}""").text
        assertEquals("a.kt:\n  2: val needle = 2", r)
        assertTrue(t.run("grep", """{"pattern":"needle"}""").text.contains("b.js:\n  1: needle()"))
    }

    @Test fun readRangeEditAndBashMarker() {
        val t = tools()
        put("n.txt", (1..10).joinToString("\n") { "line $it" })
        val r = t.run("read", """{"file_path":"n.txt","offset":3,"limit":2}""").text
        assertEquals("3\tline 3\n4\tline 4\n[showing lines 3-4 of 10; continue with offset=5]", r)
        assertTrue(t.run("edit", """{"file_path":"n.txt","old_string":"line 1","new_string":"x"}""").text.contains("matches 2 places"))
        assertFalse(t.run("edit", """{"file_path":"n.txt","old_string":"line 10","new_string":"ten"}""").isError)
        val b = t.run("bash", """{"description":"list","command":"echo hi; exit 3"}""")
        assertTrue(b.isError)
        assertTrue(b.text, b.text.endsWith("[exit code: 3]"))
        assertTrue(t.isReadOnly("grep", kotlinx.serialization.json.buildJsonObject { }))
        assertFalse(t.isReadOnly("apply_patch", kotlinx.serialization.json.buildJsonObject { }))
    }

    @Test fun newChatsGetTheNewToolsWhileOldNamesStillRun() {
        val ws = Workspace(tmp.newFolder("q"))
        val names = Toolbox(listOf(CodingTools(ws), LegacyWorkspaceTools(ws), WebTools(ws))).definitions().map { (it as kotlinx.serialization.json.JsonObject).toolName() }
        assertEquals(listOf("read", "write", "edit", "apply_patch", "glob", "grep", "bash", "web_fetch", "read_image"), names)
        val box = Toolbox(listOf(CodingTools(ws), LegacyWorkspaceTools(ws)))
        val old = box.run(ToolCall("c", function = FunctionCall("write_file", """{"path":"x.txt","content":"legacy"}""")))
        assertFalse(old.text, old.isError)
        assertEquals("legacy", File(ws.root, "x.txt").readText())
    }

    @Test fun presentChecksFilesExist() {
        val ws = Workspace(tmp.newFolder("r"))
        File(ws.root, "out").mkdirs(); File(ws.root, "out/short.mp4").writeBytes(ByteArray(10))
        val p = PresentTools(ws)
        val ok = p.run("present", """{"files":[{"path":"out/short.mp4","description":"The video"}]}""")
        assertFalse(ok.text, ok.isError)
        assertTrue(ok.text.contains("out/short.mp4 (10 bytes)"))
        assertTrue(p.run("present", """{"files":[{"path":"missing.mp4"}]}""").isError)
        assertTrue(p.isReadOnly("present", kotlinx.serialization.json.buildJsonObject { }))
    }

    @Test fun recordHtmlSavesUnderRendersAndReturnsAFrame() {
        val ws = Workspace(tmp.newFolder("rec"))
        File(ws.root, "anim.html").writeText("<canvas></canvas>")
        var asked: Triple<String, Int, Int>? = null
        val tools = RecordTools(ws, { html, out, secs, fps ->
            asked = Triple(html.name, secs, fps)
            val f = File(out.path + ".webm").apply { writeBytes(ByteArray(2048)) }
            RecordResult(f, "video/webm;codecs=vp9", 1080, 1920)
        }, { EncodedImage("image/jpeg", byteArrayOf(1, 2, 3)) })
        val r = tools.run("record_html", """{"file_path":"anim.html","seconds":99}""")
        assertFalse(r.text, r.isError)
        assertEquals(Triple("anim.html", 30, 30), asked) // seconds capped at 30
        assertTrue(r.text, r.text.contains("1080x1920, WebM") && r.text.contains("renders/anim-"))
        assertTrue(r.images!!.single().startsWith("data:image/jpeg;base64,"))
        assertTrue(tools.run("record_html", """{"file_path":"missing.html"}""").isError)
        val failing = RecordTools(ws, { _, _, _, _ -> RecordResult(null, null, 0, 0, "no <canvas> on the page") })
        assertTrue(failing.run("record_html", """{"file_path":"anim.html"}""").text.contains("no <canvas>"))
    }
}
