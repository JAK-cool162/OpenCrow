package dev.opencrow.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A file the agent handed over with `present`. */
data class Artifact(val file: File, val description: String?)

/** Opening, sharing and saving files with other apps. */
object FileActions {
    fun mime(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: when (f.extension.lowercase()) {
            "kt", "md", "log", "sh" -> "text/plain"
            else -> "application/octet-stream"
        }

    private fun uri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    fun open(ctx: Context, f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri(ctx, f), mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { ctx.startActivity(Intent.createChooser(i, "Open ${f.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast(ctx, "No app can open ${f.name}") }
    }

    fun share(ctx: Context, f: File) {
        val i = Intent(Intent.ACTION_SEND).setType(mime(f)).putExtra(Intent.EXTRA_STREAM, uri(ctx, f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { ctx.startActivity(Intent.createChooser(i, "Share ${f.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast(ctx, "Couldn't share: ${it.message}") }
    }

    /** Copies bytes into the phone's public Downloads folder. Returns the name it got, or null. */
    fun saveToDownloads(ctx: Context, name: String, mime: String, write: (java.io.OutputStream) -> Unit): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val item = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no Downloads folder")
            resolver.openOutputStream(item)!!.use(write)
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(item, values, null, null)
            name
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            var target = File(dir, name); var n = 1
            while (target.exists()) target = File(dir, "${File(name).nameWithoutExtension} (${n++}).${File(name).extension}")
            target.outputStream().use(write)
            target.name
        }
    }.getOrNull()

    fun saveFileToDownloads(ctx: Context, f: File) {
        val saved = saveToDownloads(ctx, f.name, mime(f)) { out -> f.inputStream().use { it.copyTo(out) } }
        toast(ctx, if (saved != null) "Saved $saved to Downloads" else "Couldn't save ${f.name}")
    }

    fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

    fun size(b: Long) = when {
        b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576.0)
        b >= 1024 -> "%.0f KB".format(b / 1024.0)
        else -> "$b B"
    }
}

/** Cards for presented files: image or video thumbnail, name, size, and Open / Share / Save. */
@Composable
fun ArtifactCards(vm: MainViewModel, items: List<Artifact>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { items.forEach { ArtifactCard(vm, it) } }
}

@Composable
private fun ArtifactCard(vm: MainViewModel, a: Artifact) {
    val ctx = LocalContext.current
    val f = a.file
    val ext = f.extension.lowercase()
    val isImage = ext in setOf("png", "jpg", "jpeg", "gif", "webp")
    val isVideo = ext in setOf("mp4", "webm", "mkv", "mov", "3gp")
    val isHtml = ext in setOf("html", "htm")
    var thumb by remember(f.path, f.lastModified()) { mutableStateOf<Bitmap?>(null) }
    if (isImage || isVideo) LaunchedEffect(f.path, f.lastModified()) {
        thumb = withContext(Dispatchers.IO) { runCatching { if (isVideo) videoFrame(f) else decodeSampled(f, 900) }.getOrNull() }
    }
    val exists = f.isFile
    Column(
        Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ds.layer1)
            .border(0.5.dp, Ds.borderL2, RoundedCornerShape(16.dp)),
    ) {
        thumb?.let { bmp ->
            Box(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).aspectRatio(bmp.width.toFloat() / bmp.height.coerceAtLeast(1), matchHeightConstraintsFirst = true)
                    .background(Color.Black).clickable { if (isHtml) vm.openPreview(f.path) else FileActions.open(ctx, f) },
                contentAlignment = Alignment.Center,
            ) {
                Image(bmp.asImageBitmap(), f.name, Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
                if (isVideo) Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                    PlayGlyph()
                }
            }
        }
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (thumb == null) Box(Modifier.padding(end = 12.dp)) { FileGlyph(Ds.labelTertiary, 22.dp) }
            Column(Modifier.weight(1f)) {
                Text(f.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Ds.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(if (exists) FileActions.size(f.length()) else "file no longer exists", a.description).joinToString(" · "),
                    fontSize = 12.sp, color = Ds.labelTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (exists) Row(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CardButton(if (isHtml) "Preview" else "Open", primary = true) { if (isHtml) vm.openPreview(f.path) else FileActions.open(ctx, f) }
            CardButton("Share") { FileActions.share(ctx, f) }
            CardButton("Save") { FileActions.saveFileToDownloads(ctx, f) }
        }
    }
}

@Composable
private fun CardButton(text: String, primary: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(if (primary) Ds.labelPrimary else Ds.layer3)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (primary) Ds.bgBase else Ds.labelPrimary,
    )
}

@Composable
private fun PlayGlyph() = androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
    val p = androidx.compose.ui.graphics.Path().apply {
        moveTo(size.width * 0.25f, size.height * 0.15f)
        lineTo(size.width * 0.9f, size.height * 0.5f)
        lineTo(size.width * 0.25f, size.height * 0.85f)
        close()
    }
    drawPath(p, Color.White)
}

private fun decodeSampled(f: File, maxSide: Int): Bitmap? {
    val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, b)
    var s = 1
    while (maxOf(b.outWidth, b.outHeight) / (s * 2) >= maxSide) s *= 2
    return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
}

private fun videoFrame(f: File): Bitmap? {
    val r = MediaMetadataRetriever()
    return try { r.setDataSource(f.path); r.getFrameAtTime(500_000) } finally { r.release() }
}
