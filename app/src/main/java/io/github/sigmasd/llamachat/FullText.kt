package io.github.sigmasd.llamachat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject

/** A text to read whole: a message, or what a step was given or gave ([mono]: as code). */
class Part(val title: String, val text: String, val mono: Boolean = false)

/** The most of a text put in one piece: a longer one is slow to lay out, and very long ones can't be. */
private const val PIECE = 3000

/** [text] in pieces of about [PIECE] characters, cut at line breaks where there are some; joined, they are the text. */
internal fun pieces(text: String, most: Int = PIECE): List<String> {
    val out = ArrayList<String>()
    var from = 0
    while (text.length - from > most) {
        val line = text.lastIndexOf('\n', from + most - 1)
        var to = if (line >= from) line + 1 else text.lastIndexOf(' ', from + most - 1).takeIf { it > from }?.plus(1) ?: (from + most)
        // not between the two halves of an emoji
        if (to < text.length && text[to - 1].isHighSurrogate()) to = if (to - 1 > from) to - 1 else to + 1
        out += text.substring(from, to)
        from = to
    }
    out += text.substring(from)
    return out
}

/** What a step was given, to read: its one text as it is, else each value under its name. */
internal fun given(arguments: String): String {
    val a = runCatching { JSONObject(arguments) }.getOrNull() ?: return arguments
    val values = a.keys().asSequence().sorted().map { it to a.get(it).toString() }.toList()
    return values.joinToString("\n") { (k, v) -> if ('\n' in v) "$k:\n$v" else "$k: $v" }
}

/** Texts over the whole screen, to read, select and copy: what the chat shows only the start of. */
@Composable
fun FullText(title: String, parts: List<Part>, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Ic(R.drawable.ic_close, "Close") }
                Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (parts.size == 1) CopyButton(parts[0].text)
            }
            HorizontalDivider()
            // (in pieces, laid out as they come on screen)
            val rows = remember(parts) { parts.flatMap { p -> (if (parts.size > 1) listOf(p to null) else emptyList()) + pieces(p.text).map { p to it } } }
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                    items(rows) { (p, piece) ->
                        if (piece == null) {
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(p.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.primary)
                                CopyButton(p.text)
                            }
                        } else {
                            // (a piece's last line break is the space between two)
                            Text(
                                piece.removeSuffix("\n"), Modifier.fillMaxWidth(),
                                style = if (p.mono) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The button under a text that is cut: opens [parts] whole. */
@Composable
fun ShowAll(title: String, parts: () -> List<Part>) {
    var open by remember { mutableStateOf(false) }
    Pill("Show all") { open = true }
    if (open) FullText(title, remember { parts() }) { open = false }
}
