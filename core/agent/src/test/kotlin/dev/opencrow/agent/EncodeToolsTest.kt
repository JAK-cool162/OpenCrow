package dev.opencrow.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EncodeToolsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun framesAreFoundInNaturalOrderAndPassedToTheEncoder() {
        val root = tmp.newFolder("proj")
        val dir = File(root, "renders/frames").apply { mkdirs() }
        listOf("f_10.png", "f_2.png", "f_1.png", "notes.txt", "other_1.png").forEach { File(dir, it).writeText("x") }
        var got: List<String> = emptyList(); var gotFps = 0; var gotAudio: File? = null; var gotOut: File? = null
        val tools = EncodeTools(Workspace(root), { frames, fps, audio, out ->
            got = frames.map { it.name }; gotFps = fps; gotAudio = audio; gotOut = out
            out.writeText("mp4"); EncodeResult(width = 64, height = 32, frames = frames.size, audio = audio != null, millis = 1500)
        })
        File(root, "renders/sound.wav").writeText("RIFF")
        val r = tools.run("encode_video", """{"frames":"/workspace/renders/frames/f_*.png","fps":24,"audio":"renders/sound.wav","out":"/workspace/renders/out.mp4"}""")
        assertTrue(r.text, !r.isError)
        assertEquals(listOf("f_1.png", "f_2.png", "f_10.png"), got)
        assertEquals(24, gotFps)
        assertEquals("sound.wav", gotAudio?.name)
        assertEquals(File(root, "renders/out.mp4").canonicalPath, gotOut?.canonicalPath)
        assertTrue(r.text, r.text.contains("3 frames") && r.text.contains("with sound"))
    }

    @Test fun aFolderMeansAllItsImages() {
        val root = tmp.newFolder("p2")
        val dir = File(root, "fr").apply { mkdirs() }
        listOf("a.jpg", "b.webp").forEach { File(dir, it).writeText("x") }
        val tools = EncodeTools(Workspace(root), { _, _, _, _ -> EncodeResult() })
        assertEquals(listOf("a.jpg", "b.webp"), tools.listFrames("fr").map { it.name })
    }

    @Test fun errorsAreReported() {
        val root = tmp.newFolder("p3")
        val tools = EncodeTools(Workspace(root), { _, _, _, _ -> EncodeResult(error = "boom") })
        assertTrue(tools.run("encode_video", """{"frames":"none/*.png","out":"a.mp4"}""").isError)
        File(root, "f").mkdirs(); File(root, "f/1.png").writeText("x")
        assertTrue(tools.run("encode_video", """{"frames":"f","out":"a.mov"}""").text.contains(".mp4"))
        assertTrue(tools.run("encode_video", """{"frames":"f","out":"a.mp4"}""").text.contains("boom"))
    }
}

class TalkModeRequestTest {
    @org.junit.Test fun talkChatsSendNoToolsField() {
        val body = RequestBody.build("deepseek-v4-flash", listOf(ChatMessage.user("hi")), kotlinx.serialization.json.JsonArray(emptyList()))
        org.junit.Assert.assertFalse(body, body.contains("\"tools\""))
        val withTools = RequestBody.build("deepseek-v4-flash", listOf(ChatMessage.user("hi")), Workspace.DEFINITIONS)
        org.junit.Assert.assertTrue(withTools.contains("\"tools\":["))
    }
}
