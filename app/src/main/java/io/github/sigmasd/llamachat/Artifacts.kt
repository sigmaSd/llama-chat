package io.github.sigmasd.llamachat

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A small app the model made and the user keeps: a copy of its page's folder as it was when saved (one
 * per version), opened full screen ([ArtifactActivity]), with an icon that can go on the home screen.
 */
data class Artifact(
    val id: String,
    val name: String,
    /** An emoji, drawn on [color]. */
    val icon: String,
    val color: Int,
    /** The folder (or lone page) in the model's files it was saved from, where changes to it are made. */
    val source: String,
    /** The page that opens first, inside the folder. */
    val entry: String,
    /** The version in use (the user can go back to an earlier one). */
    val version: Int,
    val latest: Int,
    val updated: Long,
    /** Tools its page may use without asking each time ("Always for this page"). */
    val allowed: Set<String> = emptySet(),
    /** It opens with the status bar and the navigation buttons hidden (a swipe shows them for a moment). */
    val fullScreen: Boolean = false,
    /** Its page's last runs on its schedule ([PageRuns]), newest first. */
    val runs: List<PageRun> = emptyList(),
    /** Files in its folder its page wrote (llamachat.write), by path inside the folder: the user's data, left out when it's shared. */
    val data: Set<String> = emptySet(),
    /** It goes on when the user leaves it (music, a timer that rings); otherwise it's paused until they're back. */
    val background: Boolean = false,
    /** Someone else made it ([Outside]): its files are its own ([Artifacts.limits]), and it's held to [sites] unless [trusted]. */
    val outside: Boolean = false,
    /** The user lifted its limits. */
    val trusted: Boolean = false,
    /** The websites it may contact while limited. */
    val sites: Set<String> = emptySet(),
    /** The folder it was last saved from, when that isn't [source]. */
    val from: String = "",
    /** Its name in the gallery when it was installed from there ([Gallery]), and the version it had. */
    val gallery: String = "",
    val galleryVersion: Int = 0,
) {
    val limited get() = outside && !trusted
}

object Artifacts {
    private lateinit var app: Context
    private lateinit var root: File

    /** Newest first. */
    val list = mutableStateListOf<Artifact>()

    /** Each artifact is served at a host of its own under this, so its localStorage is its own. */
    private const val DOMAIN = "artifact.invalid"

    /** Versions kept of each artifact. */
    private const val KEEP = 10

    /** The most a page's folder may hold to be saved. */
    private const val MAX_SIZE = 20_000_000L

    fun init(context: Context) {
        app = context.applicationContext
        root = File(context.filesDir, "artifacts").apply { mkdirs() }
        load()
        offerShares()
    }

    private val index get() = File(root, "index.json")

    private fun load() {
        val a = runCatching { JSONArray(index.readText()) }.getOrNull() ?: return
        list.clear()
        for (i in 0 until a.length()) {
            val j = a.getJSONObject(i)
            list += Artifact(
                j.getString("id"), j.getString("name"), j.optString("icon"), j.optInt("color"), j.getString("source"),
                j.getString("entry"), j.getInt("version"), j.getInt("latest"), j.optLong("updated"),
                j.optJSONArray("allowed")?.let { l -> (0 until l.length()).map(l::getString).toSet() } ?: emptySet(),
                j.optBoolean("fullScreen"),
                j.optJSONArray("runs")?.let { l ->
                    (0 until l.length()).map { k -> l.getJSONObject(k).let { r -> PageRun(r.getLong("at"), r.optLong("ms"), r.optBoolean("ok"), r.optString("text")) } }
                } ?: emptyList(),
                j.optJSONArray("data")?.let { l -> (0 until l.length()).map(l::getString).toSet() } ?: emptySet(),
                j.optBoolean("background"),
                j.optBoolean("outside"), j.optBoolean("trusted"),
                j.optJSONArray("sites")?.let { l -> (0 until l.length()).map(l::getString).toSet() } ?: emptySet(),
                j.optString("from"), j.optString("gallery"), j.optInt("galleryVersion"),
            )
        }
    }

    private fun store() {
        val a = JSONArray()
        list.forEach {
            a.put(
                JSONObject().put("id", it.id).put("name", it.name).put("icon", it.icon).put("color", it.color).put("source", it.source)
                    .put("entry", it.entry).put("version", it.version).put("latest", it.latest).put("updated", it.updated)
                    .put("allowed", JSONArray(it.allowed.sorted())).put("fullScreen", it.fullScreen).put("background", it.background)
                    .put("runs", JSONArray(it.runs.map { r -> JSONObject().put("at", r.at).put("ms", r.ms).put("ok", r.ok).put("text", r.text) }))
                    .put("data", JSONArray(it.data.sorted()))
                    .put("outside", it.outside).put("trusted", it.trusted).put("sites", JSONArray(it.sites.sorted())).put("from", it.from)
                    .put("gallery", it.gallery).put("galleryVersion", it.galleryVersion),
            )
        }
        val tmp = File(root, "index.json.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(index)
    }

    fun get(id: String) = list.firstOrNull { it.id == id }

    /** The artifact saved from the folder of [page] (a save_artifact card's), if any. */
    fun forPage(page: String): Artifact? = runCatching { sourceOf(Files.clean(page)).first }.getOrNull()?.let(::savedFrom)

    private fun savedFrom(folder: String) = list.firstOrNull { it.source == folder } ?: list.firstOrNull { it.from == folder }

    /** What its page is held to, by the artifact as it is now; null for one the user's model made. */
    fun limits(a: Artifact): Limits? = (get(a.id) ?: a).let { if (it.outside) Limits("${Outside.DIR}/${it.id}", sites = it.sites, trusted = it.trusted) else null }

    /** Whether [page] (about to be saved) came from someone else: shared here, or mostly copied from what was. Reads files. */
    private fun outside(page: String, old: Artifact?): Boolean {
        val (source) = sourceOf(page)
        if (Outside.root(page) != null) return true
        // (saved before from this copy)
        if (old?.outside == true) return true
        val theirs = listOf(Files.CHATS, Outside.DIR, "mail").map(Files::local).filter { it.isDirectory }.flatMap(Outside::code)
        if (theirs.isEmpty()) return false
        return Outside.copied(Outside.code(Files.local(source)), theirs, old?.let { Outside.code(dir(it.id, it.version)) }.orEmpty())
    }

    /** What the user is asked before [page] is saved: for one from someone else, when it's new or wants more websites. */
    suspend fun install(page: String, name: String, update: String?): Install? {
        val p = Files.clean(page)
        val (source) = sourceOf(p)
        val old = update?.takeIf { it.isNotBlank() }?.let(::find) ?: savedFrom(source)
        return withContext(Dispatchers.IO) {
            if (!Files.exists(p) || !outside(p, old)) return@withContext null
            val root = Outside.root(p).orEmpty()
            val sites = Outside.sites((Outside.code(Files.local(source)) + root.takeIf { it.isNotEmpty() }?.let(Outside::info)?.optJSONArray("sites").siteList()).joinToString("\n"))
            // The user's model changing one they have isn't a new version from that person, unless it's a copy of one.
            val shared = Outside.root(p) != null && !root.startsWith(Outside.DIR + "/")
            val theirs = old == null || !old.outside || shared ||
                Outside.copied(Outside.code(Files.local(source)), listOf(Files.CHATS, "mail").map(Files::local).filter { it.isDirectory }.flatMap(Outside::code), Outside.code(dir(old.id, old.version)))
            val more = if (old?.outside == true) sites - old.sites else sites
            if (!theirs && (old?.trusted == true || more.isEmpty())) null
            else Install(name.trim().ifBlank { old?.name ?: source.substringAfterLast('/') }.take(40), old != null, theirs, if (theirs) sites else more)
        }
    }

    private fun JSONArray?.siteList(): List<String> = this?.let { l -> (0 until minOf(l.length(), 100)).map { "https://${l.optString(it)} " } }.orEmpty()

    /** A page's folder and its path inside it; a page outside any folder is saved alone, as is one shared here without a folder of its own. */
    private fun sourceOf(page: String): Pair<String, String> =
        if (Outside.root(page) == "") page to page.substringAfterLast('/')
        else if ('/' in page) page.substringBeforeLast('/') to page.substringAfterLast('/') else page to page

    private fun dir(id: String, version: Int) = File(root, "$id/$version")

    /** The files of the version in use. */
    fun folder(a: Artifact): File = dir(a.id, a.version)

    fun versions(a: Artifact): List<Int> =
        File(root, a.id).listFiles()?.mapNotNull { it.name.toIntOrNull() }?.sortedDescending().orEmpty()

    /** The one artifact called [wanted] (its id, its name, or part of it), or an error that says which there are. */
    fun find(wanted: String): Artifact {
        val w = wanted.trim()
        if (w.isEmpty()) throw IllegalStateException("give the artifact's name, as list gives it")
        list.firstOrNull { it.id == w }?.let { return it }
        val named = list.filter { it.name.equals(w, true) }.ifEmpty { list.filter { it.name.contains(w, true) || w.contains(it.name, true) } }
        return named.singleOrNull() ?: throw IllegalStateException(
            if (named.size > 1) "several artifacts are called “$w”: give one's id (" + named.joinToString { "${it.id}, saved ${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ENGLISH).format(java.util.Date(it.updated))}" } + ")"
            else "no artifact is called “$w”: the user's are " + list.joinToString { "“${it.name}”" }.ifEmpty { "none" },
        )
    }

    /**
     * Saves [page]'s folder as it is now: a new artifact, or the next version of the one saved from that
     * folder, or with [update] (its name or id) the next version of that one, from wherever the page is (one
     * shared into a chat, say). Returns it, and whether it's new. The copying is done off the main thread, the list on it.
     * One from someone else goes to a folder of its own under [Outside.DIR], and is limited to the websites of
     * [install], which the user said yes to.
     */
    suspend fun save(page: String, name: String, icon: String, color: String?, update: String? = null, install: Install? = null, example: Boolean = false): Pair<Artifact, Boolean> = withContext(Dispatchers.Main) {
        val p = Files.clean(page)
        if (!p.endsWith(".html", true) && !p.endsWith(".htm", true)) throw IllegalStateException("give the HTML page that opens first, like tasbih/index.html")
        if (!Files.exists(p)) throw IllegalStateException("there is no file “$p”: write it first")
        if (Publish.of(p) != null) throw IllegalStateException("that's the clean copy for the gallery: publish_artifact is next")
        val (pageSource, entry) = sourceOf(p)
        val from = Files.local(pageSource)
        val old = update?.takeIf { it.isNotBlank() }?.let(::find) ?: savedFrom(pageSource)
        val outside = !example && withContext(Dispatchers.IO) { outside(p, old) }
        // An update keeps the folder where its changes are made, and gets the new files there too (data its page
        // wrote there stays), so a later change starts from this version. A lone page can't hold a folder: it moves.
        val id = old?.id ?: java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val source = when {
            outside && old?.outside != true -> {
                // The folder its page knows: the zip says which, or it's that of the user's version, or of the copy.
                val folder = Outside.root(p).orEmpty().let { r -> if (r.isEmpty()) "" else Outside.folder(Outside.info(r)) }
                    .ifEmpty { old?.source?.takeIf { it != old.entry && Outside.root(it) == null }.orEmpty() }
                    .ifEmpty { pageSource.takeIf { it != entry && Outside.root(it) == null && Outside.root(p) == null }.orEmpty() }
                listOf(Outside.DIR, id, folder).filter { it.isNotEmpty() }.joinToString("/")
            }
            old != null && old.source != pageSource && old.source != old.entry -> old.source
            else -> pageSource
        }
        val version = (old?.latest ?: 0) + 1
        withContext(Dispatchers.IO) {
            copy(from, pageSource, id, version)
            if (source != pageSource) {
                val to = Files.local(source)
                // The user's own artifact, updated by someone else's version: what its page kept goes along.
                if (outside && old != null && !old.outside && old.source != old.entry) {
                    old.data.forEach { d -> File(Files.local(old.source), d).takeIf { it.isFile }?.copyTo(File(to, d), overwrite = true) }
                }
                if (from.isDirectory) from.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { it.copyTo(File(to, it.relativeTo(from).path), overwrite = true) }
                else from.copyTo(File(to, from.name), overwrite = true)
            }
        }
        if (source != pageSource) Files.refresh()
        val a = Artifact(
            id, name.trim().ifBlank { old?.name ?: source.substringAfterLast('/').substringBeforeLast('.') }.take(40),
            icon.trim().ifBlank { old?.icon ?: "" }.take(16),
            parseColor(color) ?: old?.color ?: palette(id),
            source, entry, version, version, System.currentTimeMillis(),
            if (outside && old?.outside != true) emptySet() else old?.allowed ?: emptySet(), // like an app's permissions after an update
            old?.fullScreen ?: false,
            old?.runs ?: emptyList(),
            old?.data ?: emptySet(),
            old?.background ?: false,
            outside,
            // Lifted limits hold for the user's own changes to it, not for the next version someone sends.
            old?.trusted == true && install?.fresh != true,
            if (outside) old?.takeIf { it.outside }?.sites.orEmpty() + install?.sites.orEmpty() else emptySet(),
            if (source != pageSource) pageSource else old?.from.orEmpty(),
            old?.gallery.orEmpty(), old?.galleryVersion ?: 0,
        )
        list.removeAll { it.id == id }
        list.add(0, a)
        store()
        if (old != null) refreshShortcut(a)
        offerShares()
        a to (old == null)
    }

    /** Copies the folder (or lone page) [from] as version [version], and drops the oldest. */
    private fun copy(from: File, source: String, id: String, version: Int) {
        val size = if (from.isDirectory) from.walkTopDown().filter { it.isFile }.sumOf { it.length() } else from.length()
        if (size > MAX_SIZE) throw IllegalStateException("$source holds ${Files.size(size)}: keep the app in a folder of its own")
        val to = dir(id, version)
        to.deleteRecursively()
        if (from.isDirectory) {
            from.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { it.copyTo(File(to, it.relativeTo(from).path), overwrite = true) }
        } else {
            from.copyTo(File(to, from.name), overwrite = true)
        }
        // The oldest versions go.
        File(root, id).listFiles()?.filter { (it.name.toIntOrNull() ?: Int.MAX_VALUE) <= version - KEEP }?.forEach { it.deleteRecursively() }
    }

    /** The example that comes with the app: flashcards your model writes on any topic (llamachat.ask). */
    const val EXAMPLE = "examples/flashcards/index.html"

    /** Shown on the Artifacts screen while the example isn't there. */
    val hasExample get() = forPage(EXAMPLE) != null

    /**
     * Adds the example: its page goes into the model's files (where "Change with Llama Chat" changes it, and
     * its decks are kept), then it's saved like any artifact.
     */
    suspend fun addExample(): Artifact {
        withContext(Dispatchers.IO) {
            val page = app.assets.open(EXAMPLE).use { it.readBytes().decodeToString() }
            Files.write(EXAMPLE, page)
        }
        return save(EXAMPLE, "Flashcards", "🃏", "#6A1B9A", example = true).first
    }

    /** Switches to another kept version (back to an earlier one, or forward again). */
    fun use(a: Artifact, version: Int) {
        if (!dir(a.id, version).isDirectory) return
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = a.copy(version = version)
        store()
        offerShares()
    }

    /** Its page may use [tool] without asking ([allow] false: it asks again). */
    fun allow(a: Artifact, tool: String, allow: Boolean = true) {
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        val now = list[i]
        list[i] = now.copy(allowed = if (allow) now.allowed + tool else now.allowed - tool)
        store()
    }

    fun setFullScreen(a: Artifact, on: Boolean) {
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(fullScreen = on)
        store()
    }

    /** Lifts the limits of one from someone else, or puts them back (it then asks for everything again). */
    fun trust(a: Artifact, on: Boolean) {
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(trusted = on, allowed = if (on) list[i].allowed else emptySet())
        store()
    }

    /** It came from the gallery, as [slug]'s [version]. */
    fun fromGallery(a: Artifact, slug: String, version: Int) {
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(gallery = slug, galleryVersion = version)
        store()
    }

    /** Its page may contact [site] while limited ([allow] false: no more). */
    fun allowSite(a: Artifact, site: String, allow: Boolean = true) {
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(sites = if (allow) list[i].sites + site else list[i].sites - site)
        store()
    }

    fun setBackground(a: Artifact, on: Boolean) {
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(background = on)
        store()
    }

    /** Its page wrote [path] (llamachat.write): if that's in its folder, it's the user's data from now on. Called off the main thread. */
    fun wrote(id: String, path: String) {
        val a = get(id) ?: return
        if (a.source == a.entry) return
        val rel = Files.clean(path).takeIf { it.startsWith(a.source + "/") }?.removePrefix(a.source + "/") ?: return
        if (rel in a.data) return
        Handler(Looper.getMainLooper()).post {
            val i = list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return@post
            list[i] = list[i].copy(data = list[i].data + rel)
            store()
        }
    }

    /** The files of the version in use, by path inside its folder, and whether each is data its page wrote (left out by default). */
    fun shareFiles(a: Artifact): List<Pair<String, Boolean>> {
        val dir = dir(a.id, a.version)
        return dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.sorted()
            .map { it to (it in a.data) }.toList()
    }

    /** What a shared zip says of the artifact in it, beside its files: its name, icon, color and first page. */
    const val SHARED_INFO = "llamachat-artifact.json"

    /**
     * Shares the version in use as <name>.zip through the share sheet: the [files] chosen (by path inside its
     * folder), in a folder of its own, with [SHARED_INFO]. Nothing it kept elsewhere goes (localStorage, its
     * reminders, its wake, the tools it may use).
     */
    fun share(context: Context, a: Artifact, files: Set<String>) {
        val dir = dir(a.id, a.version)
        val top = a.name.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(40).ifEmpty { "artifact" }
        val out = File(context.cacheDir, "exports").apply { deleteRecursively(); mkdirs() }.resolve("$top.zip")
        val chosen = files.sorted().mapNotNull { rel ->
            File(dir, rel).takeIf { it.isFile && it.canonicalPath.startsWith(dir.canonicalPath + File.separator) }?.let { rel to it }
        }
        val info = JSONObject().put("name", a.name).put("icon", a.icon).put("color", "#%06x".format(a.color and 0xffffff)).put("page", a.entry)
            // Where it's installed: the folder its page keeps its files in, and the websites to ask about.
            .put("folder", if (a.source == a.entry) "" else Outside.plain(a.source.removePrefix("${Outside.DIR}/${a.id}").trimStart('/')))
            .put("sites", JSONArray((a.sites + Outside.sites(Outside.code(dir).joinToString("\n"))).sorted()))
        out.outputStream().use { writeArtifactZip(it, top, chosen, info) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", out)
        val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share ${a.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Keeps a run of its page, with the few before it. */
    fun logRun(id: String, run: PageRun) {
        val i = list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(runs = (listOf(run) + list[i].runs).take(10))
        store()
    }

    /** A notification from its page (`llamachat.notify`), which opens it. */
    fun notify(a: Artifact, title: String, text: String) =
        Schedules.notify(Schedules.CHANNEL_REMINDERS, (a.id + System.nanoTime()).hashCode(), title.ifBlank { a.name }, text, intent(app, a))

    /**
     * Before the model changes it: its folder in the files holds the version in use (it may have been
     * deleted, or be ahead of an earlier version the user went back to).
     */
    fun prepareChange(a: Artifact) {
        val to = Files.local(a.source)
        if (to.exists() && a.version == a.latest) return
        val from = dir(a.id, a.version)
        if (a.source == a.entry) {
            // A lone page.
            Files.write(a.source, File(from, a.entry).readText())
        } else {
            // Copied over, not replacing it: data the app wrote there since stays.
            from.copyRecursively(to, overwrite = true)
            Files.refresh()
        }
    }

    /** Deletes it, its versions and what it kept in its own storage; its folder in the files stays. */
    fun delete(a: Artifact) {
        Schedules.forgetPage(a.id)
        Publish.forget(a.id)
        File(root, a.id).deleteRecursively()
        list.removeAll { it.id == a.id }
        store()
        WebStorage.getInstance().deleteOrigin("https://${host(a)}")
        app.getSystemService(ShortcutManager::class.java).disableShortcuts(listOf(shortcutId(a)), "Deleted")
        offerShares()
    }

    private val accepts = java.util.concurrent.ConcurrentHashMap<String, Accepts>()

    /** What the version in use takes from other apps' share buttons. */
    fun accepts(a: Artifact): Accepts = accepts.getOrPut("${a.id}/${a.version}/${a.updated}") {
        val dir = dir(a.id, a.version)
        runCatching { Accepts.of(File(dir, a.entry).readText()) { Outside.code(dir) } }.getOrDefault(Accepts(emptySet()))
    }

    /** Puts the artifacts that take something in Android's share menu (which picks the ones it shows), the newest first. */
    private fun offerShares() {
        val now = list.toList()
        shortcuts.execute {
            runCatching {
                val sm = app.getSystemService(ShortcutManager::class.java)
                val some = now.filter { !accepts(it).nothing }.take(minOf(sm.maxShortcutCountPerActivity, MAX_OFFERED))
                if (some.isNotEmpty() || sm.dynamicShortcuts.isNotEmpty()) sm.dynamicShortcuts = some.mapIndexed { i, a -> shortcut(app, a, i) }
            }
        }
    }

    /** One at a time, in order: drawing the icons takes a moment. */
    private val shortcuts = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** The most artifacts offered in the share menu. */
    private const val MAX_OFFERED = 10

    /** The artifact picked in Android's share menu, for a share that came with [shortcut]'s id. */
    fun ofShortcut(shortcut: String?): Artifact? = shortcut?.let { s -> list.firstOrNull { shortcutId(it) == s } }

    /** Something was shared to it: Android's menu puts it higher next time. */
    fun shared(a: Artifact) {
        runCatching { app.getSystemService(ShortcutManager::class.java).reportShortcutUsed(shortcutId(a)) }
    }

    fun host(a: Artifact) = "${a.id}.$DOMAIN"

    fun url(a: Artifact) = "https://${host(a)}/" + a.entry.split('/').joinToString("/") { Uri.encode(it) }

    /**
     * What its WebView gets for [url]: its own files and the storage's (only its folder's, for one from someone
     * else), or null to let the request out to the web.
     */
    fun answer(a: Artifact, url: Uri): WebResourceResponse? {
        serve(a, url)?.let { return it }
        val l = limits(a)
        if (url.host == Files.HOST) return Files.serve(url.toString(), l)
        return if (l == null || l.lets(url.toString())) null else Files.refused()
    }

    /** The artifact's answer for an address of its host (null for any other address). */
    private fun serve(a: Artifact, url: Uri): WebResourceResponse? {
        if (url.host != host(a)) return null
        val base = dir(a.id, a.version)
        val path = url.path.orEmpty().trimStart('/').ifEmpty { a.entry }
        Shares.serve(a.id, path, limits(a))?.let { return it }
        val f = File(base, path).let { if (it.isDirectory) File(it, "index.html") else it }
        if (!f.canonicalPath.startsWith(base.canonicalPath + File.separator) || !f.isFile) {
            return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, "Not found".byteInputStream())
        }
        return Files.response(f, Files.mime(f), limits(a))
    }

    /** Opens it full screen, as a task of its own (the same one the home-screen icon opens). */
    fun open(context: Context, a: Artifact) = context.startActivity(intent(context, a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun intent(context: Context, a: Artifact) =
        Intent(Intent.ACTION_VIEW, Uri.parse("llamachat-artifact://${a.id}"), context, ArtifactActivity::class.java)

    private fun shortcutId(a: Artifact) = "artifact-${a.id}"

    private fun shortcut(context: Context, a: Artifact, rank: Int = 0) =
        ShortcutInfo.Builder(context, shortcutId(a))
            .setShortLabel(a.name)
            .setIcon(Icon.createWithAdaptiveBitmap(icon(a, 432, adaptive = true)))
            .setIntent(intent(context, a))
            .setCategories(accepts(a).categories)
            .setLongLived(true) // (the share menu wants it)
            .setRank(rank)
            .build()

    /** Whether it has an icon on the home screen. */
    fun pinned(context: Context, a: Artifact) =
        runCatching { context.getSystemService(ShortcutManager::class.java).pinnedShortcuts.any { it.id == shortcutId(a) } }.getOrDefault(false)

    /**
     * Asks the launcher to put its icon on the home screen (Android, and on some phones its maker, ask the
     * user first). [added] is called once the icon is there. A request the phone drops says nothing (a
     * Xiaomi without the permission for home-screen icons), so [noAnswer] is called when none came in time.
     */
    fun pin(context: Context, a: Artifact, added: () -> Unit, noAnswer: () -> Unit) {
        val sm = context.getSystemService(ShortcutManager::class.java)
        if (!sm.isRequestPinShortcutSupported) return noAnswer()
        val main = Handler(Looper.getMainLooper())
        val app = context.applicationContext
        val action = "${context.packageName}.PINNED.${a.id}"
        var answered = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                answered = true
                runCatching { app.unregisterReceiver(this) }
                added()
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val callback = PendingIntent.getBroadcast(context, a.id.hashCode(), Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (!sm.requestPinShortcut(shortcut(context, a), callback.intentSender)) {
            runCatching { app.unregisterReceiver(receiver) }
            return noAnswer()
        }
        // Time for the phone's questions; a late yes still counts, for a while.
        main.postDelayed({ if (!answered) noAnswer() }, 15_000)
        main.postDelayed({ if (!answered) runCatching { app.unregisterReceiver(receiver) } }, 120_000)
    }

    /** Where the user allows home-screen icons: Xiaomi's page of other permissions, else the app's settings. */
    fun openShortcutSettings(context: Context) {
        val pkg = context.packageName
        val tries = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity").putExtra("extra_pkgname", pkg),
            Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", pkg),
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")),
        )
        for (i in tries) {
            try {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
    }

    /** A new name or icon reaches the home screen too. */
    private fun refreshShortcut(a: Artifact) {
        val sm = app.getSystemService(ShortcutManager::class.java)
        if (sm.pinnedShortcuts.any { it.id == shortcutId(a) }) runCatching { sm.updateShortcuts(listOf(shortcut(app, a))) }
    }

    /**
     * Its icon: the emoji (or the name's first letter) on its color. An adaptive icon keeps it inside the
     * middle two thirds, which every launcher's mask leaves whole.
     */
    fun icon(a: Artifact, size: Int, adaptive: Boolean = false): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(a.color)
        val glyph = a.icon.ifBlank { a.name.take(1).uppercase() }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size * (if (adaptive) 0.34f else 0.5f)
            textAlign = Paint.Align.CENTER
            color = android.graphics.Color.WHITE
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val y = size / 2f - (p.descent() + p.ascent()) / 2
        c.drawText(glyph, size / 2f, y, p)
        return b
    }

    /** One that isn't installed yet, for its icon. */
    fun preview(name: String, icon: String, color: String) = Artifact("", name, icon, parseColor(color) ?: palette(name), "", "", 0, 0, 0)

    private fun parseColor(s: String?): Int? =
        s?.trim()?.takeIf { Regex("^#?[0-9a-fA-F]{6}$").matches(it) }?.let { 0xFF000000.toInt() or it.removePrefix("#").toInt(16) }

    /** A color of its own when the model gives none. */
    private fun palette(id: String): Int {
        val colors = intArrayOf(0xFF3F51B5.toInt(), 0xFF00897B.toInt(), 0xFFE65100.toInt(), 0xFF6A1B9A.toInt(), 0xFF2E7D32.toInt(), 0xFFC62828.toInt(), 0xFF1565C0.toInt(), 0xFF4E342E.toInt())
        return colors[Math.floorMod(id.hashCode(), colors.size)]
    }
}

/** A shared artifact's zip: its [files] (path inside its folder, and the file) in folder [top], with [info] as [Artifacts.SHARED_INFO]. */
fun writeArtifactZip(out: java.io.OutputStream, top: String, files: List<Pair<String, File>>, info: JSONObject, more: Map<String, ByteArray> = emptyMap()) {
    java.util.zip.ZipOutputStream(out).use { zip ->
        for ((rel, f) in files) {
            zip.putNextEntry(java.util.zip.ZipEntry("$top/$rel"))
            f.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        for ((rel, bytes) in more) {
            zip.putNextEntry(java.util.zip.ZipEntry("$top/$rel"))
            zip.write(bytes)
            zip.closeEntry()
        }
        zip.putNextEntry(java.util.zip.ZipEntry("$top/${Artifacts.SHARED_INFO}"))
        zip.write(info.toString(2).toByteArray())
        zip.closeEntry()
    }
}
