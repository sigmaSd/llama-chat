package io.github.sigmasd.llamachat

/**
 * What saves the model reading a file again: whether the chat still shows a file's current text, and the
 * lines an edit changed.
 */
object Rereads {
    /**
     * How the chat last showed the file [path] ([key] makes a call's path comparable), if that's still its text:
     * "wrote" for a write_file call kept whole, "read" for a read_file result not cleared since. Null when
     * the file changed since (an edit, a write, the user, a page), or the chat no longer shows it whole.
     * [text] is the file now, [reading] what read_file would answer now.
     */
    fun seen(history: List<Msg>, path: String, text: String, reading: String, key: (String) -> String?): String? {
        val results = history.filter { it.role == Role.Tool }.associateBy { it.toolCallId }
        for (m in history.asReversed()) {
            for (c in m.toolCalls.asReversed()) {
                if (c.state != ToolCall.State.Done) continue
                val a = c.args
                if (key(a.optString("path")) != path) continue
                return when (c.name) {
                    "write_file" -> "wrote".takeIf { !c.cut && a.optString("content") == text }
                    "read_file" -> {
                        // a part further on, or only some lines: not what's asked now
                        if (a.optString("find").isNotBlank() || a.optInt("offset") != 0) continue
                        // a note may follow the text (the budget's, a repeated call's)
                        val r = results[c.id]?.content
                        "read".takeIf { r == reading || r?.startsWith("$reading\n\n[Context:") == true || r?.startsWith("$reading\n\n${Repeats.NOTE}") == true }
                    }
                    "edit_file", "delete_file" -> null
                    else -> continue
                }
            }
        }
        return null
    }

    /** The lines around [from] until [to] in [text] (what an edit put there), numbered, at most [max] of them. */
    fun around(text: String, from: Int, to: Int, max: Int = 40): String {
        val lines = text.lines()
        val first = text.substring(0, from).count { it == '\n' }
        val last = text.substring(0, to).count { it == '\n' }
        val start = (first - 2).coerceAtLeast(0)
        val end = (last + 2).coerceAtMost(lines.size - 1)
        val shown = (start..end).take(max)
        return shown.joinToString("\n") { "${it + 1}: ${lines[it]}" } + if (shown.last() < end) "\n[…${end - shown.last()} lines more]" else ""
    }
}
