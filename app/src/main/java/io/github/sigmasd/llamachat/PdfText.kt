package io.github.sigmasd.llamachat

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * A PDF's text without Android's text API (Android 15+): enough of PDF to read what word processors,
 * LaTeX and browsers write. Objects (plain and in object streams), the page tree in order, Flate-compressed
 * content streams, and fonts' ToUnicode maps; text from Tj, TJ, ' and ", with line breaks where the text
 * moves down. Encrypted PDFs and fonts without a map of their own come out empty or as Latin-1.
 */
object PdfText {
    /** Text by page (empty strings for pages without any); null when the file can't be read this way. */
    fun pages(data: ByteArray, maxChars: Int = Int.MAX_VALUE): List<String>? = try {
        Reader(data).pages(maxChars)
    } catch (_: Exception) {
        null
    }

    private class Ref(val num: Int)

    private class Stream(val dict: Map<String, Any?>, val raw: ByteArray)

    /** Parses PDF objects from bytes: dictionaries become maps, arrays lists, names strings starting with "/". */
    private class Parser(val b: ByteArray, var i: Int = 0, val end: Int = b.size) {
        fun ws() {
            while (i < end) {
                val c = b[i].toInt().toChar()
                if (c == '%') { while (i < end && b[i] != '\n'.code.toByte() && b[i] != '\r'.code.toByte()) i++ }
                else if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\u000c' || c == '\u0000') i++
                else break
            }
        }

        private fun delim(c: Char) = c in "()<>[]{}/%" || c.isWhitespace() || c == '\u0000'

        fun token(): String {
            val s = i
            while (i < end && !delim(b[i].toInt().toChar())) i++
            return String(b, s, i - s, Charsets.ISO_8859_1)
        }

        /** One value, or an operator (returned as Op) inside content streams. */
        fun value(): Any? {
            ws()
            if (i >= end) return null
            val c = b[i].toInt().toChar()
            return when {
                c == '/' -> { i++; "/" + token() }
                c == '(' -> literal()
                c == '<' && i + 1 < end && b[i + 1] == '<'.code.toByte() -> dict()
                c == '<' -> hex()
                c == '[' -> {
                    i++
                    val list = mutableListOf<Any?>()
                    while (true) {
                        ws()
                        if (i >= end) break
                        if (b[i] == ']'.code.toByte()) { i++; break }
                        list += value()
                    }
                    list
                }
                c == ']' || c == '>' || c == ')' || c == '}' || c == '{' -> { i++; Op(c.toString()) }
                else -> {
                    val t = token()
                    if (t.isEmpty()) { i++; return Op("") }
                    val n = t.toDoubleOrNull()
                    if (n != null) {
                        // "12 0 R" is a reference.
                        val save = i
                        ws()
                        val g = token()
                        ws()
                        if (g.toIntOrNull() != null && i < end && b[i] == 'R'.code.toByte() && (i + 1 >= end || delim(b[i + 1].toInt().toChar()))) {
                            i++
                            return Ref(n.toInt())
                        }
                        i = save
                        n
                    } else when (t) {
                        "true" -> true
                        "false" -> false
                        "null" -> null
                        else -> Op(t)
                    }
                }
            }
        }

        fun dict(): Map<String, Any?> {
            i += 2
            val m = HashMap<String, Any?>()
            while (true) {
                ws()
                if (i >= end) break
                if (b[i] == '>'.code.toByte()) { i += 2; break }
                val k = value() as? String ?: continue
                m[k] = value()
            }
            return m
        }

        private fun literal(): ByteArray {
            i++
            val out = ByteArrayOutputStream()
            var depth = 1
            while (i < end) {
                var c = b[i++].toInt() and 0xff
                if (c == '\\'.code) {
                    if (i >= end) break
                    c = b[i++].toInt() and 0xff
                    when (c.toChar()) {
                        'n' -> out.write('\n'.code); 'r' -> out.write('\r'.code); 't' -> out.write('\t'.code)
                        'b' -> out.write(8); 'f' -> out.write(12)
                        '\r' -> if (i < end && b[i] == '\n'.code.toByte()) i++
                        '\n' -> {}
                        in '0'..'7' -> {
                            var v = c - '0'.code
                            repeat(2) { if (i < end && b[i].toInt().toChar() in '0'..'7') v = v * 8 + (b[i++] - '0'.code.toByte()) }
                            out.write(v and 0xff)
                        }
                        else -> out.write(c)
                    }
                    continue
                }
                if (c == '('.code) depth++
                if (c == ')'.code && --depth == 0) break
                out.write(c)
            }
            return out.toByteArray()
        }

        private fun hex(): ByteArray {
            i++
            val digits = StringBuilder()
            while (i < end && b[i] != '>'.code.toByte()) {
                val c = b[i++].toInt().toChar()
                if (c.isLetterOrDigit()) digits.append(c)
            }
            i++
            if (digits.length % 2 == 1) digits.append('0')
            return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }

    private class Op(val name: String)

    private val RTL = Regex("[\\u0590-\\u08FF\\uFB1D-\\uFDFF\\uFE70-\\uFEFF](?:[\\u0590-\\u08FF\\uFB1D-\\uFDFF\\uFE70-\\uFEFF\\s\\u060C.,:!?]*[\\u0590-\\u08FF\\uFB1D-\\uFDFF\\uFE70-\\uFEFF])?")

    private class Reader(val data: ByteArray) {
        val objects = HashMap<Int, Any?>()
        val text = String(data, Charsets.ISO_8859_1)

        init {
            // Every "n g obj" in the file (later ones win, as updates are appended).
            val re = Regex("(?<![0-9])(\\d+)\\s+(\\d+)\\s+obj\\b")
            for (m in re.findAll(text)) {
                val num = m.groupValues[1].toInt()
                try {
                    val p = Parser(data, m.range.last + 1)
                    val v = p.value()
                    p.ws()
                    objects[num] = if (v is Map<*, *> && text.startsWith("stream", p.i)) {
                        var s = p.i + 6
                        if (data[s] == '\r'.code.toByte()) s++
                        if (data[s] == '\n'.code.toByte()) s++
                        @Suppress("UNCHECKED_CAST") val d = v as Map<String, Any?>
                        val len = (resolve(d["/Length"]) as? Double)?.toInt()
                        val e = if (len != null && s + len <= data.size && text.startsWith("endstream", skipWs(s + len))) s + len else text.indexOf("endstream", s).let { if (it < 0) data.size else it }
                        Stream(d, data.copyOfRange(s, e))
                    } else {
                        v
                    }
                } catch (_: Exception) {
                }
            }
            // Objects packed in object streams (PDF 1.5+).
            for (o in objects.values.toList()) {
                if (o !is Stream || o.dict["/Type"] != "/ObjStm") continue
                val bytes = decode(o) ?: continue
                val n = (o.dict["/N"] as? Double)?.toInt() ?: continue
                val first = (o.dict["/First"] as? Double)?.toInt() ?: continue
                val p = Parser(bytes)
                val pairs = (0 until n).map { (p.value() as Double).toInt() to (p.value() as Double).toInt() }
                for ((num, off) in pairs) {
                    if (objects[num] != null) continue
                    try {
                        objects[num] = Parser(bytes, first + off).value()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        private fun skipWs(at: Int): Int {
            var k = at
            while (k < data.size && data[k].toInt().toChar().isWhitespace()) k++
            return k
        }

        fun resolve(v: Any?): Any? {
            var x = v
            var guard = 0
            while (x is Ref && guard++ < 32) x = objects[x.num]
            return x
        }

        @Suppress("UNCHECKED_CAST")
        fun dictOf(v: Any?): Map<String, Any?>? = when (val r = resolve(v)) {
            is Map<*, *> -> r as Map<String, Any?>
            is Stream -> r.dict
            else -> null
        }

        fun decode(s: Stream): ByteArray? {
            val f = resolve(s.dict["/Filter"])
            val filters = when (f) {
                null -> emptyList()
                is String -> listOf(f)
                is List<*> -> f.map { resolve(it) as? String }
                else -> return null
            }
            var bytes = s.raw
            for (name in filters) {
                bytes = when (name) {
                    "/FlateDecode", "/Fl" -> inflate(bytes) ?: return null
                    else -> return null
                }
            }
            return bytes
        }

        private fun inflate(b: ByteArray): ByteArray? {
            val inf = Inflater()
            inf.setInput(b)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            try {
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0) {
                        if (inf.needsInput() || inf.needsDictionary()) break
                    }
                    out.write(buf, 0, n)
                }
            } catch (_: Exception) {
                if (out.size() == 0) return null
            } finally {
                inf.end()
            }
            return out.toByteArray()
        }

        /** The pages in order, each with its resources (inherited from the tree where it says nothing). */
        fun pageList(): List<Pair<Map<String, Any?>, Map<String, Any?>?>> {
            val trailerRoot = Regex("/Root\\s+(\\d+)\\s+\\d+\\s+R").findAll(text).lastOrNull()?.groupValues?.get(1)?.toInt()
            val catalog = trailerRoot?.let { dictOf(Ref(it)) } ?: objects.values.mapNotNull { dictOf(it) }.firstOrNull { it["/Type"] == "/Catalog" }
            val out = mutableListOf<Pair<Map<String, Any?>, Map<String, Any?>?>>()
            val seen = HashSet<Any>()
            fun walk(node: Any?, resources: Map<String, Any?>?) {
                val d = dictOf(node) ?: return
                if (!seen.add(d)) return
                val res = dictOf(d["/Resources"]) ?: resources
                val kids = resolve(d["/Kids"]) as? List<*>
                if (kids != null) kids.forEach { walk(it, res) } else if (d["/Type"] == "/Page" || d.containsKey("/Contents")) out += d to res
            }
            walk(catalog?.get("/Pages"), null)
            if (out.isEmpty()) objects.values.mapNotNull { dictOf(it) }.filter { it["/Type"] == "/Page" }.forEach { out += it to dictOf(it["/Resources"]) }
            return out
        }

        fun pages(maxChars: Int): List<String> {
            if (text.contains("/Encrypt")) return emptyList()
            val result = mutableListOf<String>()
            var total = 0
            for ((page, res) in pageList()) {
                if (total > maxChars) break
                val contents = when (val c = resolve(page["/Contents"])) {
                    is Stream -> listOf(c)
                    is List<*> -> c.mapNotNull { resolve(it) as? Stream }
                    else -> emptyList()
                }
                val bytes = ByteArrayOutputStream()
                contents.forEach { s -> decode(s)?.let { bytes.write(it); bytes.write('\n'.code) } }
                val fonts = HashMap<String, Font>()
                dictOf(res?.get("/Font"))?.forEach { (name, f) -> fonts[name] = font(dictOf(f)) }
                val t = content(bytes.toByteArray(), fonts).trim()
                total += t.length
                result += t
            }
            return result
        }

        class Font(val twoByte: Boolean, val map: Map<Int, String>)

        private val fontCache = HashMap<Map<String, Any?>, Font>()

        fun font(d: Map<String, Any?>?): Font {
            if (d == null) return Font(false, emptyMap())
            fontCache[d]?.let { return it }
            val twoByte = d["/Subtype"] == "/Type0"
            val map = HashMap<Int, String>()
            (resolve(d["/ToUnicode"]) as? Stream)?.let { decode(it) }?.let { cmap(String(it, Charsets.ISO_8859_1), map) }
            return Font(twoByte, map).also { fontCache[d] = it }
        }

        /** A ToUnicode CMap's bfchar and bfrange entries. */
        private fun cmap(s: String, map: HashMap<Int, String>) {
            fun hex(h: String) = h.trim('<', '>').let { if (it.isEmpty()) 0 else it.toLong(16).toInt() }
            fun utf16(h: String): String {
                val x = h.trim('<', '>')
                val sb = StringBuilder()
                var k = 0
                while (k + 4 <= x.length) { sb.append(x.substring(k, k + 4).toInt(16).toChar()); k += 4 }
                if (x.length in 1..3) sb.append(x.toInt(16).toChar())
                // Glyphs that are only part of a letter map to 0: they add nothing.
                return sb.toString().replace("\u0000", "")
            }
            for (block in Regex("(?s)beginbfchar(.*?)endbfchar").findAll(s)) {
                Regex("(<[0-9A-Fa-f]+>)\\s*(<[0-9A-Fa-f]*>)").findAll(block.groupValues[1]).forEach { map[hex(it.groupValues[1])] = utf16(it.groupValues[2]) }
            }
            for (block in Regex("(?s)beginbfrange(.*?)endbfrange").findAll(s)) {
                Regex("(<[0-9A-Fa-f]+>)\\s*(<[0-9A-Fa-f]+>)\\s*(<[0-9A-Fa-f]*>|\\[[^]]*])").findAll(block.groupValues[1]).forEach { m ->
                    val lo = hex(m.groupValues[1])
                    val hi = hex(m.groupValues[2])
                    if (hi - lo > 65_536) return@forEach
                    val dst = m.groupValues[3]
                    if (dst.startsWith("[")) {
                        Regex("<[0-9A-Fa-f]*>").findAll(dst).forEachIndexed { k, d -> map[lo + k] = utf16(d.value) }
                    } else {
                        val base = utf16(dst)
                        for (code in lo..hi) map[code] = if (base.isEmpty()) "" else base.dropLast(1) + (base.last() + (code - lo))
                    }
                }
            }
        }

        private fun show(bytes: ByteArray, f: Font?, out: StringBuilder) {
            if (f != null && f.twoByte) {
                var k = 0
                while (k + 1 < bytes.size) {
                    val code = ((bytes[k].toInt() and 0xff) shl 8) or (bytes[k + 1].toInt() and 0xff)
                    out.append(f.map[code] ?: "")
                    k += 2
                }
            } else {
                for (x in bytes) {
                    val code = x.toInt() and 0xff
                    out.append(f?.map?.get(code) ?: code.toChar().toString())
                }
            }
        }

        /** A text string: UTF-16 with its byte order mark, else (near enough) Latin-1. */
        private fun pdfString(b: ByteArray): String =
            if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) String(b, 2, b.size - 2, Charsets.UTF_16BE)
            else String(b, Charsets.ISO_8859_1)

        /** Runs a content stream's text operators. */
        private fun content(b: ByteArray, fonts: Map<String, Font>): String {
            val out = StringBuilder()
            val p = Parser(b)
            val args = mutableListOf<Any?>()
            var font: Font? = null
            var y = Double.NaN
            // A line break needs a move down of half a line: smaller ones are accents and Arabic marks.
            var fontSize = 10.0
            var scale = 1.0
            // Marked content: a span with /ActualText (what glyphs without a Unicode value say) stands for
            // the glyphs inside it.
            val marked = ArrayDeque<Boolean>()
            fun newline() { if (out.isNotEmpty() && out.last() != '\n') out.append('\n') }
            fun moveTo(ny: Double) {
                if (!y.isNaN() && kotlin.math.abs(ny - y) > fontSize * scale * 0.5) newline()
                y = ny
            }
            var guard = 0
            while (p.i < p.end && guard++ < 5_000_000) {
                val v = p.value() ?: if (p.i >= p.end) break else { args.clear(); continue }
                if (v !is Op) { args += v; continue }
                when (v.name) {
                    "BI" -> { // An inline image: skip its data.
                        val e = String(b, p.i, b.size - p.i, Charsets.ISO_8859_1).indexOf("EI")
                        p.i = if (e < 0) p.end else p.i + e + 2
                    }
                    "Tf" -> {
                        font = (args.getOrNull(0) as? String)?.let { fonts[it] }
                        (args.getOrNull(1) as? Double)?.let { fontSize = kotlin.math.abs(it).coerceAtLeast(1.0) }
                    }
                    // Td moves in text space (scaled by Tm); Tm sets the position outright.
                    "Td", "TD" -> (args.getOrNull(1) as? Double)?.let { if (it != 0.0) moveTo((y.takeIf { v -> !v.isNaN() } ?: 0.0) + it * scale) }
                    "Tm" -> {
                        (args.getOrNull(3) as? Double)?.let { scale = kotlin.math.abs(it).coerceAtLeast(0.01) }
                        (args.getOrNull(5) as? Double)?.let { moveTo(it) }
                    }
                    "T*" -> newline()
                    "BT" -> {}
                    "ET" -> out.append(' ')
                    "BDC" -> {
                        val actual = (dictOf(args.getOrNull(1))?.get("/ActualText") as? ByteArray)?.let(::pdfString)
                        actual?.let { if (true !in marked) out.append(it) }
                        marked.addLast(actual != null)
                    }
                    "BMC" -> marked.addLast(false)
                    "EMC" -> marked.removeLastOrNull()
                    "Tj" -> if (true !in marked) (args.lastOrNull() as? ByteArray)?.let { show(it, font, out) }
                    "'", "\"" -> { newline(); if (true !in marked) (args.lastOrNull() as? ByteArray)?.let { show(it, font, out) } }
                    "TJ" -> if (true !in marked) (args.lastOrNull() as? List<*>)?.forEach {
                        when (it) {
                            is ByteArray -> show(it, font, out)
                            is Double -> if (it < -180 && out.isNotEmpty() && out.last() != ' ') out.append(' ')
                        }
                    }
                }
                args.clear()
            }
            // Right-to-left text (Arabic, Hebrew) is drawn, so stored, in visual order: turn each run back.
            // Then presentation forms (shaped Arabic letters) become plain letters.
            val logical = out.lines().joinToString("\n") { line -> RTL.replace(line) { it.value.reversed() } }
            return java.text.Normalizer.normalize(logical, java.text.Normalizer.Form.NFKC)
                .replace(Regex("[ \\t]+"), " ").replace(Regex(" *\\n *"), "\n").replace(Regex("\\n{3,}"), "\n\n")
        }
    }
}
