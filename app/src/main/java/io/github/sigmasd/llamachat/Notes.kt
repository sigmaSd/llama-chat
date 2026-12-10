package io.github.sigmasd.llamachat

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A named text the model keeps between chats (a list, prayer times for the month, what the user likes). */
data class Note(val name: String, val text: String, val updated: Long)

/** The model's notes: a JSON file, shown on the Notes screen, read and written with the note tools. */
object Notes {
    private lateinit var file: File
    val list = mutableStateListOf<Note>()

    /** Long enough for a year of daily lines; a note is read in parts past what a context holds. */
    const val MAX = 60_000

    fun init(context: Context) {
        file = File(context.filesDir, "notes.json")
        try {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) a.getJSONObject(i).let { list += Note(it.getString("name"), it.getString("text"), it.optLong("updated")) }
        } catch (_: Exception) {
        }
    }

    fun get(name: String) = list.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** Saves [text] as [name] (replacing the note of that name); empty text deletes it. */
    fun put(name: String, text: String) {
        val n = name.trim()
        list.removeAll { it.name.equals(n, ignoreCase = true) }
        if (text.isNotBlank()) list.add(0, Note(n, text.take(MAX), System.currentTimeMillis()))
        persist()
    }

    fun delete(name: String) = put(name, "")

    private fun persist() {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("name", it.name).put("text", it.text).put("updated", it.updated)) }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file)
    }

    /** What the read tool returns: the list of notes, a note, or its lines that contain [find]. */
    fun read(name: String, find: String): String {
        if (name.isBlank()) {
            return if (list.isEmpty()) "There are no notes yet." else list.joinToString("\n") { "- ${it.name} (${it.text.lines().size} lines, ${it.text.length} characters)" }
        }
        val n = get(name) ?: return "There is no note called “$name”. The notes are: " + list.joinToString(", ") { "“${it.name}”" }.ifEmpty { "none" } + "."
        if (find.isBlank()) return n.text.let { if (it.length > 12_000) it.take(12_000) + "\n[…the note goes on: read it with find to get the lines you need]" else it }
        val lines = n.text.lines().filter { it.contains(find.trim(), ignoreCase = true) }
        return if (lines.isEmpty()) "No line of “${n.name}” contains “$find”." else lines.take(200).joinToString("\n")
    }
}
