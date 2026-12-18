package dev.opencrow.agent

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPInputStream

/**
 * Minimal .tar.gz extractor for a Linux root filesystem: regular files (with their exec bit),
 * directories, symlinks, hard links (copied), and long names from GNU ('L', 'K') and pax ('x')
 * headers. Refuses entries that would land outside [dest].
 */
object TarGz {
    fun extract(gz: InputStream, dest: File, onFile: (Int) -> Unit = {}): Int {
        val root = dest.canonicalFile.apply { mkdirs() }
        val input = GZIPInputStream(gz.buffered(), 64 * 1024)
        val header = ByteArray(512)
        var count = 0
        var longName: String? = null
        var longLink: String? = null
        val hardLinks = mutableListOf<Pair<File, String>>()
        while (true) {
            if (!readFully(input, header)) break
            if (header.all { it == 0.toByte() }) break
            val size = octal(header, 124, 12)
            val type = header[156].toInt().toChar()
            var name = longName ?: run {
                val prefix = str(header, 345, 155)
                val n = str(header, 0, 100)
                if (prefix.isNotEmpty()) "$prefix/$n" else n
            }
            val link = longLink ?: str(header, 157, 100)
            longName = null; longLink = null
            when (type) {
                'L' -> { longName = String(readBytes(input, size), Charsets.UTF_8).trimEnd('\u0000'); continue }
                'K' -> { longLink = String(readBytes(input, size), Charsets.UTF_8).trimEnd('\u0000'); continue }
                'x' -> {
                    val pax = parsePax(readBytes(input, size))
                    pax["path"]?.let { longName = it }
                    pax["linkpath"]?.let { longLink = it }
                    continue
                }
                'g' -> { skip(input, size); continue }
            }
            name = name.removePrefix("./").trimEnd('/')
            if (name.isEmpty() || name == ".") { skip(input, size); continue }
            val out = File(root, name).canonicalFileOrSelf()
            if (!out.path.startsWith(root.path)) throw IllegalStateException("archive entry escapes the target folder: $name")
            val mode = octal(header, 100, 8).toInt()
            when (type) {
                '5' -> out.mkdirs()
                '2' -> {
                    out.parentFile?.mkdirs()
                    if (out.exists() || Files.isSymbolicLink(out.toPath())) out.delete()
                    Files.createSymbolicLink(out.toPath(), File(link).toPath())
                }
                '1' -> hardLinks += out to link.removePrefix("./")
                '0', '\u0000', '7' -> {
                    out.parentFile?.mkdirs()
                    if (Files.isSymbolicLink(out.toPath())) out.delete()
                    out.outputStream().use { o -> copy(input, o, size) }
                    if (mode and 0b001001001 != 0) out.setExecutable(true, false)
                    padding(input, size)
                    count++; onFile(count)
                    continue
                }
                else -> Unit // devices, fifos: not needed in a rootfs used through proot
            }
            skip(input, size)
        }
        // Hard links after everything else exists: copy the target's bytes.
        for ((out, target) in hardLinks) {
            val src = File(root, target)
            if (src.isFile) { out.parentFile?.mkdirs(); src.copyTo(out, overwrite = true); if (src.canExecute()) out.setExecutable(true, false) }
        }
        return count
    }

    private fun File.canonicalFileOrSelf(): File = File(parentFile.canonicalFile, name)

    private fun parsePax(bytes: ByteArray): Map<String, String> {
        val text = String(bytes, Charsets.UTF_8)
        val out = mutableMapOf<String, String>()
        var i = 0
        while (i < text.length) {
            val sp = text.indexOf(' ', i); if (sp < 0) break
            val len = text.substring(i, sp).toIntOrNull() ?: break
            val rec = text.substring(sp + 1, (i + len).coerceAtMost(text.length)).trimEnd('\n')
            val eq = rec.indexOf('=')
            if (eq > 0) out[rec.substring(0, eq)] = rec.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun str(b: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && b[end] != 0.toByte()) end++
        return String(b, off, end - off, Charsets.UTF_8)
    }

    private fun octal(b: ByteArray, off: Int, len: Int): Long {
        val s = str(b, off, len).trim()
        return if (s.isEmpty()) 0 else s.toLong(8)
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var n = 0
        while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) return n > 0 && false; n += r }
        return true
    }

    private fun readBytes(input: InputStream, size: Long): ByteArray {
        val buf = ByteArray(size.toInt())
        readFully(input, buf)
        padding(input, size)
        return buf
    }

    private fun copy(input: InputStream, out: java.io.OutputStream, size: Long) {
        val buf = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
            val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw java.io.EOFException("archive ended early")
            out.write(buf, 0, r); left -= r
        }
    }

    private fun padding(input: InputStream, size: Long) {
        val pad = (512 - size % 512) % 512
        skipExactly(input, pad)
    }

    private fun skip(input: InputStream, size: Long) { skipExactly(input, size); padding(input, size) }

    private fun skipExactly(input: InputStream, n: Long) {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) { val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r < 0) return; left -= r }
    }
}
