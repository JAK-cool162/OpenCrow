package dev.opencrow.app

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.opencrow.agent.Http
import java.io.File
import kotlin.concurrent.thread

/**
 * Runs an HTML file from the project in a WebView, so games and pages work without a server.
 * Downloads the page starts (links, blob: files such as recorded video, data: URLs) are saved
 * to the project's downloads/ folder, where the agent can find them, and to the phone's Downloads.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewScreen(vm: MainViewModel) {
    val file = vm.previewFile ?: run { vm.screen = Screen.Chat; return }
    val project = vm.workspaceDir ?: file.parentFile
    val holder = remember(file) { arrayOfNulls<WebView>(1) }
    Column(Modifier.fillMaxSize().background(Ds.bgBase).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = vm.previewReturn }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ds.labelPrimary) }
            Text(file.name, Modifier.weight(1f), fontSize = 16.sp, color = Ds.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { holder[0]?.reload() }) { Icon(Icons.Outlined.Refresh, "Reload", tint = Ds.labelPrimary) }
        }
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = true
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    webViewClient = WebViewClient()
                    webChromeClient = WebChromeClient()
                    val saver = DownloadSaver(ctx, project) { vm.refreshAfterDownload() }
                    addJavascriptInterface(saver, "OpenCrowDownloads")
                    setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                        val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                        when {
                            url.startsWith("blob:") -> evaluateJavascript(blobScript(url, name, mimeType), null)
                            url.startsWith("data:") -> saver.saveDataUrl(name, url)
                            else -> saver.saveUrl(name, mimeType, url)
                        }
                    }
                    loadUrl("file://${file.absolutePath}")
                    holder[0] = this
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        )
    }
}

/** Reads a blob: URL inside the page and hands its bytes to the app as a data URL. */
private fun blobScript(url: String, name: String, mime: String?) = """
    (function(){
      fetch(${js(url)}).then(function(r){ return r.blob(); }).then(function(b){
        var rd = new FileReader();
        rd.onloadend = function(){ OpenCrowDownloads.saveDataUrl(${js(name)}, rd.result); };
        rd.readAsDataURL(b);
      }).catch(function(e){ OpenCrowDownloads.failed(String(e)); });
    })();
""".trimIndent()

private fun js(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

private class DownloadSaver(private val ctx: Context, private val project: File, private val onSaved: () -> Unit) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    @JavascriptInterface
    fun saveDataUrl(name: String, dataUrl: String) {
        thread {
            runCatching {
                val mime = dataUrl.substringAfter("data:").substringBefore(';').ifBlank { "application/octet-stream" }
                val bytes = Base64.decode(dataUrl.substringAfter(";base64,", dataUrl.substringAfter(",")), Base64.DEFAULT)
                store(fixExtension(name, mime), mime) { it.write(bytes) }
            }.onFailure { report("Couldn't save $name: ${it.message}") }
        }
    }

    @JavascriptInterface
    fun failed(reason: String) = report("Download failed: $reason")

    fun saveUrl(name: String, mime: String?, url: String) {
        thread {
            runCatching {
                val tmp = File(ctx.cacheDir, "dl-${System.nanoTime()}")
                Http.download(url, tmp)
                store(name, mime ?: FileActions.mime(File(name))) { out -> tmp.inputStream().use { it.copyTo(out) } }
                tmp.delete()
            }.onFailure { report("Couldn't download $name: ${it.message}") }
        }
    }

    /** Writes to project/downloads/ (for the agent) and the phone's Downloads (for the user). */
    private fun store(name: String, mime: String, write: (java.io.OutputStream) -> Unit) {
        val dir = File(project, "downloads").apply { mkdirs() }
        var target = File(dir, name); var n = 1
        while (target.exists()) target = File(dir, "${File(name).nameWithoutExtension} (${n++}).${File(name).extension}")
        target.outputStream().use(write)
        val public = FileActions.saveToDownloads(ctx, target.name, mime) { out -> target.inputStream().use { it.copyTo(out) } }
        report(if (public != null) "Saved ${target.name} to Downloads and the project's downloads folder" else "Saved ${target.name} to the project's downloads folder")
        main.post(onSaved)
    }

    /** Pages often name recordings "video" with no extension; add one from the type. */
    private fun fixExtension(name: String, mime: String): String {
        if (name.contains('.') && !name.endsWith(".bin")) return name
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime.substringBefore(';'))
            ?: when { mime.contains("webm") -> "webm"; mime.contains("mp4") -> "mp4"; else -> "bin" }
        return name.substringBeforeLast(".bin") + "." + ext
    }

    private fun report(text: String) = main.post { FileActions.toast(ctx, text) }
}
