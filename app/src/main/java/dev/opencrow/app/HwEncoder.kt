package dev.opencrow.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.opencrow.agent.EncodeResult
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Encodes image frames into an H.264 MP4 with the phone's hardware encoder (MediaCodec),
 * plus an optional sound track: WAV is encoded to AAC, AAC (m4a/aac/mp4) is copied as is.
 */
object HwEncoder {
    private const val TIMEOUT_US = 10_000L

    fun encode(frames: List<File>, fps: Int, audio: File?, out: File): EncodeResult {
        val first = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            .also { BitmapFactory.decodeFile(frames.first().path, it) }
        if (first.outWidth <= 0) return EncodeResult("can't read ${frames.first().name} as an image")
        // H.264 encoders want even sizes; most also cap at 4096 on a side.
        var w = first.outWidth and 1.inv()
        var h = first.outHeight and 1.inv()
        if (maxOf(w, h) > 4096) {
            val s = 4096.0 / maxOf(w, h)
            w = (w * s).toInt() and 1.inv(); h = (h * s).toInt() and 1.inv()
        }
        return encodeStream(w, h, frames.size, fps, audio, out) { pool, i -> pool.submit<Yuv> { toYuv(frames[i], w, h) } }
    }

    /**
     * Encodes [count] frames of [w] x [h] (even sizes). [submit] is called in frame order on the
     * calling thread, a few frames ahead of the encoder, and returns the frame's YUV (usually
     * converted on [pool]). Lets a GPU renderer feed the encoder without temporary files.
     */
    fun encodeStream(
        w: Int, h: Int, count: Int, fps: Int, audio: File?, out: File,
        submit: (pool: java.util.concurrent.ExecutorService, index: Int) -> java.util.concurrent.Future<Yuv>,
    ): EncodeResult {
        val started = System.currentTimeMillis()
        // Sound first: its samples are small and kept in memory until the muxer starts.
        val sound = try { audio?.let { readAudio(it) } } catch (e: Exception) { return EncodeResult("audio: ${e.message}") }

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, (w.toLong() * h * fps / 7).coerceIn(1_000_000, 40_000_000).toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply { configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
        } catch (e: Exception) {
            return EncodeResult("the hardware encoder refused ${w}x$h: ${e.message}")
        }
        out.delete()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrack = -1
        var audioTrack = -1
        var muxing = false
        val info = MediaCodec.BufferInfo()
        var written = 0
        // PNG decoding and colour conversion are the slow part: do them on several cores, a few
        // frames ahead of the encoder, and keep the encoder fed in order.
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(workers)
        val ahead = ArrayDeque<java.util.concurrent.Future<Yuv>>()
        var next = 0
        fun refill() {
            while (ahead.size < workers + 2 && next < count) ahead.addLast(submit(pool, next++))
        }

        fun drain(endOfStream: Boolean) {
            var waits = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US * 10 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return
                        if (++waits > 500) throw IllegalStateException("the encoder stopped responding")
                    }
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(codec.outputFormat)
                        if (sound != null) audioTrack = muxer.addTrack(sound.format)
                        muxer.start(); muxing = true
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxing) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        try {
            codec.start()
            refill()
            for (i in 0 until count) {
                val yuv = ahead.removeFirst().get()
                refill()
                var idx: Int
                while (true) {
                    idx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (idx >= 0) break
                    drain(false)
                }
                val image = codec.getInputImage(idx) ?: throw IllegalStateException("the encoder gave no input image")
                yuv.writeTo(image)
                codec.queueInputBuffer(idx, 0, w * h * 3 / 2, i * 1_000_000L / fps, 0)
                written++
                drain(false)
            }
            var idx: Int
            while (true) {
                idx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (idx >= 0) break
                drain(false)
            }
            codec.queueInputBuffer(idx, 0, 0, written * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            if (!muxing) return EncodeResult("the encoder produced no output")
            // Sound: cut at the video's end.
            val videoEndUs = written * 1_000_000L / fps
            sound?.samples?.forEach { s ->
                if (s.info.presentationTimeUs <= videoEndUs) muxer.writeSampleData(audioTrack, s.data, s.info)
            }
            return EncodeResult(width = w, height = h, frames = written, audio = sound != null, millis = System.currentTimeMillis() - started)
        } catch (e: Exception) {
            val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
            return EncodeResult(cause.message ?: cause.toString())
        } finally {
            pool.shutdownNow()
            runCatching { codec.stop() }; codec.release()
            runCatching { if (muxing) muxer.stop() }; runCatching { muxer.release() }
        }
    }

    /** One frame as planar YUV 4:2:0 (BT.601, limited range). */
    class Yuv(val w: Int, val h: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray) {
        /** Copies into the encoder's input image, whatever its plane strides. */
        fun writeTo(image: android.media.Image) {
            val (yP, uP, vP) = image.planes
            val cw = w / 2; val ch = h / 2
            copyPlane(yP, y, w, h)
            copyPlane(uP, u, cw, ch)
            copyPlane(vP, v, cw, ch)
        }

        private fun copyPlane(p: android.media.Image.Plane, src: ByteArray, pw: Int, ph: Int) {
            val buf = p.buffer; val row = p.rowStride; val pix = p.pixelStride
            if (pix == 1) {
                for (j in 0 until ph) { buf.position(j * row); buf.put(src, j * pw, pw) }
            } else {
                for (j in 0 until ph) { val o = j * row; val s = j * pw; for (i in 0 until pw) buf.put(o + i * pix, src[s + i]) }
            }
        }
    }

    /** RGBA bytes as glReadPixels returns them (rows bottom-up) to YUV. Runs on a worker. */
    fun rgbaToYuv(rgba: ByteArray, w: Int, h: Int): Yuv {
        val y = ByteArray(w * h)
        val cw = w / 2; val ch = h / 2
        val u = ByteArray(cw * ch); val v = ByteArray(cw * ch)
        for (j in 0 until h) {
            val src = (h - 1 - j) * w * 4; val dst = j * w
            for (i in 0 until w) {
                val o = src + i * 4
                val r = rgba[o].toInt() and 0xff; val g = rgba[o + 1].toInt() and 0xff; val b = rgba[o + 2].toInt() and 0xff
                y[dst + i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
            }
        }
        for (j in 0 until ch) {
            val r0 = (h - 1 - 2 * j) * w * 4; val r1 = (h - 2 - 2 * j) * w * 4
            for (i in 0 until cw) {
                val a = r0 + i * 8; val b2 = r1 + i * 8
                val r = ((rgba[a].toInt() and 0xff) + (rgba[a + 4].toInt() and 0xff) + (rgba[b2].toInt() and 0xff) + (rgba[b2 + 4].toInt() and 0xff)) shr 2
                val g = ((rgba[a + 1].toInt() and 0xff) + (rgba[a + 5].toInt() and 0xff) + (rgba[b2 + 1].toInt() and 0xff) + (rgba[b2 + 5].toInt() and 0xff)) shr 2
                val b = ((rgba[a + 2].toInt() and 0xff) + (rgba[a + 6].toInt() and 0xff) + (rgba[b2 + 2].toInt() and 0xff) + (rgba[b2 + 6].toInt() and 0xff)) shr 2
                u[j * cw + i] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                v[j * cw + i] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
            }
        }
        return Yuv(w, h, y, u, v)
    }

    /** Decodes a frame (scaled to w x h, transparency on black) and converts it to YUV. Runs on a worker. */
    private fun toYuv(f: File, w: Int, h: Int): Yuv {
        val bmp = BitmapFactory.decodeFile(f.path) ?: throw IllegalStateException("can't read frame ${f.name}")
        val argb = IntArray(w * h)
        if (bmp.width == w && bmp.height == h && !bmp.hasAlpha()) {
            bmp.getPixels(argb, 0, w, 0, 0, w, h)
        } else {
            val c = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(c).apply {
                drawColor(Color.BLACK)
                if (bmp.width == w && bmp.height == h) drawBitmap(bmp, 0f, 0f, null)
                else drawBitmap(bmp, null, android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            }
            c.getPixels(argb, 0, w, 0, 0, w, h); c.recycle()
        }
        bmp.recycle()
        val y = ByteArray(w * h)
        for (k in 0 until w * h) {
            val c = argb[k]
            y[k] = (((66 * ((c shr 16) and 0xff) + 129 * ((c shr 8) and 0xff) + 25 * (c and 0xff) + 128) shr 8) + 16).toByte()
        }
        val cw = w / 2; val ch = h / 2
        val u = ByteArray(cw * ch); val v = ByteArray(cw * ch)
        for (j in 0 until ch) {
            val r0 = j * 2 * w; val r1 = r0 + w
            for (i in 0 until cw) {
                // Average the 2x2 block for smoother colour edges.
                val a0 = argb[r0 + 2 * i]; val a1 = argb[r0 + 2 * i + 1]; val a2 = argb[r1 + 2 * i]; val a3 = argb[r1 + 2 * i + 1]
                val r = (((a0 shr 16) and 0xff) + ((a1 shr 16) and 0xff) + ((a2 shr 16) and 0xff) + ((a3 shr 16) and 0xff)) shr 2
                val g = (((a0 shr 8) and 0xff) + ((a1 shr 8) and 0xff) + ((a2 shr 8) and 0xff) + ((a3 shr 8) and 0xff)) shr 2
                val b = ((a0 and 0xff) + (a1 and 0xff) + (a2 and 0xff) + (a3 and 0xff)) shr 2
                u[j * cw + i] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                v[j * cw + i] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
            }
        }
        return Yuv(w, h, y, u, v)
    }

    private class Sample(val data: ByteBuffer, val info: MediaCodec.BufferInfo)
    private class Sound(val format: MediaFormat, val samples: List<Sample>)

    private fun readAudio(f: File): Sound = when (f.extension.lowercase()) {
        "wav" -> encodeWav(f)
        else -> copyAac(f)
    }

    /** AAC from an m4a/aac/mp4 file, copied without re-encoding. */
    private fun copyAac(f: File): Sound {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.path)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC }
                ?: throw IllegalArgumentException("${f.name} has no AAC track; convert it to WAV first (ffmpeg -i in out.wav)")
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val samples = mutableListOf<Sample>()
            val buf = ByteBuffer.allocate(256 * 1024)
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                buf.position(0); buf.limit(n)
                val copy = ByteBuffer.allocate(n).apply { put(buf); flip() }
                samples += Sample(copy, MediaCodec.BufferInfo().apply { set(0, n, ex.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME) })
                ex.advance()
            }
            return Sound(format, samples)
        } finally {
            ex.release()
        }
    }

    /** 16-bit PCM WAV, encoded to AAC with the phone's audio encoder. */
    private fun encodeWav(f: File): Sound {
        val raf = RandomAccessFile(f, "r")
        try {
            val header = ByteArray(12).also { raf.readFully(it) }
            if (String(header, 0, 4) != "RIFF" || String(header, 8, 4) != "WAVE") throw IllegalArgumentException("${f.name} isn't a WAV file")
            var channels = 0; var rate = 0; var bits = 0; var fmtTag = 0
            var dataStart = -1L; var dataLen = 0L
            while (raf.filePointer + 8 <= raf.length()) {
                val ch = ByteArray(8).also { raf.readFully(it) }
                val id = String(ch, 0, 4)
                val len = ByteBuffer.wrap(ch, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                if (id == "fmt ") {
                    val fmt = ByteArray(len.toInt()).also { raf.readFully(it) }
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    fmtTag = bb.getShort(0).toInt() and 0xffff
                    channels = bb.getShort(2).toInt(); rate = bb.getInt(4); bits = bb.getShort(14).toInt()
                    if (len % 2 == 1L) raf.skipBytes(1)
                } else if (id == "data") {
                    dataStart = raf.filePointer; dataLen = minOf(len, raf.length() - dataStart); break
                } else raf.seek(raf.filePointer + len + (len and 1))
            }
            // 0xFFFE is WAVE_FORMAT_EXTENSIBLE, which ffmpeg writes for some layouts.
            if ((fmtTag != 1 && fmtTag != 0xFFFE) || bits != 16) throw IllegalArgumentException("${f.name} must be 16-bit PCM WAV (ffmpeg -i in -c:a pcm_s16le out.wav)")
            if (channels !in 1..2) throw IllegalArgumentException("${f.name} has $channels channels; use mono or stereo")
            if (dataStart < 0) throw IllegalArgumentException("${f.name} has no audio data")

            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000 * channels / 2 + 64_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val samples = mutableListOf<Sample>()
            var outFormat: MediaFormat? = null
            val info = MediaCodec.BufferInfo()
            val bytesPerFrame = 2 * channels
            var readBytes = 0L
            var inputDone = false
            raf.seek(dataStart)
            try {
                while (true) {
                    if (!inputDone) {
                        val idx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (idx >= 0) {
                            val buf = codec.getInputBuffer(idx)!!
                            buf.clear()
                            val want = (minOf(buf.capacity().toLong(), dataLen - readBytes) / bytesPerFrame * bytesPerFrame).toInt()
                            val pts = readBytes / bytesPerFrame * 1_000_000L / rate
                            if (want <= 0) {
                                codec.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                            } else {
                                val chunk = ByteArray(want).also { raf.readFully(it) }
                                buf.put(chunk); readBytes += want
                                codec.queueInputBuffer(idx, 0, want, pts, 0)
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outFormat = codec.outputFormat
                        o >= 0 -> {
                            val buf = codec.getOutputBuffer(o)!!
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                                buf.position(info.offset); buf.limit(info.offset + info.size)
                                val copy = ByteBuffer.allocate(info.size).apply { put(buf); flip() }
                                samples += Sample(copy, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }; codec.release()
            }
            return Sound(outFormat ?: throw IllegalStateException("the AAC encoder produced no output"), samples)
        } finally {
            raf.close()
        }
    }
}
