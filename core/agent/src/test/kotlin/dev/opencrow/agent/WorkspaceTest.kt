package dev.opencrow.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ws() = Workspace(tmp.newFolder("ws"))

    @Test fun refusesPathsOutsideWorkspace() {
        val w = ws()
        val r = w.run("read_file", """{"path":"../../etc/passwd"}""")
        assertTrue(r.isError)
        assertTrue(r.text.contains("outside the project"))
        assertTrue(w.run("write_file", """{"path":"/tmp/evil","content":"x"}""").isError)
    }

    @Test fun writeReadEdit() {
        val w = ws()
        assertFalse(w.run("write_file", """{"path":"src/a.kt","content":"val x = 1\nval y = 2\n"}""").isError)
        assertTrue(w.run("read_file", """{"path":"src/a.kt"}""").text.startsWith("1\tval x = 1"))
        assertFalse(w.run("edit_file", """{"path":"src/a.kt","old_string":"val y = 2","new_string":"val y = 3"}""").isError)
        assertEquals("val x = 1\nval y = 3\n", File(w.root, "src/a.kt").readText())
    }

    @Test fun editRejectsAmbiguousMatch() {
        val w = ws()
        w.run("write_file", """{"path":"a","content":"x x"}""")
        val r = w.run("edit_file", """{"path":"a","old_string":"x","new_string":"y"}""")
        assertTrue(r.isError)
        assertTrue(r.text.contains("2 times"))
        assertFalse(w.run("edit_file", """{"path":"a","old_string":"x","new_string":"y","replace_all":true}""").isError)
        assertEquals("y y", File(w.root, "a").readText())
    }

    @Test fun listAndSearch() {
        val w = ws()
        w.run("write_file", """{"path":"b.txt","content":"needle here\nnothing"}""")
        w.run("write_file", """{"path":"d/c.txt","content":"another needle"}""")
        assertEquals("b.txt  (19 B)\nd/", w.run("list_dir", "{}").text)
        assertEquals("b.txt:1: needle here\nd/c.txt:1: another needle", w.run("search", """{"pattern":"needle"}""").text)
    }

    @Test fun shellRunsInWorkspace() {
        val w = ws()
        val r = w.run("run_shell", """{"command":"echo hi > f.txt && cat f.txt"}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text.startsWith("hi"))
        assertTrue(r.text.endsWith("[exit code: 0]"))
        assertTrue(w.run("run_shell", """{"command":"exit 3"}""").isError)
    }

    @Test fun badJsonIsAnErrorNotACrash() {
        assertTrue(ws().run("read_file", "{not json").isError)
    }

    @Test fun toolDefinitionsAreValidAndStable() {
        assertEquals(6, Workspace.DEFINITIONS.size)
        assertEquals(Workspace.DEFINITIONS.toString(), Workspace.DEFINITIONS.toString())
    }

    @Test fun extraRootsAllowStorageWhenEnabled() {
        val storage = tmp.newFolder("storage")
        File(storage, "usb").mkdirs()
        File(storage, "usb/notes.txt").writeText("from the flash drive")
        var enabled = false
        val w = Workspace(tmp.newFolder("proj"), extraRoots = { if (enabled) listOf(storage) else emptyList() })
        val path = File(storage, "usb/notes.txt").path
        assertTrue(w.run("read_file", """{"path":"$path"}""").isError)
        enabled = true
        assertTrue(w.run("read_file", """{"path":"$path"}""").text.contains("from the flash drive"))
        assertFalse(w.isInsideProject(path))
        assertTrue(w.isInsideProject("src/a.kt"))
        assertTrue(w.run("read_file", """{"path":"${tmp.root.path}/elsewhere"}""").isError)
    }
}
