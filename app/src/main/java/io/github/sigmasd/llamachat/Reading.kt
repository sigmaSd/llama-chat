package io.github.sigmasd.llamachat

/** How a text too long to give whole is given: in parts, by its lines, or only those that contain something. */
object Reading {
    /** The most characters given at once. */
    const val PART = 12_000

    /** How much of a line is shown in a search: the most of one that matches, around the match, and of one beside it. */
    private const val MATCH = 400
    private const val BESIDE = 200

    /** A search with this many matches or fewer shows [AROUND] lines on each side of them. */
    private const val FEW = 20
    private const val AROUND = 2

    private fun count(text: String) = text.count { it == '\n' } + if (text.isEmpty() || text.endsWith('\n')) 0 else 1

    /** Where line [n] (from 1) starts; null when there's no such line. */
    private fun startOf(text: String, n: Int): Int? {
        var at = 0
        repeat(n - 1) { at = text.indexOf('\n', at).also { i -> if (i < 0) return null } + 1 }
        return at.takeIf { it < text.length || n <= 1 }
    }

    /**
     * [text] from [line] on (or from character [offset], inside a line too long for one part), at most [lines] of
     * them (0: as many as fit). Its whole text comes as it is, a part with which lines it is and how to read on.
     */
    fun part(text: String, line: Int = 1, lines: Int = 0, offset: Int = 0): String {
        val all by lazy { count(text) }
        val from = if (offset > 0) offset.coerceAtMost(text.length) else startOf(text, line.coerceAtLeast(1)) ?: return "[There is no line $line: the file has $all.]"
        var to = minOf(from + PART, text.length)
        // whole lines, unless one is longer than a part
        if (to < text.length) text.lastIndexOf('\n', to - 1).takeIf { it > from + PART / 3 }?.let { to = it + 1 }
        if (lines > 0) {
            var at = from
            for (i in 1..lines) at = text.indexOf('\n', at).let { if (it < 0) text.length else it + 1 }
            to = minOf(to, at)
        }
        if (from == 0 && to == text.length) return text
        val first = text.substring(0, from).count { it == '\n' } + 1
        val shown = text.substring(from, to)
        val last = first + (shown.count { it == '\n' } - if (shown.endsWith('\n')) 1 else 0)
        val on = when {
            to == text.length -> "the end of it"
            shown.endsWith('\n') -> "to read on: line ${last + 1}"
            else -> "the last one is cut, to read on: offset $to"
        }
        return shown.trimEnd('\n') + "\n[Lines $first-$last of $all; $on.]"
    }

    /**
     * The lines of [text] that contain [find] (case ignored), from [line] on: "12: …", and those beside them "13- …".
     * As many as fit, long ones cut, with where to go on from.
     */
    fun find(text: String, find: String, line: Int = 1): String? {
        val wanted = find.trim()
        val lines = text.lines()
        val found = lines.indices.filter { it >= line - 1 && lines[it].contains(wanted, ignoreCase = true) }
        if (found.isEmpty()) return null
        val around = if (found.size <= FEW) AROUND else 0
        val out = StringBuilder()
        var next = 0 // the first line not given yet
        found.forEachIndexed { k, i ->
            val from = maxOf(i - around, next)
            val to = minOf(i + around, (found.getOrNull(k + 1) ?: lines.size) - 1, lines.size - 1)
            val block = buildString {
                if (around > 0 && out.isNotEmpty() && from > next) append("--\n")
                for (j in from..to) if (j == i) append(j + 1).append(": ").append(near(lines[j], wanted)).append('\n') else append(j + 1).append("- ").append(lines[j].let { if (it.length > BESIDE) it.take(BESIDE) + "…" else it }).append('\n')
            }
            if (out.length + block.length > PART) {
                return out.toString() + "[${found.size - k} more ${if (found.size - k == 1) "line has" else "lines have"} it, the next is line ${i + 1}: to go on, the same find with line ${i + 1}.]"
            }
            out.append(block)
            next = to + 1
        }
        return out.toString().trimEnd('\n')
    }

    /** A line, or what's around [wanted] in it when it's long. */
    private fun near(s: String, wanted: String): String {
        if (s.length <= MATCH) return s
        val at = s.indexOf(wanted, ignoreCase = true).coerceAtLeast(0)
        val from = (at - (MATCH - wanted.length).coerceAtLeast(0) / 2).coerceIn(0, s.length - MATCH)
        return (if (from > 0) "…" else "") + s.substring(from, from + MATCH) + (if (from + MATCH < s.length) "…" else "")
    }

    /**
     * The most characters of a shared text that go in the message itself, where they stay for the whole chat: an
     * eighth of the model's [context] (in tokens; 0: not known), and never less than one part.
     */
    fun inMessage(context: Int): Int = (context / 8 * 3).coerceIn(PART, MAX_DOC)

    /** The start of a shared text that's in the file [path], for a message, and how to read the rest. */
    fun start(text: String, path: String): String {
        val to = minOf(4000, text.length).let { n -> text.lastIndexOf('\n', n - 1).takeIf { it > n / 2 }?.plus(1) ?: n }
        val shown = text.substring(0, to)
        val next = shown.count { it == '\n' } + 1
        return shown.trimEnd('\n') + "\n[That is only its start. All of it, ${count(text)} lines, is in $path: read on with read_file, " +
            (if (shown.endsWith('\n')) "line $next" else "offset $to") + ", or find what you need. Read the rest before you say anything about the whole of it.]"
    }
}
