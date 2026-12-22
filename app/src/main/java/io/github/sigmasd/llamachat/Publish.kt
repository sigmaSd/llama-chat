package io.github.sigmasd.llamachat

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.WebStorage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** An artifact on its way to the gallery ([Publish]): what its author's model wrote of it, for the user to go over. */
data class Draft(
    val id: String,
    val page: String,
    /** The clean copy's files as it was made, by path inside its folder. */
    val made: List<String>,
    val name: String,
    val description: String = "",
    val category: String = "",
    val changes: String = "",
    /** The screenshots chosen, by number; every one taken is kept until it's published. */
    val shots: List<Int> = emptyList(),
)

/**
 * Publishing an artifact in the gallery ([Gallery]). The model does the work in a clean copy of it, kept apart
 * from the user's own: none of their data is in it, its page can't reach any, and only what is seen in it can
 * become a screenshot. Then the user goes over all of it ([PublishView]) and sends the .zip themselves, attached
 * to an issue on GitHub, where it's checked and read before it's published.
 */
object Publish {
    /** The clean copies: .publish/<artifact's id>/<its folder>/, its [Draft] beside it as <id>.json, and <id>.shots/. */
    const val DIR = ".publish"

    val CATEGORIES = listOf("Games", "Health", "Learning", "Money", "Productivity", "Religion", "Tools", "Other")
    const val MAX_SHOTS = 4
    const val MIN_ABOUT = 20
    const val MAX_ABOUT = 600
    private const val MAX_ZIP = 6_000_000

    /** In the .zip, beside the artifact's files: its pictures. */
    const val SHOTS = "llamachat-screenshots/"

    /** The draft the user is going over. */
    var reviewing by mutableStateOf<String?>(null)

    /** The artifact whose clean copy [path] is in, or null. */
    fun of(path: String): String? = path.split('/').takeIf { it.size > 2 && it[0] == DIR }?.get(1)

    fun folder(a: Artifact) = if (a.source == a.entry) "" else Outside.plain(a.source)

    private fun root(id: String) = "$DIR/$id"
    private fun home(a: Artifact) = listOf(root(a.id), folder(a)).filter { it.isNotEmpty() }.joinToString("/")

    /** Makes the clean copy, and tells the model what to do with it. */
    suspend fun prepare(a: Artifact): String {
        if (a.outside) throw IllegalStateException("“${a.name}” is from someone else: only what the user made with a model of theirs can be published")
        val made = withContext(Dispatchers.IO) {
            forget(a.id)
            val from = Artifacts.folder(a)
            val files = Artifacts.shareFiles(a).filter { !it.second }.map { it.first }
            files.forEach { File(from, it).copyTo(File(Files.local(home(a)), it), overwrite = true) }
            files
        }
        // What an earlier copy's page kept in its own storage.
        withContext(Dispatchers.Main) { WebStorage.getInstance().deleteOrigin("https://${Files.PUBLISH_HOST}") }
        store(Draft(a.id, a.entry, made, a.name))
        val page = "${home(a)}/${a.entry}"
        return "A clean copy of “${a.name}” is in ${home(a)}, with none of the user's data: work only in it. Its page is $page.\n" +
            "1. Read its code. Personal details in it (names, medicines, addresses, amounts, keys): take them out of the copy with edit_file, and tell the user what you took out. " +
            "A script or style loaded from a website isn't accepted: put it in the copy.\n" +
            "2. Fill it with made-up data that looks real (two weeks of entries, say): use the page (open_page, browser_click, browser_type), or write the files its code reads " +
            "(its llamachat.read(\"x\") is ${root(a.id)}/x), then open it again. Invent everything: nothing you know of the user goes in.\n" +
            "3. Take 2 or 3 screenshots of its best views with browser_screenshot: each one taken in the copy is kept, with a number. Look at them, and take again any that is empty, cut or broken.\n" +
            "4. Call publish_artifact with the text and the screenshots' numbers. The user then goes over everything and publishes it: you can't, so don't say it's published."
    }

    /** Keeps a [picture] (a data URL) of the clean copy at [path]; its number, or null when it's of something else. */
    suspend fun keep(path: String?, picture: String): Int? = withContext(Dispatchers.IO) {
        val id = path?.let(::of)?.takeIf { draft(it) != null } ?: return@withContext null
        add(id, picture)
    }

    /** One more screenshot (a data URL), of the user's choosing too; its number. */
    suspend fun add(id: String, picture: String): Int = withContext(Dispatchers.IO) {
        val n = (taken(id).maxOrNull() ?: 0) + 1
        Files.local("${root(id)}.shots/$n.jpg").apply { parentFile?.mkdirs() }.writeBytes(Base64.decode(picture.substringAfter(','), Base64.DEFAULT))
        n
    }

    fun taken(id: String): List<Int> = Files.local("${root(id)}.shots").list()?.mapNotNull { it.removeSuffix(".jpg").toIntOrNull() }?.sorted().orEmpty()

    fun shot(id: String, n: Int): File = Files.local("${root(id)}.shots/$n.jpg")

    /** The model's text and choice of screenshots, checked; the card's button then opens it for the user. */
    fun ready(a: Artifact, name: String, description: String, category: String, changes: String, chosen: List<Int>): String {
        val d = draft(a.id) ?: throw IllegalStateException("there is no clean copy of “${a.name}” yet: call artifacts with action publish first")
        val about = line(description)
        if (about.length < MIN_ABOUT) throw IllegalStateException("give a description of one to three sentences: what it does, and for whom")
        val there = taken(a.id)
        val gone = chosen.filter { it !in there }
        if (gone.isNotEmpty()) throw IllegalStateException("there is no screenshot ${gone.joinToString()}: " + if (there.isEmpty()) "none was taken in the clean copy yet" else "those kept are ${there.joinToString()}")
        store(
            d.copy(
                name = line(name).ifEmpty { a.name }.take(40), description = about.take(MAX_ABOUT), changes = line(changes).take(400),
                category = CATEGORIES.firstOrNull { it.equals(category.trim(), true) } ?: "Other", shots = chosen.ifEmpty { there }.distinct().take(MAX_SHOTS),
            ),
        )
        return "Ready. The user goes over it with the button on this step, then publishes it." +
            (if (there.isEmpty()) " It has no screenshot, and needs one: take some in the clean copy, or tell the user to add theirs there." else "")
    }

    private fun line(s: String) = s.replace(Regex("\\s+"), " ").trim()

    fun draft(id: String): Draft? = Files.text("${root(id)}.json")?.let {
        runCatching {
            val j = JSONObject(it)
            fun <T> list(key: String, one: (JSONArray, Int) -> T) = j.getJSONArray(key).let { l -> (0 until l.length()).map { i -> one(l, i) } }
            Draft(id, j.getString("page"), list("made", JSONArray::getString), j.getString("name"), j.optString("description"), j.optString("category"), j.optString("changes"), list("shots", JSONArray::getInt))
        }.getOrNull()
    }

    fun store(d: Draft) {
        val j = JSONObject().put("page", d.page).put("made", JSONArray(d.made)).put("name", d.name).put("description", d.description)
            .put("category", d.category).put("changes", d.changes).put("shots", JSONArray(d.shots))
        Files.local("${root(d.id)}.json").apply { parentFile?.mkdirs() }.writeText(j.toString())
    }

    /** The clean copy, its draft and its screenshots go. */
    fun forget(id: String) = listOf("", ".json", ".shots").forEach { Files.local(root(id) + it).deleteRecursively() }

    /**
     * The copy's files, and whether each is published unless the user says otherwise: what the artifact is made of,
     * and code or pictures the model added; not the data it made up for the screenshots.
     */
    fun files(a: Artifact): List<Pair<String, Boolean>> {
        val d = draft(a.id) ?: return emptyList()
        val dir = Files.local(home(a))
        return dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.map { it.relativeTo(dir).invariantSeparatorsPath }.sorted()
            .map { it to (it in d.made || it.substringAfterLast('.').lowercase() !in setOf("json", "txt", "csv", "md")) }.toList()
    }

    /** The websites and tools in the copy's code, as the gallery will show them. */
    fun sites(a: Artifact): List<String> = Outside.sites(Outside.code(Files.local(home(a))).joinToString("\n")).sorted()

    fun zip(a: Artifact, d: Draft, files: Set<String>): ByteArray {
        val dir = Files.local(home(a))
        val info = JSONObject().put("name", d.name).put("icon", a.icon).put("color", "#%06x".format(a.color and 0xffffff)).put("page", d.page)
            .put("folder", folder(a)).put("sites", JSONArray(sites(a))).put("description", d.description).put("category", d.category)
            .put("changes", d.changes).put("license", "MIT")
        val all = files.sorted().map { it to File(dir, it) } + d.shots.mapIndexed { i, n -> "$SHOTS${i + 1}.jpg" to shot(d.id, n) }
        val out = ByteArrayOutputStream()
        writeArtifactZip(out, fileName(d.name), all, info)
        if (out.size() > MAX_ZIP) throw IllegalStateException("it's ${Files.size(out.size().toLong())}, and the gallery takes up to ${Files.size(MAX_ZIP.toLong())}")
        return out.toByteArray()
    }

    private fun fileName(name: String) = name.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(40).ifEmpty { "artifact" }

    /** Saves the .zip in the phone's Downloads, where GitHub's page picks it up; its name there. */
    suspend fun save(context: Context, a: Artifact, d: Draft, files: Set<String>): String = withContext(Dispatchers.IO) {
        val bytes = zip(a, d, files)
        val name = "${fileName(d.name)}.zip"
        val r = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("the phone didn't let it be saved")
        (r.openOutputStream(uri) ?: throw IllegalStateException("the phone didn't let it be saved")).use { it.write(bytes) }
        // (one of that name may be there already: Android then calls it "Water (1).zip")
        r.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
    }

    /** GitHub's page to send it: an issue from the gallery's template, which asks for the .zip. */
    fun issue(name: String): Uri = Uri.parse("${Gallery.REPO}/issues/new").buildUpon().appendQueryParameter("template", "publish.yml").appendQueryParameter("title", "Publish $name").build()
}
