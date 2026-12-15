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
)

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
            )
        }
    }

    private fun store() {
        val a = JSONArray()
        list.forEach {
            a.put(
                JSONObject().put("id", it.id).put("name", it.name).put("icon", it.icon).put("color", it.color).put("source", it.source)
                    .put("entry", it.entry).put("version", it.version).put("latest", it.latest).put("updated", it.updated)
                    .put("allowed", JSONArray(it.allowed.sorted())).put("fullScreen", it.fullScreen)
                    .put("runs", JSONArray(it.runs.map { r -> JSONObject().put("at", r.at).put("ms", r.ms).put("ok", r.ok).put("text", r.text) })),
            )
        }
        val tmp = File(root, "index.json.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(index)
    }

    fun get(id: String) = list.firstOrNull { it.id == id }

    /** The artifact saved from the folder of [page] (a save_artifact card's), if any. */
    fun forPage(page: String): Artifact? = runCatching { sourceOf(Files.clean(page)).first }.getOrNull()?.let { s -> list.firstOrNull { it.source == s } }

    /** A page's folder and its path inside it; a page outside any folder is saved alone. */
    private fun sourceOf(page: String): Pair<String, String> =
        if ('/' in page) page.substringBeforeLast('/') to page.substringAfterLast('/') else page to page

    private fun dir(id: String, version: Int) = File(root, "$id/$version")

    fun versions(a: Artifact): List<Int> =
        File(root, a.id).listFiles()?.mapNotNull { it.name.toIntOrNull() }?.sortedDescending().orEmpty()

    /**
     * Saves [page]'s folder as it is now: a new artifact, or the next version of the one saved from that
     * folder. Returns it, and whether it's new. The copying is done off the main thread, the list on it.
     */
    suspend fun save(page: String, name: String, icon: String, color: String?): Pair<Artifact, Boolean> = withContext(Dispatchers.Main) {
        val p = Files.clean(page)
        if (!p.endsWith(".html", true) && !p.endsWith(".htm", true)) throw IllegalStateException("give the HTML page that opens first, like tasbih/index.html")
        if (!Files.exists(p)) throw IllegalStateException("there is no file “$p”: write it first")
        val (source, entry) = sourceOf(p)
        val from = Files.local(source)
        val old = list.firstOrNull { it.source == source }
        val id = old?.id ?: java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val version = (old?.latest ?: 0) + 1
        withContext(Dispatchers.IO) { copy(from, source, id, version) }
        val a = Artifact(
            id, name.trim().ifBlank { old?.name ?: source.substringAfterLast('/').substringBeforeLast('.') }.take(40),
            icon.trim().ifBlank { old?.icon ?: "" }.take(16),
            parseColor(color) ?: old?.color ?: palette(id),
            source, entry, version, version, System.currentTimeMillis(),
            old?.allowed ?: emptySet(), // like an app's permissions after an update
            old?.fullScreen ?: false,
            old?.runs ?: emptyList(),
        )
        list.removeAll { it.id == id }
        list.add(0, a)
        store()
        if (old != null) refreshShortcut(a)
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
        return save(EXAMPLE, "Flashcards", "🃏", "#6A1B9A").first
    }

    /** Switches to another kept version (back to an earlier one, or forward again). */
    fun use(a: Artifact, version: Int) {
        if (!dir(a.id, version).isDirectory) return
        val i = list.indexOfFirst { it.id == a.id }.takeIf { it >= 0 } ?: return
        list[i] = a.copy(version = version)
        store()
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
        File(root, a.id).deleteRecursively()
        list.removeAll { it.id == a.id }
        store()
        WebStorage.getInstance().deleteOrigin("https://${host(a)}")
        app.getSystemService(ShortcutManager::class.java).disableShortcuts(listOf(shortcutId(a)), "Deleted")
    }

    fun host(a: Artifact) = "${a.id}.$DOMAIN"

    fun url(a: Artifact) = "https://${host(a)}/" + a.entry.split('/').joinToString("/") { Uri.encode(it) }

    /** The artifact's answer for an address of its host (null for any other address). */
    fun serve(a: Artifact, url: Uri): WebResourceResponse? {
        if (url.host != host(a)) return null
        val base = dir(a.id, a.version)
        val path = url.path.orEmpty().trimStart('/').ifEmpty { a.entry }
        val f = File(base, path).let { if (it.isDirectory) File(it, "index.html") else it }
        if (!f.canonicalPath.startsWith(base.canonicalPath + File.separator) || !f.isFile) {
            return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, "Not found".byteInputStream())
        }
        return Files.response(f, Files.mime(f))
    }

    /** Opens it full screen, as a task of its own (the same one the home-screen icon opens). */
    fun open(context: Context, a: Artifact) = context.startActivity(intent(context, a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun intent(context: Context, a: Artifact) =
        Intent(Intent.ACTION_VIEW, Uri.parse("llamachat-artifact://${a.id}"), context, ArtifactActivity::class.java)

    private fun shortcutId(a: Artifact) = "artifact-${a.id}"

    private fun shortcut(context: Context, a: Artifact) =
        ShortcutInfo.Builder(context, shortcutId(a))
            .setShortLabel(a.name)
            .setIcon(Icon.createWithAdaptiveBitmap(icon(a, 432, adaptive = true)))
            .setIntent(intent(context, a))
            .build()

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

    private fun parseColor(s: String?): Int? =
        s?.trim()?.takeIf { Regex("^#?[0-9a-fA-F]{6}$").matches(it) }?.let { 0xFF000000.toInt() or it.removePrefix("#").toInt(16) }

    /** A color of its own when the model gives none. */
    private fun palette(id: String): Int {
        val colors = intArrayOf(0xFF3F51B5.toInt(), 0xFF00897B.toInt(), 0xFFE65100.toInt(), 0xFF6A1B9A.toInt(), 0xFF2E7D32.toInt(), 0xFFC62828.toInt(), 0xFF1565C0.toInt(), 0xFF4E342E.toInt())
        return colors[Math.floorMod(id.hashCode(), colors.size)]
    }
}
