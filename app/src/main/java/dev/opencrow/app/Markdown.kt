package dev.opencrow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** DSH assistant body: 16sp with 24sp line height (14px/24px on desktop, scaled for phones). */
private val Body = androidx.compose.ui.text.TextStyle(fontSize = 16.sp, lineHeight = 26.sp)

/** Markdown blocks the renderer understands. Anything else is shown as a paragraph. */
private sealed interface Block {
    data class Heading(val level: Int, val text: String) : Block
    data class Paragraph(val text: String) : Block
    data class Bullet(val text: String, val indent: Int) : Block
    data class Numbered(val number: String, val text: String, val indent: Int) : Block
    data class Quote(val text: String) : Block
    data class Code(val language: String, val code: String) : Block
    data class Table(val rows: List<List<String>>) : Block
    data object Rule : Block
}

private val BULLET = Regex("^(\\s*)[-*+]\\s+(.*)$")
private val NUMBERED = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
private val HEADING = Regex("^(#{1,6})\\s+(.*)$")

private fun parse(md: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = md.replace("\r\n", "\n").split('\n')
    var i = 0
    val para = StringBuilder()
    fun flush() {
        if (para.isNotBlank()) out += Block.Paragraph(para.toString().trim())
        para.clear()
    }
    while (i < lines.size) {
        val line = lines[i]
        val t = line.trim()
        when {
            t.startsWith("```") -> {
                flush()
                val lang = t.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    code.append(lines[i]).append('\n'); i++
                }
                out += Block.Code(lang, code.toString().trimEnd('\n'))
            }
            t.isEmpty() -> flush()
            t == "---" || t == "***" || t == "___" -> { flush(); out += Block.Rule }
            HEADING.matches(t) -> { flush(); val m = HEADING.find(t)!!; out += Block.Heading(m.groupValues[1].length, m.groupValues[2]) }
            t.startsWith(">") -> { flush(); out += Block.Quote(t.removePrefix(">").trim()) }
            t.startsWith("|") && t.count { it == '|' } >= 2 -> {
                flush()
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                    if (!cells.all { it.matches(Regex(":?-{2,}:?")) }) rows += cells
                    i++
                }
                out += Block.Table(rows)
                continue
            }
            BULLET.matches(line) -> { flush(); val m = BULLET.find(line)!!; out += Block.Bullet(m.groupValues[2], m.groupValues[1].length / 2) }
            NUMBERED.matches(line) -> { flush(); val m = NUMBERED.find(line)!!; out += Block.Numbered(m.groupValues[2], m.groupValues[3], m.groupValues[1].length / 2) }
            else -> { if (para.isNotEmpty()) para.append(' '); para.append(t) }
        }
        i++
    }
    flush()
    return out
}

private val INLINE = Regex("(`[^`]+`)|(\\*\\*[^*]+\\*\\*)|(__[^_]+__)|(\\*[^*\\s][^*]*\\*)|(\\[[^\\]]+\\]\\([^)]+\\))|(https?://[^\\s)<>`]+)")

/** Inline styles: **bold**, *italic*, `code`, [links](url). */
@Composable
private fun inline(text: String): AnnotatedString {
    val codeBg = Ds.layer2
    val link = Ds.accent
    return remember(text, codeBg, link) {
        buildAnnotatedString {
            var last = 0
            for (m in INLINE.findAll(text)) {
                append(text.substring(last, m.range.first))
                val s = m.value
                when {
                    s.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, fontSize = 14.sp)) { append("\u2009${s.trim('`')}\u2009") }
                    s.startsWith("**") || s.startsWith("__") -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(s.substring(2, s.length - 2)) }
                    s.startsWith("*") -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.substring(1, s.length - 1)) }
                    s.startsWith("[") -> {
                        val label = s.substringAfter('[').substringBefore("](")
                        val url = s.substringAfter("](").removeSuffix(")")
                        withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline)))) { append(label) }
                    }
                    s.startsWith("http") -> {
                        val url = s.trimEnd('.', ',', ';', ':')
                        withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline)))) { append(url) }
                        append(s.removePrefix(url))
                    }
                }
                last = m.range.last + 1
            }
            append(text.substring(last))
        }
    }
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parse(text) }
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { b ->
                when (b) {
                    is Block.Heading -> Text(
                        inline(b.text),
                        style = when (b.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        },
                        fontWeight = FontWeight.SemiBold,
                        color = Ds.labelPrimary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    is Block.Paragraph -> Text(inline(b.text), style = Body, color = Ds.labelPrimary)
                    is Block.Bullet -> ListRow("•", b.text, b.indent)
                    is Block.Numbered -> ListRow("${b.number}.", b.text, b.indent)
                    is Block.Quote -> Row {
                        Box(Modifier.size(3.dp, 22.dp).background(MaterialTheme.colorScheme.outline))
                        Text(inline(b.text), Modifier.padding(start = 10.dp), style = Body, color = Ds.labelSecondary)
                    }
                    is Block.Code -> CodeBlock(b.language, b.code)
                    is Block.Table -> TableBlock(b.rows)
                    Block.Rule -> HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ListRow(marker: String, text: String, indent: Int) {
    Row(Modifier.padding(start = (indent * 16).dp)) {
        Text(marker, Modifier.width(22.dp), color = Ds.labelTertiary, style = Body)
        Text(inline(text), style = Body, color = Ds.labelPrimary)
    }
}

@Composable
fun CodeBlock(language: String, code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(code) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .background(Ds.layer1, RoundedCornerShape(12.dp))
            .border(0.5.dp, Ds.borderL2, RoundedCornerShape(12.dp)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                language.ifEmpty { "code" }, Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium, color = Ds.labelCaption,
                fontFamily = FontFamily.Monospace,
            )
            IconButton(onClick = { clipboard.setText(AnnotatedString(code)); copied = true }) {
                if (copied) Icon(Icons.Filled.Check, "Copied", Modifier.size(18.dp))
                else CopyIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            code,
            Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = Ds.labelSecondary,
        )
    }
}

@Composable
private fun TableBlock(rows: List<List<String>>) {
    if (rows.isEmpty()) return
    val cols = rows.maxOf { it.size }
    Column(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .border(0.5.dp, Ds.borderL2, RoundedCornerShape(10.dp)).padding(8.dp),
    ) {
        rows.forEachIndexed { r, row ->
            Row {
                for (c in 0 until cols) {
                    Text(
                        inline(row.getOrElse(c) { "" }), Modifier.width(140.dp).padding(6.dp),
                        fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal,
                        style = MaterialTheme.typography.bodyMedium, color = Ds.labelPrimary,
                    )
                }
            }
            if (r == 0) HorizontalDivider()
        }
    }
}

/** Two overlapping rounded squares, drawn with boxes (the copy icon isn't in the core icon set). */
@Composable
fun CopyIcon(modifier: Modifier = Modifier, color: Color) {
    val shape = RoundedCornerShape(3.dp)
    Box(modifier) {
        Box(Modifier.size(12.dp).align(Alignment.TopStart).border(1.5.dp, color, shape))
        Box(
            Modifier.size(12.dp).align(Alignment.BottomEnd)
                .background(Ds.layer1, shape)
                .border(1.5.dp, color, shape),
        )
    }
}
