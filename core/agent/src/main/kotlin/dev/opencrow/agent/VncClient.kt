package dev.opencrow.agent

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A small VNC (RFB 3.8) client for the Linux environment's virtual screen. It runs over
 * localhost, so it asks only for Raw and CopyRect pixels (no compression to decode) plus
 * desktop-size changes, keeps the screen in [pixels] (0xAARRGGBB), and sends mouse and keys.
 */
class VncClient(private val host: String = "127.0.0.1", private val port: Int) {
    @Volatile var width = 0; private set
    @Volatile var height = 0; private set
    /** The framebuffer, row by row; replaced when the screen size changes. Read under [lock]. */
    @Volatile var pixels = IntArray(0); private set
    val lock = Any()
    /** Bumped after every update, so viewers can tell when to redraw. */
    @Volatile var version = 0L; private set
    @Volatile var connected = false; private set
    @Volatile var lastError: String? = null; private set

    private lateinit var socket: Socket
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    private var buttons = 0

    /** Connects and starts receiving updates. Throws on failure. */
    fun connect(timeoutMs: Int = 5_000) {
        // Not inside apply {}: there `port` would mean the socket's own (still 0) port.
        val address = InetSocketAddress(host, port)
        socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(address, timeoutMs)
        input = DataInputStream(socket.getInputStream().buffered(1 shl 16))
        output = DataOutputStream(socket.getOutputStream().buffered())
        // Version.
        val server = ByteArray(12).also { input.readFully(it) }.decodeToString()
        if (!server.startsWith("RFB ")) error("not a VNC server")
        output.write("RFB 003.008\n".toByteArray()); output.flush()
        // Security: "None".
        val n = input.readUnsignedByte()
        if (n == 0) error("server refused: " + reason())
        val types = ByteArray(n).also { input.readFully(it) }
        if (1.toByte() !in types) error("the VNC server needs a password")
        output.writeByte(1); output.flush()
        if (input.readInt() != 0) error("VNC security failed: " + reason())
        // Shared session, so the agent and the app can both be connected.
        output.writeByte(1); output.flush()
        width = input.readUnsignedShort(); height = input.readUnsignedShort()
        input.skipBytes(16) // server pixel format
        input.skipBytes(input.readInt()) // desktop name
        pixels = IntArray(width * height)
        // Ask for 32-bit true colour, little-endian, red at bit 16: bytes arrive as B,G,R,X.
        output.writeByte(0); output.write(ByteArray(3))
        output.writeByte(32); output.writeByte(24); output.writeByte(0); output.writeByte(1)
        output.writeShort(255); output.writeShort(255); output.writeShort(255)
        output.writeByte(16); output.writeByte(8); output.writeByte(0); output.write(ByteArray(3))
        // Encodings: Raw, CopyRect, DesktopSize.
        val encodings = intArrayOf(1, 0, -223)
        output.writeByte(2); output.writeByte(0); output.writeShort(encodings.size)
        encodings.forEach { output.writeInt(it) }
        requestUpdate(incremental = false)
        connected = true
        thread(isDaemon = true, name = "vnc-$port") { readLoop() }
    }

    private fun reason(): String = runCatching { ByteArray(input.readInt()).also { input.readFully(it) }.decodeToString() }.getOrDefault("?")

    @Synchronized
    private fun requestUpdate(incremental: Boolean) {
        output.writeByte(3); output.writeByte(if (incremental) 1 else 0)
        output.writeShort(0); output.writeShort(0); output.writeShort(width); output.writeShort(height)
        output.flush()
    }

    private fun readLoop() {
        var row = ByteArray(0)
        try {
            while (true) {
                when (val type = input.readUnsignedByte()) {
                    0 -> {
                        input.skipBytes(1)
                        repeat(input.readUnsignedShort()) {
                            val x = input.readUnsignedShort(); val y = input.readUnsignedShort()
                            val w = input.readUnsignedShort(); val h = input.readUnsignedShort()
                            when (input.readInt()) {
                                0 -> {
                                    if (row.size < w * 4) row = ByteArray(w * 4)
                                    for (j in 0 until h) {
                                        input.readFully(row, 0, w * 4)
                                        synchronized(lock) {
                                            val px = pixels; val base = (y + j) * width + x
                                            if (y + j < height) for (i in 0 until minOf(w, width - x)) {
                                                val o = i * 4
                                                px[base + i] = (0xff shl 24) or ((row[o + 2].toInt() and 0xff) shl 16) or ((row[o + 1].toInt() and 0xff) shl 8) or (row[o].toInt() and 0xff)
                                            }
                                        }
                                    }
                                }
                                1 -> {
                                    val sx = input.readUnsignedShort(); val sy = input.readUnsignedShort()
                                    synchronized(lock) {
                                        val px = pixels
                                        val copy = IntArray(w * h)
                                        for (j in 0 until h) System.arraycopy(px, (sy + j) * width + sx, copy, j * w, w)
                                        for (j in 0 until h) System.arraycopy(copy, j * w, px, (y + j) * width + x, w)
                                    }
                                }
                                -223 -> synchronized(lock) { width = w; height = h; pixels = IntArray(w * h) }
                                else -> error("unexpected encoding")
                            }
                        }
                        version++
                        requestUpdate(incremental = true)
                    }
                    1 -> { input.skipBytes(3); repeat(input.readUnsignedShort()) { input.skipBytes(6) } }
                    2 -> Unit // bell
                    3 -> { input.skipBytes(3); input.skipBytes(input.readInt()) } // clipboard text
                    else -> error("unknown message $type")
                }
            }
        } catch (e: Exception) {
            lastError = e.message
        } finally {
            connected = false
            runCatching { socket.close() }
        }
    }

    // ---------- input ----------

    @Synchronized
    fun pointer(x: Int, y: Int, buttonMask: Int) {
        if (!connected) return
        buttons = buttonMask
        output.writeByte(5); output.writeByte(buttonMask)
        output.writeShort(x.coerceIn(0, maxOf(0, width - 1))); output.writeShort(y.coerceIn(0, maxOf(0, height - 1)))
        output.flush()
    }

    @Synchronized
    fun key(keysym: Int, down: Boolean) {
        if (!connected) return
        output.writeByte(4); output.writeByte(if (down) 1 else 0); output.writeShort(0); output.writeInt(keysym)
        output.flush()
    }

    fun click(x: Int, y: Int, button: Int = 1, count: Int = 1) {
        val mask = 1 shl (button - 1)
        pointer(x, y, 0)
        repeat(count) { pointer(x, y, mask); Thread.sleep(30); pointer(x, y, 0); Thread.sleep(40) }
    }

    fun drag(x1: Int, y1: Int, x2: Int, y2: Int) {
        pointer(x1, y1, 0); pointer(x1, y1, 1)
        val steps = 12
        for (s in 1..steps) { pointer(x1 + (x2 - x1) * s / steps, y1 + (y2 - y1) * s / steps, 1); Thread.sleep(16) }
        pointer(x2, y2, 0)
    }

    /** Wheel: positive scrolls down. */
    fun scroll(x: Int, y: Int, amount: Int) {
        val mask = if (amount > 0) 16 else 8
        repeat(kotlin.math.abs(amount)) { pointer(x, y, mask); pointer(x, y, 0) }
    }

    fun type(text: String) {
        for (c in text) {
            val sym = when (c) { '\n' -> 0xff0d; '\t' -> 0xff09; else -> if (c.code <= 0xff) c.code else 0x01000000 + c.code }
            key(sym, true); key(sym, false)
        }
    }

    /** Presses keys in order (modifiers first) and releases them in reverse. */
    fun combo(keysyms: List<Int>) {
        keysyms.forEach { key(it, true) }
        keysyms.asReversed().forEach { key(it, false) }
    }

    /** A copy of the screen (0xAARRGGBB), with its size. */
    fun snapshot(): Triple<Int, Int, IntArray> = synchronized(lock) { Triple(width, height, pixels.copyOf()) }

    fun close() { connected = false; runCatching { socket.close() } }
}
