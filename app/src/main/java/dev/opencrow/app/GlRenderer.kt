package dev.opencrow.app

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import dev.opencrow.agent.EncodeResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Renders a fragment shader off-screen on the phone's GPU (EGL pbuffer + framebuffer), frame by
 * frame with a fixed clock, so it runs as fast as the GPU allows and needs no window: OpenCrow
 * can be in the background. Frames go straight into the hardware encoder, or out as PNGs.
 *
 * Uniforms can be driven per frame from a JSON file: a single object (same for every frame), an
 * object {"frames": [ {...}, {...} ]}, a JSON array of objects, or JSON Lines (one object per
 * line). Numbers set float/int uniforms, arrays set vectors, matrices or uniform arrays.
 */
object GlRenderer {
    class Job(
        val source: String, val w: Int, val h: Int, val frames: Int, val fps: Int,
        val uniforms: List<JsonObject>, val audio: File?, val out: File?, val framesDir: File?,
    )

    /** Parses a uniforms file into one object per frame (a single object applies to all frames). */
    fun readUniforms(f: File): List<JsonObject> {
        val text = f.readText().trim()
        if (text.isEmpty()) return emptyList()
        val whole = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        return when {
            whole is JsonArray -> whole.map { it.jsonObject }
            whole is JsonObject && whole["frames"] is JsonArray -> (whole["frames"] as JsonArray).map { it.jsonObject }
            whole is JsonObject -> listOf(whole)
            else -> text.lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
        }
    }

    fun run(job: Job): EncodeResult {
        val started = System.currentTimeMillis()
        val gl = try { Gl(job.w, job.h) } catch (e: Exception) { return EncodeResult("GPU setup failed: ${e.message}") }
        try {
            val program = gl.program(fragmentSource(job.source))
            val uniforms = activeUniforms(program)
            val buf = ByteBuffer.allocateDirect(job.w * job.h * 4).order(ByteOrder.nativeOrder())
            fun draw(i: Int): ByteArray {
                GLES30.glUseProgram(program)
                val t = i.toFloat() / job.fps
                uniforms.set("iTime", t); uniforms.set("u_time", t)
                uniforms.set("iTimeDelta", 1f / job.fps); uniforms.set("iFrame", i)
                uniforms.set("iResolution", floatArrayOf(job.w.toFloat(), job.h.toFloat(), 1f))
                uniforms.set("u_resolution", floatArrayOf(job.w.toFloat(), job.h.toFloat()))
                uniforms.set("iMouse", floatArrayOf(0f, 0f, 0f, 0f))
                if (job.uniforms.isNotEmpty()) job.uniforms[minOf(i, job.uniforms.size - 1)].forEach { (k, v) -> uniforms.setJson(k, v) }
                GLES30.glViewport(0, 0, job.w, job.h)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
                buf.clear()
                GLES30.glReadPixels(0, 0, job.w, job.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
                gl.check("drawing frame $i")
                return ByteArray(job.w * job.h * 4).also { buf.get(it) }
            }

            if (job.framesDir != null) {
                job.framesDir.mkdirs()
                val pool = java.util.concurrent.Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
                try {
                    val pending = ArrayDeque<java.util.concurrent.Future<*>>()
                    for (i in 0 until job.frames) {
                        val rgba = draw(i)
                        pending.addLast(pool.submit { writePng(rgba, job.w, job.h, File(job.framesDir, "frame_%05d.png".format(i))) })
                        while (pending.size > 8) pending.removeFirst().get()
                    }
                    pending.forEach { it.get() }
                } finally { pool.shutdownNow() }
                return EncodeResult(width = job.w, height = job.h, frames = job.frames, millis = System.currentTimeMillis() - started)
            }
            // Straight into the encoder: GPU draws on this thread, colour conversion on workers.
            val r = HwEncoder.encodeStream(job.w, job.h, job.frames, job.fps, job.audio, job.out!!) { pool, i ->
                val rgba = draw(i)
                pool.submit<HwEncoder.Yuv> { HwEncoder.rgbaToYuv(rgba, job.w, job.h) }
            }
            return if (r.error != null) r else EncodeResult(width = r.width, height = r.height, frames = r.frames, audio = r.audio, millis = System.currentTimeMillis() - started)
        } catch (e: Exception) {
            val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
            return EncodeResult(cause.message ?: cause.toString())
        } finally {
            gl.release()
        }
    }

    private fun writePng(rgba: ByteArray, w: Int, h: Int, f: File) {
        // glReadPixels rows are bottom-up; flip while copying.
        val flipped = ByteArray(rgba.size)
        val row = w * 4
        for (j in 0 until h) System.arraycopy(rgba, (h - 1 - j) * row, flipped, j * row, row)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(flipped))
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    /** GLSL ES 3.00; a Shadertoy-style mainImage() gets the usual uniforms and a main(). */
    fun fragmentSource(src: String): String {
        if (!Regex("void\\s+mainImage\\s*\\(").containsMatchIn(src)) return src
        return "#version 300 es\nprecision highp float;\nprecision highp int;\nuniform vec3 iResolution;\nuniform float iTime;\nuniform float iTimeDelta;\nuniform int iFrame;\nuniform vec4 iMouse;\nout vec4 ocFragColor;\n" +
            src.replace(Regex("^\\s*#version[^\\n]*\\n"), "") +
            "\nvoid main(){ vec4 c = vec4(0.0); mainImage(c, gl_FragCoord.xy); ocFragColor = vec4(c.rgb, 1.0); }\n"
    }

    // ---------- uniforms ----------

    private class Uniform(val location: Int, val type: Int, val size: Int)

    private class Uniforms(val map: Map<String, Uniform>) {
        fun set(name: String, v: Float) { val u = map[name] ?: return; if (u.type == GLES30.GL_INT) GLES30.glUniform1i(u.location, v.toInt()) else GLES30.glUniform1f(u.location, v) }
        fun set(name: String, v: Int) { val u = map[name] ?: return; if (u.type == GLES30.GL_FLOAT) GLES30.glUniform1f(u.location, v.toFloat()) else GLES30.glUniform1i(u.location, v) }
        fun set(name: String, v: FloatArray) { val u = map[name] ?: return; setFloats(u, v) }

        fun setJson(name: String, v: JsonElement) {
            val u = map[name] ?: return
            val numbers = flatten(v)
            when (u.type) {
                GLES30.GL_INT, GLES30.GL_BOOL, GLES30.GL_INT_VEC2, GLES30.GL_INT_VEC3, GLES30.GL_INT_VEC4 -> {
                    val n = components(u.type)
                    val ints = IntArray(n * u.size) { numbers.getOrElse(it) { 0f }.toInt() }
                    when (n) {
                        1 -> GLES30.glUniform1iv(u.location, u.size, ints, 0)
                        2 -> GLES30.glUniform2iv(u.location, u.size, ints, 0)
                        3 -> GLES30.glUniform3iv(u.location, u.size, ints, 0)
                        else -> GLES30.glUniform4iv(u.location, u.size, ints, 0)
                    }
                }
                else -> setFloats(u, numbers)
            }
        }

        private fun setFloats(u: Uniform, v: FloatArray) {
            val n = components(u.type)
            val a = FloatArray(n * u.size) { v.getOrElse(it) { 0f } }
            when (u.type) {
                GLES30.GL_FLOAT -> GLES30.glUniform1fv(u.location, u.size, a, 0)
                GLES30.GL_FLOAT_VEC2 -> GLES30.glUniform2fv(u.location, u.size, a, 0)
                GLES30.GL_FLOAT_VEC3 -> GLES30.glUniform3fv(u.location, u.size, a, 0)
                GLES30.GL_FLOAT_VEC4 -> GLES30.glUniform4fv(u.location, u.size, a, 0)
                GLES30.GL_FLOAT_MAT2 -> GLES30.glUniformMatrix2fv(u.location, u.size, false, a, 0)
                GLES30.GL_FLOAT_MAT3 -> GLES30.glUniformMatrix3fv(u.location, u.size, false, a, 0)
                GLES30.GL_FLOAT_MAT4 -> GLES30.glUniformMatrix4fv(u.location, u.size, false, a, 0)
                GLES30.GL_INT, GLES30.GL_BOOL -> GLES30.glUniform1i(u.location, a[0].toInt())
            }
        }

        private fun components(type: Int) = when (type) {
            GLES30.GL_FLOAT_VEC2, GLES30.GL_INT_VEC2 -> 2
            GLES30.GL_FLOAT_VEC3, GLES30.GL_INT_VEC3 -> 3
            GLES30.GL_FLOAT_VEC4, GLES30.GL_INT_VEC4, GLES30.GL_FLOAT_MAT2 -> 4
            GLES30.GL_FLOAT_MAT3 -> 9
            GLES30.GL_FLOAT_MAT4 -> 16
            else -> 1
        }

        private fun flatten(v: JsonElement): FloatArray {
            val out = ArrayList<Float>()
            fun walk(e: JsonElement) {
                when (e) {
                    is JsonArray -> e.forEach(::walk)
                    is JsonPrimitive -> out += (e.doubleOrNull ?: if (e.content == "true") 1.0 else 0.0).toFloat()
                    else -> Unit
                }
            }
            walk(v)
            return out.toFloatArray()
        }
    }

    private fun activeUniforms(program: Int): Uniforms {
        val count = IntArray(1).also { GLES30.glGetProgramiv(program, GLES30.GL_ACTIVE_UNIFORMS, it, 0) }[0]
        val map = HashMap<String, Uniform>()
        val size = IntArray(1); val type = IntArray(1)
        for (i in 0 until count) {
            val name = GLES30.glGetActiveUniform(program, i, size, 0, type, 0)
            val base = name.removeSuffix("[0]")
            map[base] = Uniform(GLES30.glGetUniformLocation(program, name), type[0], size[0])
        }
        return Uniforms(map)
    }

    // ---------- EGL ----------

    private class Gl(val w: Int, val h: Int) {
        val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val context: EGLContext
        val surface: EGLSurface
        private val fbo = IntArray(1)
        private val rbo = IntArray(1)
        private val vao = IntArray(1)

        init {
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) error("eglInitialize failed")
            val configs = arrayOfNulls<EGLConfig>(1); val num = IntArray(1)
            EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
            ), 0, configs, 0, 1, num, 0)
            val config = configs[0] ?: error("no OpenGL ES 3 config on this GPU")
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) error("eglCreateContext failed")
            surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) error("eglMakeCurrent failed")
            // Draw into a framebuffer of the full size; the pbuffer only holds the context.
            GLES30.glGenFramebuffers(1, fbo, 0); GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glGenRenderbuffers(1, rbo, 0); GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, rbo[0])
            GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, w, h)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, rbo[0])
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) error("${w}x$h is too big for this GPU")
            GLES30.glGenVertexArrays(1, vao, 0); GLES30.glBindVertexArray(vao[0])
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        }

        fun program(fragment: String): Int {
            fun shader(type: Int, src: String): Int {
                val s = GLES30.glCreateShader(type)
                GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
                val ok = IntArray(1).also { GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, it, 0) }[0]
                if (ok == 0) error("shader error: " + GLES30.glGetShaderInfoLog(s).trim())
                return s
            }
            val p = GLES30.glCreateProgram()
            GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, VERTEX))
            GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fragment))
            GLES30.glLinkProgram(p)
            val ok = IntArray(1).also { GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, it, 0) }[0]
            if (ok == 0) error("shader link error: " + GLES30.glGetProgramInfoLog(p).trim())
            return p
        }

        fun check(what: String) {
            val e = GLES30.glGetError()
            if (e != GLES30.GL_NO_ERROR) error("GPU error 0x${Integer.toHexString(e)} while $what")
        }

        fun release() {
            runCatching {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
        }

        companion object {
            /** One triangle covering the screen, no vertex buffers. */
            const val VERTEX = "#version 300 es\nvoid main(){ vec2 v = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)); gl_Position = vec4(v * 2.0 - 1.0, 0.0, 1.0); }"
        }
    }
}
