package io.github.sigmasd.llamachat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A skill: what to do for one kind of request, in skills/<name>/SKILL.md. [manual]: it runs only when the user
 * runs it (/name, Run), as Claude Code's `disable-model-invocation: true`, so the model isn't told of it. [author], [version]: of one from the
 * gallery ([SkillGallery]); null and 0 for any other.
 */
data class Skill(val name: String, val description: String, val manual: Boolean = false, val author: String? = null, val version: Int = 0) {
    val folder get() = "${Skills.DIR}/$name"
    val path get() = "$folder/SKILL.md"
}

/**
 * Skills, in the format of Claude's Agent Skills: a folder in the model's storage holding SKILL.md, which starts
 * with a front matter of `name` and `description`, then the instructions (other files may sit next to it). The
 * system prompt lists only each skill's name and description; the model reads the rest when a request fits.
 * The user asks the model to make one, runs one by typing /name, and moves them between phones as .zip files
 * (Export, Import).
 */
object Skills {
    const val DIR = "skills"

    /** For the system prompt: how skills work, the same text each time. */
    const val HOW = """Skills are instructions the user keeps for a kind of request (setting up their prayer-time
reminders, say). When a request fits one of the skills listed below, read its SKILL.md first and follow it.
When the user asks to make something a skill, write skills/<name>/SKILL.md: a front matter with name (lowercase
words joined by hyphens) and description (what it does and when to use it, in one line), then the steps, with
every choice the user made (places, times, which reminders ring), so it can be done again on another phone
without asking them. If they want it run only when they ask for it by name, also put
disable-model-invocation: true in the front matter."""

    private const val MANUAL = "disable-model-invocation"

    /** In the folder of a skill from the gallery: who wrote it, and its version. It goes with the folder, and nowhere else. */
    const val ORIGIN = ".gallery.json"

    /** The skills there are, by name. */
    fun list(): List<Skill> {
        val dir = Files.local(DIR)
        return dir.listFiles()?.filter { it.isDirectory }?.mapNotNull { d ->
            val text = File(d, "SKILL.md").takeIf { it.isFile }?.readText() ?: return@mapNotNull null
            val fields = fields(text)
            val from = File(d, ORIGIN).takeIf { it.isFile }?.let { runCatching { org.json.JSONObject(it.readText()) }.getOrNull() }
            Skill(d.name, fields["description"] ?: fields["name"] ?: "", fields[MANUAL] == "true", from?.optString("author"), from?.optInt("version") ?: 0)
        }?.sortedBy { it.name }.orEmpty()
    }

    /** The list for the system prompt, or null when there are none. It changes only when a skill does. */
    fun prompt(): String? = list().filter { !it.manual }.takeIf { it.isNotEmpty() }?.joinToString("\n", "The user's skills:\n") {
        "- ${it.name}: ${it.description.replace('\n', ' ').take(300)} (${it.path})"
    }

    /** A SKILL.md's name and description, from its front matter. */
    fun header(text: String): Pair<String?, String?> {
        val f = fields(text)
        return f["name"] to f["description"]
    }

    /** Where a SKILL.md's front matter ends (the line of its closing ---), or null when it has none. */
    private fun end(lines: List<String>): Int? {
        if (lines.firstOrNull()?.trimStart('﻿')?.trim() != "---") return null
        return lines.drop(1).indexOfFirst { it.trim() == "---" }.takeIf { it >= 0 }?.plus(1)
    }

    /** The front matter's fields that have a value. */
    private fun fields(text: String): Map<String, String> {
        val lines = text.lines()
        val end = end(lines) ?: return emptyMap()
        return lines.subList(1, end).mapNotNull { l ->
            val at = l.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
            val value = l.substring(at + 1).trim().trim('"', '\'')
            if (value.isEmpty()) null else l.substring(0, at).trim() to value
        }.toMap()
    }

    /** Lets the model start [s] by itself, or not ("Only when I run it"): changes its front matter. */
    fun setManual(s: Skill, manual: Boolean) {
        val lines = (Files.text(s.path) ?: return).lines()
        val end = end(lines) ?: return
        val kept = lines.subList(1, end).filter { it.substringBefore(':').trim() != MANUAL }
        val front = if (manual) kept + "$MANUAL: true" else kept
        Files.write(s.path, (listOf(lines[0]) + front + lines.drop(end)).joinToString("\n"))
    }

    /** How a message that runs a skill starts ([message]), before the skill's name. */
    const val RUNS = "[The user runs their skill “"

    /**
     * What a message that runs a skill sends: "/name" and what the user added, with the whole SKILL.md for the
     * model to follow. Null when the message isn't one (no skill of that name).
     */
    fun message(typed: String): String? {
        val m = Regex("^/([\\w\\p{L}-]+)(?:\\s+(.*))?$", RegexOption.DOT_MATCHES_ALL).find(typed.trim()) ?: return null
        val s = list().firstOrNull { it.name == m.groupValues[1] } ?: return null
        val text = Files.text(s.path) ?: return null
        val added = m.groupValues[2].trim()
        return "$RUNS${s.name}” (${s.path}). Follow it now.]\n$text" +
            if (added.isNotEmpty()) "\n\n[What they added:] $added" else ""
    }

    /** A name made fit for a folder: lowercase words joined by hyphens. */
    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9\\p{L}]+"), "-").trim('-').take(60)

    /** Its files by path, without [ORIGIN]. */
    fun files(s: Skill): Map<String, File> {
        val dir = Files.local(s.folder)
        return dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") && it.name != ORIGIN }.associateBy { it.relativeTo(dir).invariantSeparatorsPath }
    }

    /** Shares a skill's folder as <name>.zip (the share sheet: to a chat, a drive, a file). */
    fun export(context: Context, s: Skill) {
        val out = File(context.cacheDir, "exports").apply { deleteRecursively(); mkdirs() }.resolve("${s.name}.zip")
        ZipOutputStream(out.outputStream()).use { zip ->
            files(s).forEach { (path, f) ->
                zip.putNextEntry(ZipEntry("${s.name}/$path"))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", out)
        val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Export ${s.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Adds a skill from a .zip (a folder with SKILL.md, as Export makes, or SKILL.md at its top) or from a
     * SKILL.md on its own. One of the same name is replaced. Returns the skill.
     */
    fun import(context: Context, uri: Uri): Skill {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("couldn't read the file")
        return add(bytes)
    }

    /** Adds a skill from the model's storage: a .zip, a SKILL.md, or a folder that holds one (install_skill). */
    fun install(path: String): Skill {
        val f = Files.local(path)
        if (f.isDirectory) {
            val files = f.walkTopDown().filter { it.isFile }.associate { it.relativeTo(f).invariantSeparatorsPath to it.readBytes() }
            if (files.values.sumOf { it.size.toLong() } > 20_000_000 || files.size > 200) throw IllegalStateException("the folder is too big for a skill")
            return add(files, f.name)
        }
        if (!f.isFile) throw IllegalStateException("there is no file or folder “${Files.clean(path)}”")
        return add(f.readBytes())
    }

    private fun add(bytes: ByteArray): Skill {
        if (bytes.size > 5_000_000) throw IllegalStateException("the file is too big for a skill")
        return add(if (Files.isZip(bytes)) Files.unzip(bytes) else mapOf("SKILL.md" to bytes), "")
    }

    /** Adds the skill in [files]; [from]: its author and version, when it's the gallery's. */
    internal fun add(files: Map<String, ByteArray>, fallback: String, from: Pair<String, Int>? = null): Skill {
        // SKILL.md at the top, or in one folder.
        val md = files.keys.filter { it == "SKILL.md" || it.endsWith("/SKILL.md") }.minByOrNull { it.count { c -> c == '/' } }
            ?: throw IllegalStateException("there is no SKILL.md in it")
        val base = md.removeSuffix("SKILL.md")
        val (name, description) = header(files.getValue(md).decodeToString())
        if (description == null) throw IllegalStateException("its SKILL.md has no description in its front matter")
        val folder = slug(name ?: base.trimEnd('/').substringAfterLast('/').ifEmpty { fallback }).ifEmpty { throw IllegalStateException("its SKILL.md has no name") }
        Files.delete("$DIR/$folder")
        files.filterKeys { it.startsWith(base) && it.substringAfterLast('/') != ORIGIN }.forEach { (p, b) ->
            val f = Files.local("$DIR/$folder/" + Files.clean(p.removePrefix(base)))
            f.parentFile?.mkdirs()
            f.writeBytes(b)
        }
        from?.let { (author, version) -> Files.local("$DIR/$folder/$ORIGIN").writeText(org.json.JSONObject().put("author", author).put("version", version).toString()) }
        Files.refresh()
        return list().firstOrNull { it.name == folder } ?: Skill(folder, description)
    }
}
