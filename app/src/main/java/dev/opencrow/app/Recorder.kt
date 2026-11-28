package dev.opencrow.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.opencrow.agent.EncodedImage
import dev.opencrow.agent.RecordResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.io.File
import kotlin.concurrent.thread

/** A recording the agent asked for; the app shows [RecordOverlay] until [result] completes. */
class RecordRequest(val html: File, val out: File, val seconds: Int, val fps: Int) {
    val result = CompletableDeferred<RecordResult>()
}

/**
 * Runs before the page's own scripts: every Web Audio graph that reaches the speakers is also
 * routed into a MediaStream the recorder can capture, and contexts are resumed without a touch.
 */
private const val AUDIO_HOOK = """<script>(function(){
  var AC = window.AudioContext || window.webkitAudioContext; if (!AC) return;
  window.__ocAudio = [];
  var connect = AudioNode.prototype.connect;
  AudioNode.prototype.connect = function(dest){
    var r = connect.apply(this, arguments);
    try {
      if (dest instanceof AudioDestinationNode) {
        var ctx = this.context;
        if (!ctx.__ocDest) { ctx.__ocDest = ctx.createMediaStreamDestination(); window.__ocAudio.push(ctx.__ocDest); }
        connect.call(this, ctx.__ocDest);
      }
    } catch (e) {}
    return r;
  };
  function Wrapped(o){ var c = o ? new AC(o) : new AC(); try { c.resume(); } catch (e) {} return c; }
  Wrapped.prototype = AC.prototype;
  window.AudioContext = Wrapped; window.webkitAudioContext = Wrapped;
})();</script>"""

/** The page's HTML with [AUDIO_HOOK] placed before any of its scripts. */
private fun withAudioHook(html: String): String {
    val head = Regex("(?i)<head[^>]*>").find(html)
    return when {
        head != null -> html.substring(0, head.range.last + 1) + AUDIO_HOOK + html.substring(head.range.last + 1)
        else -> AUDIO_HOOK + html
    }
}

/**
 * Records the page's largest <canvas> with MediaRecorder inside the WebView (hardware encoder),
 * preferring MP4/H.264 and falling back to WebM, and hands the bytes back as a data URL.
 */
private fun recordScript(seconds: Int, fps: Int) = """
(function(){
  function go(){
    var cs = Array.prototype.slice.call(document.querySelectorAll('canvas'))
      .sort(function(a,b){ return b.width*b.height - a.width*a.height; });
    if (!cs.length) { OpenCrowRec.fail('the page has no <canvas> to record'); return; }
    if (typeof MediaRecorder === 'undefined') { OpenCrowRec.fail('this WebView has no MediaRecorder'); return; }
    var c = cs[0], stream = c.captureStream($fps);
    var audio = (window.__ocAudio || []).reduce(function(all, d){ return all.concat(d.stream.getAudioTracks()); }, []);
    audio.forEach(function(t){ stream.addTrack(t); });
    var hasAudio = audio.length > 0;
    var types = hasAudio
      ? ['video/mp4;codecs=avc1,mp4a.40.2','video/mp4','video/webm;codecs=vp9,opus','video/webm;codecs=vp8,opus','video/webm']
      : ['video/mp4;codecs=avc1','video/mp4','video/webm;codecs=vp9','video/webm;codecs=vp8','video/webm'];
    var type = types.find(function(t){ return MediaRecorder.isTypeSupported(t); }) || '';
    var rec = new MediaRecorder(stream, type ? {mimeType: type, videoBitsPerSecond: 8000000} : {});
    var chunks = [];
    rec.ondataavailable = function(e){ if (e.data && e.data.size) chunks.push(e.data); };
    rec.onstop = function(){
      var mime = rec.mimeType || type || 'video/webm';
      var blob = new Blob(chunks, {type: mime});
      var fr = new FileReader();
      fr.onloadend = function(){ OpenCrowRec.done(mime, c.width, c.height, hasAudio, fr.result); };
      fr.readAsDataURL(blob);
    };
    rec.start(500);
    setTimeout(function(){ rec.stop(); }, ${seconds * 1000});
  }
  // One synthetic tap, for pages that start their sound on the first touch; then record.
  try {
    var t = document.querySelector('canvas') || document.body;
    ['pointerdown','mousedown','touchstart','pointerup','mouseup','click'].forEach(function(n){
      try { t.dispatchEvent(new Event(n, {bubbles: true})); } catch (e) {}
    });
  } catch (e) {}
  setTimeout(function(){ try { go(); } catch (e) { OpenCrowRec.fail(String(e)); } }, 400);
})();
""".trimIndent()

/** The WebView that plays and records [req]'s page (used on screen and in the background preview). */
@SuppressLint("SetJavaScriptEnabled")
fun recorderWebView(ctx: android.content.Context, req: RecordRequest, vm: MainViewModel): WebView = WebView(ctx).apply {
    keepScreenOn = true
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = true
    @Suppress("DEPRECATION")
    settings.allowFileAccessFromFileURLs = true
    settings.mediaPlaybackRequiresUserGesture = false
    webChromeClient = WebChromeClient()
    addJavascriptInterface(RecBridge(req, vm), "OpenCrowRec")
    webViewClient = object : WebViewClient() {
        var started = false
        override fun onPageFinished(view: WebView, url: String?) {
            if (started) return
            started = true
            // Give the page a moment to size its canvas and start animating.
            view.postDelayed({ view.evaluateJavascript(recordScript(req.seconds, req.fps), null) }, 1_000)
        }
    }
    val html = runCatching { req.html.readText() }.getOrDefault("")
    loadDataWithBaseURL("file://${req.html.parentFile?.absolutePath}/", withAudioHook(html), "text/html", "utf-8", null)
}

/**
 * Records while OpenCrow is in the background: a small floating preview in the corner (needs
 * "Display over other apps"). The page lays out at full screen size and is shown scaled down,
 * so it renders exactly as it would on screen; touches outside the preview go to other apps.
 * Returns a function that removes the preview.
 */
object BackgroundRecorder {
    fun show(ctx: android.content.Context, req: RecordRequest, vm: MainViewModel): () -> Unit {
        val wm = ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        val dm = ctx.resources.displayMetrics
        val fullW = minOf(dm.widthPixels, dm.heightPixels); val fullH = maxOf(dm.widthPixels, dm.heightPixels)
        val scale = 0.22f
        val web = recorderWebView(ctx, req, vm).apply {
            pivotX = 0f; pivotY = 0f; scaleX = scale; scaleY = scale
        }
        val frame = android.widget.FrameLayout(ctx).apply {
            clipChildren = true
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(web, android.widget.FrameLayout.LayoutParams(fullW, fullH))
        }
        val params = android.view.WindowManager.LayoutParams(
            (fullW * scale).toInt(), (fullH * scale).toInt(),
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            android.graphics.PixelFormat.OPAQUE,
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.END
            x = (16 * dm.density).toInt(); y = (96 * dm.density).toInt()
        }
        wm.addView(frame, params)
        return {
            runCatching { wm.removeView(frame) }
            runCatching { web.destroy() }
        }
    }
}

/** Full-screen recording window: the page plays for the requested seconds while it is recorded. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RecordOverlay(vm: MainViewModel, req: RecordRequest) {
    var elapsed by remember(req) { mutableIntStateOf(0) }
    var status by remember(req) { mutableStateOf("Loading the page…") }
    LaunchedEffect(req) {
        delay(1_200)
        status = "Recording"
        repeat(req.seconds) { delay(1_000); elapsed = it + 1 }
        status = "Saving the video…"
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFF25A5A)))
                Text(
                    "  $status · ${req.html.name} · $elapsed/${req.seconds}s",
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                )
            }
            Box(Modifier.weight(1f).aspectRatio(9f / 16f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(12.dp))) {
                AndroidView(
                    factory = { ctx -> recorderWebView(ctx, req, vm) },
                    onRelease = { it.destroy() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Text(
                "OpenCrow is recording this for the agent. Keep the app open.",
                Modifier.padding(16.dp), color = Color(0xFFADB2B8), fontSize = 12.sp,
            )
        }
    }
}

private class RecBridge(private val req: RecordRequest, private val vm: MainViewModel) {
    @JavascriptInterface
    fun done(mime: String, width: Int, height: Int, hasAudio: Boolean, dataUrl: String) {
        thread {
            val r = runCatching {
                val ext = if (mime.contains("mp4")) "mp4" else "webm"
                val f = File(req.out.path + "." + ext)
                f.parentFile?.mkdirs()
                f.writeBytes(Base64.decode(dataUrl.substringAfter(";base64,", dataUrl.substringAfter(",")), Base64.DEFAULT))
                RecordResult(f, mime, width, height, audio = hasAudio)
            }.getOrElse { RecordResult(null, null, 0, 0, "couldn't save the video: ${it.message}") }
            vm.finishRecording(req, r)
        }
    }

    @JavascriptInterface
    fun fail(reason: String) = vm.finishRecording(req, RecordResult(null, null, 0, 0, reason))
}

/** One frame from the middle of a video, shrunk for the model. */
fun videoFrameForModel(video: File, cacheDir: File): EncodedImage? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(video.path)
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1_000
        val bmp = r.getFrameAtTime(ms * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        val tmp = File(cacheDir, "frame.jpg")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        AndroidImageEncoder.encode(tmp)
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}
