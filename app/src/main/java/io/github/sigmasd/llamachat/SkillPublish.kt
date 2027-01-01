package io.github.sigmasd.llamachat

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Publishing a skill in the gallery, as [Publish] does an artifact: the model works in a copy of it, where it takes
 * out what is only the user's, then the user reads all of it ([SkillPublishView]) and sends the .zip on GitHub.
 */
object SkillPublish {
    /** In the .zip, beside the skill's files: what the gallery is told of it (INFO in its src/skill.ts). */
    const val INFO = "llamachat-skill.json"
    const val MIN_ABOUT = 20
    private const val MAX_NAME = 40
    private const val MAX_ZIP = 6_000_000

    /** What the gallery takes: text, and pictures. */
    private val TEXT = setOf("md", "txt", "csv", "json", "yaml", "yml", "toml", "xml", "html", "css", "js", "mjs", "ts", "py", "sh", "svg")
    private val PICTURES = setOf("png", "jpg", "jpeg", "webp", "gif")

    /** The skill whose copy the user is going over. */
    var reviewing by mutableStateOf<String?>(null)

    /** The copies are where the artifacts' are ([Publish.DIR]), under a name no artifact has. */
    fun home(skill: String) = "${Publish.DIR}/skill-$skill"
    private fun about(skill: String) = Files.local(home(skill) + ".about.json")

    /** The user's skill a model means by [name]. */
    fun find(name: String): Skill {
        val said = name.trim().trimStart('/')
        val all = Skills.list()
        return all.firstOrNull { it.name.equals(said, true) }
            ?: throw IllegalStateException("the user has no skill “$said”" + if (all.isEmpty()) "" else ". They have: ${all.joinToString { it.name }}")
    }

    /** Makes the copy, and tells the model what to do with it. */
    fun prepare(name: String): String {
        val s = find(name)
        if (s.author != null) throw IllegalStateException("“${s.name}” came from the gallery, by ${s.author}: only the user's own can be published")
        forget(s.name)
        Skills.files(s).forEach { (path, f) -> f.copyTo(File(Files.local(home(s.name)), path), overwrite = true) }
        about(s.name).writeText("{}")
        return "A copy of the skill “${s.name}” is in ${home(s.name)}: work only in it, the user's own stays as it is. Its files: ${files(s.name).joinToString()}.\n" +
            "1. Read every file. It goes to people who aren't the user: take out all that is theirs (names, their city, addresses, times, accounts, computers, keys, what they like) with edit_file, and have the skill ask for it, " +
            "or look it up, where it needs it. Tell the user what you took out.\n" +
            "2. Its SKILL.md starts with a name (lowercase words from a to z joined by hyphens, up to $MAX_NAME characters) and a description in one line (what it does and when to use it, at least $MIN_ABOUT characters). " +
            "Write it in English unless the user says otherwise, for a model that knows nothing of this user.\n" +
            "3. Call publish_skill with action ready. The user then reads it over and publishes it: you can't, so don't say it's published."
    }

    /** The model is done with the copy: checked, and the step's button then opens it for the user. */
    fun ready(name: String, category: String, changes: String): String {
        val s = find(name)
        if (!waiting(s.name)) throw IllegalStateException("there is no copy of “${s.name}” yet: call publish_skill with action copy first")
        val wrong = problems(text(s.name), files(s.name))
        if (wrong.isNotEmpty()) throw IllegalStateException("the copy in ${home(s.name)} can't go in the gallery yet: ${wrong.joinToString(" ")}")
        store(s.name, Publish.CATEGORIES.firstOrNull { it.equals(category.trim(), true) } ?: "Other", changes)
        return "Ready. The user reads it over with the button on this step, then publishes it."
    }

    /** Whether there is a copy to go over. */
    fun waiting(skill: String) = about(skill).isFile && Files.local(home(skill)).isDirectory

    /** Its category, and what's new in it. */
    fun said(skill: String): Pair<String, String> = runCatching { JSONObject(about(skill).readText()).let { it.optString("category") to it.optString("changes") } }.getOrDefault("" to "")

    fun store(skill: String, category: String, changes: String) =
        about(skill).writeText(JSONObject().put("category", category).put("changes", changes.replace(Regex("\\s+"), " ").trim().take(400)).toString())

    /** The copy's files, SKILL.md first. */
    fun files(skill: String): List<String> {
        val dir = Files.local(home(skill))
        return dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.map { it.relativeTo(dir).invariantSeparatorsPath }
            .sortedWith(compareBy({ it != "SKILL.md" }, { it })).toList()
    }

    fun text(skill: String, file: String = "SKILL.md"): String = Files.local("${home(skill)}/$file").takeIf { it.isFile }?.readText().orEmpty()

    fun isText(file: String) = file.substringAfterLast('.', "").lowercase() in TEXT

    /** Why the gallery wouldn't take it, as far as can be told here. */
    fun problems(main: String, files: List<String>): List<String> {
        val (name, description) = Skills.header(main)
        return listOfNotNull(
            "Its name should be lowercase words from a to z joined by hyphens, up to $MAX_NAME characters.".takeIf { name == null || name.length > MAX_NAME || !Gallery.isSlug(name) },
            "Its description should be one line of at least $MIN_ABOUT characters.".takeIf { (description?.length ?: 0) < MIN_ABOUT },
        ) + files.filter { !isText(it) && it.substringAfterLast('.', "").lowercase() !in PICTURES }.map { "$it: the gallery takes no files of this type." }
    }

    fun zip(skill: String, files: Set<String>): ByteArray {
        val name = Skills.header(text(skill)).first ?: throw IllegalStateException("its SKILL.md has no name")
        val (category, changes) = said(skill)
        val info = JSONObject().put("category", category).put("changes", changes).put("license", "MIT")
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(path: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry("$name/$path")); zip.write(bytes); zip.closeEntry() }
            put(INFO, info.toString().toByteArray())
            files(skill).filter { it in files }.forEach { put(it, Files.local("${home(skill)}/$it").readBytes()) }
        }
        if (out.size() > MAX_ZIP) throw IllegalStateException("it's ${Files.size(out.size().toLong())}, and the gallery takes up to ${Files.size(MAX_ZIP.toLong())}")
        return out.toByteArray()
    }

    /** Saves the .zip in Downloads; its name there. */
    suspend fun save(context: Context, skill: String, files: Set<String>): String = withContext(Dispatchers.IO) {
        Publish.toDownloads(context, "${Skills.header(text(skill)).first}.zip", zip(skill, files))
    }

    fun issue(name: String): Uri = Publish.issue("the skill $name", "skill.yml")

    fun forget(skill: String) {
        Files.local(home(skill)).deleteRecursively()
        about(skill).delete()
    }
}

/** A skill of the gallery, downloaded: what the user reads is what's added, or used. */
class ShownSkill(val name: String, val author: String, val description: String, val version: Int, val files: Map<String, ByteArray>)

/**
 * The gallery's skills. Its Install button opens the app at one (llamachat://skill/<name>), which is shown whole
 * ([SkillInstallView]). Once added it's a skill like any other, and only remembers where it came from. One can also be
 * used in a single chat ([use]), asked for there or from the same view: the same text is shown before.
 */
object SkillGallery {
    /** What's said wherever one can be added. */
    const val WARNING = "Your model will follow it with every tool you've turned on: your files, email, Termux. Someone else wrote it, so read it first."

    private val scope = MainScope()

    class Opening(val name: String) {
        /** Once it's here. */
        var skill by mutableStateOf<ShownSkill?>(null)
        /** The one of that name they have, theirs or from the gallery: adding this replaces it. */
        var have by mutableStateOf<Skill?>(null)
        var error by mutableStateOf<String?>(null)
        var busy by mutableStateOf(false)
        var done by mutableStateOf(false)

        val latest get() = have?.let { it.author != null && it.version >= (skill?.version ?: 0) } == true
    }

    var opening by mutableStateOf<Opening?>(null)
        private set

    private suspend fun get(name: String): ShownSkill = withContext(Dispatchers.IO) {
        val info = JSONObject(Gallery.get("s/$name/skill.json").decodeToString())
        val files = Files.unzip(Gallery.get("s/$name/skill.zip")).mapKeys { it.key.removePrefix("$name/") }
        val (called, about) = Skills.header(files["SKILL.md"]?.decodeToString() ?: throw IllegalStateException("it has no SKILL.md"))
        if (called != name) throw IllegalStateException("its name isn't the gallery's")
        ShownSkill(name, info.optString("author").replace(Regex("\\s+"), " ").trim().take(40), about.orEmpty(), info.getInt("version"), files)
    }

    /** The one a model means by [said], for the user to read before it's used. */
    suspend fun find(said: String): ShownSkill {
        val all = Gallery.load().filter { it.skill }
        return get(meant(all, said)?.slug ?: throw IllegalStateException("the gallery has no skill “${said.trim()}”" + if (all.isEmpty()) "" else ". It has: ${all.joinToString { it.id }}"))
    }

    /** Puts [s] in the files of the chat [chat], which it goes with, and gives what the model is told of it. The user said yes. */
    suspend fun use(s: ShownSkill, chat: String): String = withContext(Dispatchers.IO) {
        val folder = "${Files.CHATS}/$chat/skills/${s.name}"
        Files.delete(folder)
        s.files.forEach { (path, b) -> Files.writeBytes("$folder/$path", b) }
        val text = s.files.getValue("SKILL.md").decodeToString()
        "[The user runs a skill from the gallery in this chat, “${s.name}” by ${s.author}: they read it and said yes. It isn't among their own skills. Follow it now. " +
            "It's in $folder/SKILL.md" + (s.files.keys - "SKILL.md").sorted().let { if (it.isEmpty()) "" else ", with ${it.joinToString()} beside it" } + ".]\n" +
            text.take(MOST) + if (text.length > MOST) "\n[…the rest is in the file: read it before you start]" else ""
    }

    private const val MOST = 40_000

    /** A new chat that starts with [s]. */
    suspend fun chat(s: ShownSkill): Conversation = Conversation(Task.Chat).also { c ->
        c.persist = true
        c.send(Msg(Role.User, use(s, c.id), shown = "Use the gallery's skill “${s.name}”"))
    }

    fun open(name: String) {
        val o = Opening(name)
        opening = o
        scope.launch {
            try {
                val s = get(name)
                o.have = withContext(Dispatchers.IO) { installed(name) }
                o.skill = s
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                o.error = "Couldn't get it from the gallery: ${e.message ?: e}"
            }
        }
    }

    fun installed(name: String): Skill? = Skills.list().firstOrNull { it.name == name }

    /** The user said yes. */
    fun install(o: Opening) {
        val s = o.skill ?: return
        if (o.busy) return
        o.busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Skills.add(s.files, s.name, s.author to s.version) }
                o.done = true
                GalleryUpdates.changed()
            } catch (e: Exception) {
                o.error = "Couldn't add it: ${e.message ?: e}"
            } finally {
                o.busy = false
            }
        }
    }

    fun close() {
        opening = null
    }
}
