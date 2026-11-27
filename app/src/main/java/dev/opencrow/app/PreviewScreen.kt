package dev.opencrow.app

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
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

/** Runs an HTML file from the project in a WebView, so games and pages work without a server. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewScreen(vm: MainViewModel) {
    val file = vm.previewFile ?: run { vm.screen = Screen.Chat; return }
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
                    loadUrl("file://${file.absolutePath}")
                    holder[0] = this
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        )
    }
}
