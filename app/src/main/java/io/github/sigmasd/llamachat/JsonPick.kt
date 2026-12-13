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
