package io.github.sigmasd.llamachat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/*
 * Just enough Markdown for model answers, with no library: headings, lists, code blocks, quotes, tables,
 * rules; bold, italic, strikethrough, inline code and links. It is parsed again as the answer streams in,
 * so an unclosed fence or ** shows as it is until its end arrives.
 */

private sealed interface Block {
    data class Para(val text: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class Item(val depth: Int, val marker: String, val text: String) : Block
    data class Code(val text: String) : Block
    data class Quote(val text: String) : Block
    data class Table(val rows: List<List<String>>) : Block
    data object Rule : Block
}

private val HEADING = Regex("^(#{1,6})\\s+(.*?)\\s*#*\\s*$")
private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
private val ITEM = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
private val TABLE_SEPARATOR = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

private fun parse(src: String): List<Block> {
    val out = mutableListOf<Block>()
    val para = StringBuilder()
    fun flush() {
        if (para.isNotBlank()) out += Block.Para(para.toString().trim())
        para.clear()
    }
    val lines = src.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") || trimmed.startsWith("~~~") -> {
                flush()
                val fence = trimmed.take(3)
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i])
                    i++
                }
                out += Block.Code(code.toString())
            }
            trimmed.isEmpty() -> flush()
            HEADING.matches(trimmed) -> {
                flush()
                val m = HEADING.find(trimmed)!!
                out += Block.Heading(m.groupValues[1].length, m.groupValues[2])
            }
            RULE.matches(line) -> {
                flush()
                out += Block.Rule
            }
            ITEM.matches(line) -> {
                flush()
                val m = ITEM.find(line)!!
                val marker = m.groupValues[2].let { if (it[0].isDigit()) it.dropLast(1) + "." else "•" }
                out += Block.Item(m.groupValues[1].replace("\t", "    ").length / 2, marker, m.groupValues[3])
            }
            trimmed.startsWith(">") -> {
                flush()
                val quote = StringBuilder(trimmed.removePrefix(">").trim())
                while (i + 1 < lines.size && lines[i + 1].trim().startsWith(">")) {
                    i++
                    quote.append('\n').append(lines[i].trim().removePrefix(">").trim())
                }
                out += Block.Quote(quote.toString())
            }
            trimmed.startsWith("|") -> {
                flush()
                val rows = mutableListOf<List<String>>()
                i--
                while (i + 1 < lines.size && lines[i + 1].trim().startsWith("|")) {
                    i++
                    val row = lines[i].trim()
                    if (TABLE_SEPARATOR.matches(row)) continue
                    rows += row.trim('|').split('|').map { it.trim() }
                }
                out += Block.Table(rows)
            }
            // A line under a list item, indented: it belongs to the item.
            line.startsWith("  ") && para.isEmpty() && out.lastOrNull() is Block.Item -> {
                val last = out.removeAt(out.lastIndex) as Block.Item
                out += last.copy(text = last.text + "\n" + trimmed)
            }
            else -> {
                if (para.isNotEmpty()) para.append('\n')
                para.append(trimmed)
            }
        }
        i++
    }
    flush()
    return out
}

private class InlineStyle(val code: SpanStyle, val link: TextLinkStyles, val open: (String) -> Unit)

private fun inline(text: String, style: InlineStyle): AnnotatedString = buildAnnotatedString { appendInline(text, style) }

private fun AnnotatedString.Builder.appendInline(text: String, style: InlineStyle) {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        // Inline code: taken as it is.
        if (c == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                withStyle(style.code) { append(text.substring(i + 1, end)) }
                i = end + 1
                continue
            }
        }
        if (text.startsWith("**", i) || text.startsWith("__", i)) {
            val end = text.indexOf(text.substring(i, i + 2), i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendInline(text.substring(i + 2, end), style) }
                i = end + 2
                continue
            }
        }
        if (text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendInline(text.substring(i + 2, end), style) }
                i = end + 2
                continue
            }
        }
        // *italic* or _italic_ (an underscore only at a word's edge, so snake_case stays as it is).
        if ((c == '*' || c == '_') && i + 1 < text.length && !text[i + 1].isWhitespace() &&
            (c == '*' || i == 0 || !text[i - 1].isLetterOrDigit())
        ) {
            var end = text.indexOf(c, i + 1)
            while (end > 0 && (text[end - 1].isWhitespace() || (c == '_' && end + 1 < text.length && text[end + 1].isLetterOrDigit()))) {
                end = text.indexOf(c, end + 1)
            }
            if (end > i + 1) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendInline(text.substring(i + 1, end), style) }
                i = end + 1
                continue
            }
        }
        if (c == '[') {
            val close = text.indexOf("](", i + 1)
            val end = if (close > 0) text.indexOf(')', close + 2) else -1
            if (close > 0 && end > 0 && !text.substring(i + 1, close).contains('\n')) {
                val url = text.substring(close + 2, end).trim()
                withLink(LinkAnnotation.Url(url, style.link) { style.open(url) }) { appendInline(text.substring(i + 1, close), style) }
                i = end + 1
                continue
            }
        }
        append(c)
        i++
    }
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parse(text) }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val uri = LocalUriHandler.current
    val style = remember(colors, uri) {
        InlineStyle(
            code = SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceVariant, color = colors.onSurfaceVariant),
            link = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)),
            // A web page opens in the app's browser, where the user can ask about it; other links go to their apps.
            open = { url -> if (!Browser.follow(url)) runCatching { uri.openUri(url) } },
        )
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (b in blocks) when (b) {
            is Block.Para -> Text(inline(b.text, style))
            is Block.Heading -> Text(
                inline(b.text, style),
                style = when (b.level) {
                    1 -> type.titleLarge
                    2 -> type.titleMedium
                    else -> type.titleSmall
                },
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            is Block.Item -> Row(Modifier.padding(start = (b.depth * 16).dp)) {
                Text(b.marker, Modifier.width(if (b.marker == "•") 16.dp else 24.dp), color = colors.outline)
                Text(inline(b.text, style))
            }
            is Block.Code -> Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceVariant)
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(b.text, fontFamily = FontFamily.Monospace, style = type.bodySmall, color = colors.onSurfaceVariant, softWrap = false)
            }
            is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(colors.outlineVariant))
                Text(inline(b.text, style), Modifier.padding(start = 10.dp), color = colors.onSurfaceVariant, fontStyle = FontStyle.Italic)
            }
            is Block.Table -> Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceVariant.copy(alpha = 0.5f)),
            ) {
                b.rows.forEachIndexed { r, row ->
                    if (r > 0) HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
                        row.forEach { cell ->
                            Text(
                                inline(cell, style),
                                Modifier.weight(1f).padding(end = 6.dp),
                                style = type.bodySmall,
                                fontWeight = if (r == 0) FontWeight.SemiBold else null,
                            )
                        }
                    }
                }
            }
            Block.Rule -> HorizontalDivider(color = colors.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
        }
    }
}
