package dev.opencrow.app

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

private data class Root(val label: String, val dir: File)

/** Browses the project folder and, with storage access, phone storage and USB drives. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(vm: MainViewModel) {
    val project = vm.workspaceDir ?: run { vm.screen = Screen.Chat; return }
    val roots = remember(vm.storageReady) {
        buildList {
            add(Root("Project", project))
            if (vm.storageReady) {
                add(Root("Phone", Environment.getExternalStorageDirectory()))
                File("/storage").listFiles().orEmpty()
                    .filter { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead() }
                    .forEach { add(Root("USB ${it.name}", it)) }
            }
        }
    }
    var root by remember { mutableStateOf(roots.first()) }
    var dir by remember { mutableStateOf(root.dir) }
    var open by remember { mutableStateOf<File?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    val sub = open?.name ?: dir.path.removePrefix(root.dir.path).ifEmpty { "/" }
                    Column {
                        Text(root.label, style = MaterialTheme.typography.titleMedium)
                        Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            open != null -> open = null
                            dir != root.dir -> dir = dir.parentFile ?: root.dir
                            else -> vm.screen = Screen.Chat
                        }
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (roots.size > 1 && open == null) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    roots.forEach { r -> FilterChip(r == root, { root = r; dir = r.dir }, label = { Text(r.label) }) }
                }
            }
            val f = open
            if (f != null) {
                val text = remember(f) {
                    when {
                        f.length() > 512_000 -> "(file is too large to preview: ${f.length() / 1024} KB)"
                        else -> runCatching { f.readText() }.getOrElse { "(cannot read: ${it.message})" }
                            .let { if (it.contains('\u0000')) "(binary file)" else it }
                    }
                }
                SelectionContainer {
                    Text(
                        text,
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                }
            } else {
                val entries = remember(dir, vm.messages.size) {
                    dir.listFiles().orEmpty().sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                }
                LazyColumn(contentPadding = PaddingValues(12.dp)) {
                    if (entries.isEmpty()) item {
                        Text(
                            if (dir.canRead()) "This folder is empty." else "Can't read this folder. Check storage permission in Settings.",
                            Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(entries) { e ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable { if (e.isDirectory) dir = e else if (e.name.endsWith(".html", true) || e.name.endsWith(".htm", true)) vm.openPreview(e.absolutePath) else open = e }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(32.dp)) { if (e.isDirectory) FolderGlyph(Ds.labelTertiary) else FileGlyph(Ds.labelTertiary) }
                            Text(e.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (e.isFile) Text(size(e.length()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun size(b: Long) = when {
    b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576.0)
    b >= 1024 -> "%.1f KB".format(b / 1024.0)
    else -> "$b B"
}
