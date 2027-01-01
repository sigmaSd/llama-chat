package io.github.sigmasd.llamachat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Something of the gallery the user has ([id] as [Shown.id]), in an older version than the gallery's [newest]. */
data class Outdated(val id: String, val name: String, val version: Int, val newest: Int)

/** What of [have] (id to name and version) the gallery, with [newest] (id to version), has a newer version of. */
fun outdated(have: Map<String, Pair<String, Int>>, newest: Map<String, Int>): List<Outdated> =
    have.mapNotNull { (id, v) -> newest[id]?.takeIf { it > v.second }?.let { Outdated(id, v.first, v.second, it) } }

/**
 * Tells the user when something they have from the gallery has a newer version there: a notification, once for each
 * version, and a button on its row. About once a day, and only when they have something from it and the switch in
 * Settings → Advanced is on. It reads the gallery's whole list, as looking through it does ([Gallery.load]), so the
 * site isn't told what's installed. Nothing is updated by itself: the button shows what changes, as for an install.
 */
object GalleryUpdates {
    private const val CHANNEL = "gallery"
    private const val JOB = 1_811_000_002
    private const val DAY = 24 * 3600_000L
    private val NOTIFICATION = "gallery-updates".hashCode()

    private lateinit var app: Context
    private val scope = MainScope()
    private fun prefs() = app.getSharedPreferences("gallery", Context.MODE_PRIVATE)

    /** The gallery's versions when last read, by id. */
    private var newest by mutableStateOf<Map<String, Int>>(emptyMap())

    fun init(context: Context) {
        app = context.applicationContext
        newest = versions(prefs().getString("newest", null))
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Gallery updates", NotificationManager.IMPORTANCE_LOW))
        scope.launch { keep() }
    }

    private fun versions(json: String?): Map<String, Int> =
        runCatching { JSONObject(json!!).let { j -> j.keys().asSequence().associateWith(j::getInt) } }.getOrDefault(emptyMap())

    private suspend fun have(): Map<String, Pair<String, Int>> =
        Artifacts.list.toList().filter { it.gallery.isNotEmpty() }.associate { it.gallery to (it.name to it.galleryVersion) } +
            withContext(Dispatchers.IO) { Skills.list() }.filter { it.author != null }.associate { "skills/${it.name}" to (it.name to it.version) }

    /** The gallery has a newer version of this one. */
    fun newer(a: Artifact) = Prefs.current.galleryUpdates && a.gallery.isNotEmpty() && (newest[a.gallery] ?: 0) > a.galleryVersion
    fun newer(s: Skill) = Prefs.current.galleryUpdates && s.author != null && (newest["skills/${s.name}"] ?: 0) > s.version

    /** Sets the daily look, or stops it: there's nothing to look for, or the user turned it off. */
    private suspend fun keep(): Boolean {
        val js = app.getSystemService(JobScheduler::class.java)
        val on = Prefs.current.galleryUpdates && have().isNotEmpty()
        if (!on) js.cancel(JOB)
        else if (js.getPendingJob(JOB) == null) {
            js.schedule(
                JobInfo.Builder(JOB, ComponentName(app, GalleryLook::class.java)).setPeriodic(DAY, 6 * 3600_000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setPersisted(true).build(),
            )
        }
        return on
    }

    /** The switch, or what the user has from the gallery, changed. */
    fun changed() {
        scope.launch {
            keep()
            if (!Prefs.current.galleryUpdates || outdated(have(), newest).isEmpty()) app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        }
    }

    /** The app is open: looks when it hasn't for a day, as some phones hold back what apps do unseen. */
    fun look() {
        if (System.currentTimeMillis() - prefs().getLong("looked", 0) > DAY) scope.launch { runCatching { check() } }
    }

    /** Reads the gallery's list, and tells of what's new since last time. */
    suspend fun check() {
        if (!keep()) return
        val all = Gallery.load()
        if (all.isEmpty()) return
        val now = all.associate { it.id to it.version }
        newest = now
        val old = outdated(have(), now)
        val told = versions(prefs().getString("told", null))
        // (one whose notification can't show isn't told: it is once the user allows them)
        val tell = old.filter { it.newest > (told[it.id] ?: 0) }.takeIf { Schedules.canNotify() }.orEmpty()
        prefs().edit().putString("newest", JSONObject(now).toString()).putLong("looked", System.currentTimeMillis())
            .putString("told", JSONObject(told + tell.associate { it.id to it.newest }).toString()).apply()
        if (tell.isNotEmpty()) tell(old)
    }

    private fun tell(old: List<Outdated>) {
        val one = old.singleOrNull()
        val open = Intent(app, MainActivity::class.java)
        if (one != null) open.setAction(Intent.ACTION_VIEW).data = Uri.parse("llamachat://" + (if (one.id.startsWith("skills/")) one.id.replaceFirst("skills/", "skill/") else "gallery/${one.id}"))
        else open.putExtra(MainActivity.EXTRA_SCREEN, if (old.all { it.id.startsWith("skills/") }) "skills" else "artifacts")
        Schedules.notify(
            CHANNEL, NOTIFICATION, one?.let { "Update for ${it.name}" } ?: "${old.size} updates in the gallery",
            one?.let { "The gallery has version ${it.newest}. You have version ${it.version}." } ?: old.joinToString { it.name }, open,
        )
    }
}

/** The daily look at the gallery, run by Android. */
class GalleryLook : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            runCatching { GalleryUpdates.check() } // (no network, say: tomorrow's will do)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}
