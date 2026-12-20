package io.github.sigmasd.llamachat

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What a backup holds, from its [Backup.INFO]. */
data class BackupInfo(
    val created: Long,
    val version: String,
    val artifacts: Int,
    val chats: Int,
    val skills: Int,
    val reminders: Int,
    val tasks: Int,
) {
    fun text() = listOfNotNull(
        count(artifacts, "artifact"), count(chats, "chat"), count(skills, "skill"), count(reminders, "reminder"), count(tasks, "scheduled task"),
    ).joinToString(", ").ifEmpty { "nothing yet" }

    private fun count(n: Int, what: String) = if (n == 0) null else "$n $what" + if (n == 1) "" else "s"

    fun toJson(): JSONObject = JSONObject().put("format", Backup.FORMAT).put("created", created).put("version", version)
        .put("artifacts", artifacts).put("chats", chats).put("skills", skills).put("reminders", reminders).put("tasks", tasks)

    companion object {
        fun from(j: JSONObject) = BackupInfo(
            j.optLong("created"), j.optString("version"), j.optInt("artifacts"), j.optInt("chats"), j.optInt("skills"),
            j.optInt("reminders"), j.optInt("tasks"),
        )
    }
}

/**
 * Everything the user made, in one .zip: chats, artifacts (with what their pages kept in their own storage),
 * the files and skills, reminders and scheduled tasks, and the settings without their secrets (server keys,
 * the email password). Restoring stages the file and restarts the app, which puts it in place before
 * anything is loaded ([applyPending]), so nothing open in memory writes over it.
 */
object Backup {
    const val FORMAT = 1

    /** The backup's own description, at the zip's top. */
    const val INFO = "llama-chat-backup.json"
    private const val SETTINGS = "settings.json"

    /** The folders and files kept, as they are under the app's files folder. */
    private val DIRS = listOf("chats", "artifacts", "files")
    private const val SCHEDULES = "schedules.json"

    /** Each artifact's localStorage and IndexedDB: WebView's own folders (only Replace puts them back). */
    private val WEB = listOf("Local Storage", "IndexedDB")
    private const val WEB_IN_ZIP = "webview"

    private fun web(context: Context) = File(context.dataDir, "app_webview/Default")

    /** What's here now, for the backup's description. */
    fun info(context: Context) = BackupInfo(
        System.currentTimeMillis(), BuildConfig.VERSION_NAME, Artifacts.list.size, History.chats.size,
        runCatching { Skills.list().size }.getOrDefault(0), Schedules.reminders.size, Schedules.list.count { !it.isPage },
    )

    /** Writes the backup to [out]. Returns what it holds and how many bytes. */
    fun write(context: Context, out: OutputStream): Pair<BackupInfo, Long> {
        val info = info(context)
        var bytes = 0L
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
                bytes += data.size
            }
            fun putFile(name: String, f: File) {
                zip.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                bytes += f.length()
            }
            put(INFO, info.toJson().toString(2).toByteArray())
            put(SETTINGS, withoutSecrets(Prefs.current.toJson()).toString(2).toByteArray())
            File(context.filesDir, SCHEDULES).takeIf { it.isFile }?.let { putFile(SCHEDULES, it) }
            for (d in DIRS) {
                val dir = File(context.filesDir, d)
                dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { putFile("$d/" + it.relativeTo(dir).invariantSeparatorsPath, it) }
            }
            for (d in WEB) {
                val dir = File(web(context), d)
                // LOCK is WebView's own while it runs: a new one is made when it starts.
                dir.walkTopDown().filter { it.isFile && it.name != "LOCK" }.forEach {
                    runCatching { putFile("$WEB_IN_ZIP/$d/" + it.relativeTo(dir).invariantSeparatorsPath, it) }
                }
            }
        }
        return info to bytes
    }

    /** What the backup at [input] holds, or why it isn't one. */
    fun read(input: InputStream): BackupInfo {
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == INFO) {
                    val j = JSONObject(zip.readBytes().decodeToString())
                    if (j.optInt("format") > FORMAT) throw IllegalStateException("it's from a newer Llama Chat: update this one first")
                    return BackupInfo.from(j)
                }
            }
        }
        throw IllegalStateException("it isn't a Llama Chat backup")
    }

    private fun pending(context: Context) = File(context.filesDir, "restore")

    /**
     * Keeps the backup at [uri] to be put in place at the next start, then restarts the app. [replace]: this
     * phone ends up like the backup; else what's here stays and what's only in the backup is added.
     */
    fun restore(context: Context, uri: Uri, replace: Boolean) {
        val dir = pending(context).apply { deleteRecursively(); mkdirs() }
        context.contentResolver.openInputStream(uri)?.use { i -> File(dir, "backup.zip").outputStream().use { i.copyTo(it) } }
            ?: throw IllegalStateException("couldn't read the file")
        File(dir, "mode").writeText(if (replace) "replace" else "add")
        val start = context.packageManager.getLaunchIntentForPackage(context.packageName)!!.component!!
        context.startActivity(Intent.makeRestartActivityTask(start))
        Runtime.getRuntime().exit(0)
    }

    /** At start, before anything is loaded (after [Prefs]): puts a staged backup in place. Returns what was restored. */
    fun applyPending(context: Context): BackupInfo? {
        val dir = pending(context)
        val zipFile = File(dir, "backup.zip").takeIf { it.isFile } ?: return null
        val replace = runCatching { File(dir, "mode").readText() }.getOrNull() == "replace"
        return try {
            val info = zipFile.inputStream().use(::read)
            if (replace) {
                DIRS.forEach { File(context.filesDir, it).deleteRecursively() }
                File(context.filesDir, SCHEDULES).delete()
                WEB.forEach { File(web(context), it).deleteRecursively() }
            }
            var settings: JSONObject? = null
            val staged = File(dir, "in").apply { mkdirs() }
            // Add missing: an artifact already here is left whole, not mixed with the backup's files.
            val hadArtifacts = File(context.filesDir, "artifacts").list()?.toSet().orEmpty()
            ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val name = e.name
                    if (name.split('/').any { it == ".." || it.isEmpty() }) continue
                    when {
                        name == SETTINGS -> settings = runCatching { JSONObject(zip.readBytes().decodeToString()) }.getOrNull()
                        name == SCHEDULES -> {
                            val to = File(context.filesDir, SCHEDULES)
                            if (replace) to.writeBytes(zip.readBytes()) else File(staged, SCHEDULES).writeBytes(zip.readBytes())
                        }
                        name.startsWith("$WEB_IN_ZIP/") -> if (replace) {
                            val rel = name.removePrefix("$WEB_IN_ZIP/")
                            if (WEB.any { rel.startsWith("$it/") }) File(web(context), rel).also { it.parentFile?.mkdirs() }.outputStream().use { zip.copyTo(it) }
                        }
                        DIRS.any { name.startsWith("$it/") } -> {
                            val to = File(context.filesDir, name)
                            val index = name == "chats/index.json" || name == "artifacts/index.json"
                            when {
                                replace -> to.also { it.parentFile?.mkdirs() }.outputStream().use { zip.copyTo(it) }
                                index -> File(staged, name.replace('/', '-')).writeBytes(zip.readBytes())
                                name.startsWith("artifacts/") && name.split('/')[1] in hadArtifacts -> {}
                                // Add missing: a chat or a file already here stays as it is.
                                !to.exists() -> to.also { it.parentFile?.mkdirs() }.outputStream().use { zip.copyTo(it) }
                            }
                        }
                    }
                }
            }
            if (!replace) {
                merge(File(context.filesDir, "chats/index.json"), File(staged, "chats-index.json"))
                merge(File(context.filesDir, "artifacts/index.json"), File(staged, "artifacts-index.json"))
                mergeSchedules(File(context.filesDir, SCHEDULES), File(staged, SCHEDULES))
            }
            settings?.let { s -> Prefs.restore(s, replace) }
            info
        } catch (e: Exception) {
            Toast.makeText(context, "Couldn't restore the backup: ${e.message}", Toast.LENGTH_LONG).show()
            null
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A JSON list (by "id") with the entries of [from] it doesn't have added after its own. */
    private fun merge(into: File, from: File) {
        if (!from.isFile) return
        into.parentFile?.mkdirs()
        val here = runCatching { JSONArray(into.readText()) }.getOrNull() ?: JSONArray()
        into.writeText(mergeById(here, JSONArray(from.readText())).toString())
    }

    private fun mergeSchedules(into: File, from: File) {
        if (!from.isFile) return
        val here = runCatching { JSONObject(into.readText()) }.getOrNull() ?: JSONObject()
        val there = JSONObject(from.readText())
        for (key in listOf("schedules", "reminders")) {
            here.put(key, mergeById(here.optJSONArray(key) ?: JSONArray(), there.optJSONArray(key) ?: JSONArray()))
        }
        into.writeText(here.toString())
    }

    /** Settings to keep in a backup or in the clear: the same, with the server keys and the email password empty. */
    fun withoutSecrets(j: JSONObject): JSONObject {
        val out = JSONObject(j.toString())
        out.optJSONArray("servers")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.put("apiKey", "") }
        out.put("mailPassword", "")
        return out
    }

    /** The folder daily backups go to, if the user chose one, and when the last was made. */
    private fun prefs(context: Context) = context.getSharedPreferences("backup", Context.MODE_PRIVATE)

    fun folder(context: Context): Uri? = prefs(context).getString("folder", null)?.let(Uri::parse)
    fun last(context: Context): Long = prefs(context).getLong("last", 0)
    fun lastError(context: Context): String? = prefs(context).getString("error", null)

    private const val JOB = 1_811_000_001
    private const val KEEP = 7
    private const val DAY = 24 * 3600_000L

    /** The user said "Not now" to the card asking for a backup folder: it doesn't come back. */
    fun declined(context: Context) = prefs(context).getBoolean("declined", false)
    fun decline(context: Context) = prefs(context).edit().putBoolean("declined", true).apply()

    /**
     * Time to ask for a backup folder: there's something to lose (a few chats, or an artifact), no folder yet,
     * and the user didn't say no.
     */
    fun shouldAsk(context: Context, chats: Int, artifacts: Int) =
        folder(context) == null && !declined(context) && (chats >= 3 || artifacts > 0)

    /** Backs up into [folder] about once a day (null: no more). */
    fun setDaily(context: Context, folder: Uri?) {
        val js = context.getSystemService(JobScheduler::class.java)
        val old = folder(context)
        if (old != null && old != folder) {
            runCatching { context.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        prefs(context).edit().putString("folder", folder?.toString()).remove("error").apply()
        if (folder == null) return js.cancel(JOB)
        context.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        js.schedule(
            JobInfo.Builder(JOB, ComponentName(context, DailyBackup::class.java))
                .setPeriodic(DAY, 6 * 3600_000L)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build(),
        )
    }

    /** At start: a folder chosen when backups were weekly gets the daily job. */
    fun keepDaily(context: Context) {
        val folder = folder(context) ?: return
        val job = context.getSystemService(JobScheduler::class.java).getPendingJob(JOB)
        if (job == null || job.intervalMillis != DAY) runCatching { setDaily(context, folder) }
    }

    /** Writes a backup into the daily folder and keeps the last [KEEP] there. */
    fun toFolder(context: Context) {
        val tree = folder(context) ?: return
        try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            // the time too: a second one the same day (the folder just chosen) doesn't replace the first
            val name = "llama-chat-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(Date()) + ".zip"
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
            fun ours() = mutableListOf<Pair<String, String>>().also { list ->
                context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val n = c.getString(1) ?: continue
                        if (n.startsWith("llama-chat-") && n.endsWith(".zip")) list += c.getString(0) to n
                    }
                }
            }
            val doc = DocumentsContract.createDocument(context.contentResolver, parent, "application/zip", name)
                ?: throw IllegalStateException("the folder can't be written to")
            try {
                context.contentResolver.openOutputStream(doc)?.use { write(context, it) } ?: throw IllegalStateException("the folder can't be written to")
            } catch (e: Exception) {
                // a half-written backup would look like a good one
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, doc) }
                throw e
            }
            ours().sortedByDescending { it.second }.drop(KEEP).forEach { (id, _) ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
            }
            prefs(context).edit().putLong("last", System.currentTimeMillis()).remove("error").apply()
        } catch (e: Exception) {
            prefs(context).edit().putString("error", e.message ?: e.toString()).apply()
        }
    }
}

/** A JSON list (by "id") with the entries of [from] it doesn't have added after its own. */
fun mergeById(here: JSONArray, from: JSONArray): JSONArray {
    val ids = (0 until here.length()).mapNotNull { here.optJSONObject(it)?.optString("id") }.toMutableSet()
    val out = JSONArray(here.toString())
    for (i in 0 until from.length()) {
        val o = from.optJSONObject(i) ?: continue
        if (ids.add(o.optString("id"))) out.put(o)
    }
    return out
}

/** The daily backup, run by Android about once a day. */
class DailyBackup : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            Backup.toFolder(applicationContext)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
