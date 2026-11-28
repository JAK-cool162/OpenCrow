package dev.opencrow.agent

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.channels.FileChannel

/**
 * The virtual screen's pixels, read straight from the file Xvfb keeps them in (`Xvfb -fbdir`).
 * The file is memory-mapped, so reading a frame is a memory copy: no screen polling, no VNC
 * protocol. Format: an XWD header, a colour map, then 32-bit pixels 0x00RRGGBB (little-endian).
 */
class XvfbFramebuffer(file: File) : AutoCloseable {
    val width: Int
    val height: Int
    private val raf = RandomAccessFile(file, "r")
    private val pixels: IntBuffer
    private val stride: Int

    init {
        val map = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
        map.order(ByteOrder.BIG_ENDIAN)
        val headerSize = map.getInt(0)
        width = map.getInt(16); height = map.getInt(20)
        val byteOrder = map.getInt(28)
        val bpp = map.getInt(44)
        val bytesPerLine = map.getInt(48)
        val colors = map.getInt(76)
        require(bpp == 32) { "unsupported screen depth ($bpp bits per pixel)" }
        stride = bytesPerLine / 4
        val offset = headerSize + colors * 12
        require(offset + bytesPerLine.toLong() * height <= raf.length()) { "framebuffer file is too short" }
        map.position(offset)
        pixels = map.slice().order(if (byteOrder == 0) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN).asIntBuffer()
    }

    /** Copies the current screen into [out] (size width*height) as opaque 0xAARRGGBB. */
    fun read(out: IntArray) {
        val src = pixels.duplicate()
        if (stride == width) {
            src.position(0); src.get(out, 0, width * height)
        } else {
            for (y in 0 until height) { src.position(y * stride); src.get(out, y * width, width) }
        }
        for (i in 0 until width * height) out[i] = out[i] or (0xff shl 24)
    }

    fun snapshot(): IntArray = IntArray(width * height).also { read(it) }

    override fun close() { runCatching { raf.close() } }
}
