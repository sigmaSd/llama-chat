package io.github.sigmasd.llamachat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * The parts of a JSON answer under the keys named, as `path: value` lines: a month of prayer times with
 * `keep = [Fajr, Sunrise, readable]` is a few thousand characters instead of forty thousand. Null when the
 * text isn't JSON.
 */
fun pickJson(text: String, keep: List<String>): String? {
    val root = runCatching { JSONTokener(text.trim()).nextValue() }.getOrNull()?.takeIf { it is JSONObject || it is JSONArray } ?: return null
    val keys = keep.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val out = StringBuilder()

    fun leaves(v: Any?, path: String) {
        when (v) {
            is JSONObject -> v.keys().forEach { k -> leaves(v.opt(k), if (path.isEmpty()) k else "$path.$k") }
            is JSONArray -> for (i in 0 until v.length()) leaves(v.opt(i), "$path[$i]")
            else -> out.append(path).append(": ").append(if (v == null || v == JSONObject.NULL) "null" else v.toString()).append('\n')
        }
    }

    fun walk(v: Any?, path: String) {
        when (v) {
            is JSONObject -> v.keys().forEach { k ->
                val p = if (path.isEmpty()) k else "$path.$k"
                if (k in keys) leaves(v.opt(k), p) else walk(v.opt(k), p)
            }
            is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), "$path[$i]")
        }
    }

    walk(root, "")
    return out.toString().trimEnd()
}

/**
 * A JSON object still being written (a tool call's arguments as they stream), closed where it stops: the
 * open string ended, the open objects and arrays closed. `{"path": "a.html", "content": "<p>Hi` reads as
 * path a.html and content `<p>Hi`. Null when even that doesn't parse.
 */
fun closeJson(text: String): JSONObject? {
    var inString = false
    var escaped = false
    val open = ArrayDeque<Char>()
    for (c in text) {
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
        } else {
            when (c) {
                '"' -> inString = true
                '{' -> open.addLast('}')
                '[' -> open.addLast(']')
                '}', ']' -> open.removeLastOrNull()
            }
        }
    }
    var s = text
    if (inString) {
        // an escape cut in two (a lone \, or \u and less than 4 digits) is left out
        if (escaped) s = s.dropLast(1)
        s = s.replace(Regex("\\\\u[0-9a-fA-F]{0,3}$"), "") + "\""
    }
    s = s.trimEnd().removeSuffix(",")
    val close = open.reversed().joinToString("")
    // cut after a key's colon, or after a key
    for (candidate in listOf(s + close, s + "null" + close, s + ":null" + close)) {
        runCatching { JSONObject(candidate) }.getOrNull()?.let { return it }
    }
    return null
}
