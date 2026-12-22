package io.github.sigmasd.llamachat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps answers going when the user leaves the app: Android cuts a background app off the network, so
 * while any answer runs a foreground service (a quiet "answering" notification) keeps the app in front.
 */
object Answering {
    private lateinit var app: Context
    private var running = 0
    const val CHANNEL = "answering"
    private const val CHANNEL_TAP = "tap"
    private const val TAP_ID = 3

    fun init(context: Context) {
        app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Answering", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_TAP, "Waiting for your OK", NotificationManager.IMPORTANCE_HIGH))
        // Whether any of the app's screens shows: a step waiting for a tap is told when none does.
        (app as android.app.Application).registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: android.app.Activity) {
                if (shown++ == 0 && waiting == null) app.getSystemService(NotificationManager::class.java).cancel(TAP_ID)
            }

            override fun onActivityStopped(activity: android.app.Activity) {
                if (--shown == 0) waiting?.let(::notifyTap)
            }

            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
    }

    private var shown = 0
    private var waiting: String? = null

    /**
     * A step waits for the user's tap ([what] it is), or no longer does (null). Said with a notification
     * when the app isn't on screen, since the answer stands still until then.
     */
    fun waitingFor(what: String?) {
        waiting = what
        if (what == null) return app.getSystemService(NotificationManager::class.java).cancel(TAP_ID)
        if (shown == 0) notifyTap(what)
    }

    /** An answer paused after [steps] steps, in [chat] (null: not one the history has): said like a step waiting for a tap. */
    fun paused(chat: String?, steps: Int) {
        if (shown == 0) notifyTap("$steps steps so far: tap Continue in the chat to let it go on.", chat)
    }

    private fun notifyTap(what: String, chat: String? = null) {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(app, TAP_ID, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_CHAT, chat), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(
            TAP_ID,
            NotificationCompat.Builder(app, CHANNEL_TAP)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Llama Chat needs your OK")
                .setContentText(what)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** An answer started (main thread). */
    fun started() {
        if (running++ == 0) {
            // Refused when the app is already in the background (a scheduled run: its job has the network).
            try {
                app.startForegroundService(Intent(app, AnswerService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    /** An answer ended (main thread). */
    fun ended() {
        if (running > 0 && --running == 0) app.stopService(Intent(app, AnswerService::class.java))
    }
}

class AnswerService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, Answering.CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Llama Chat is answering…")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .build()
        ServiceCompat.startForeground(
            this, 2, n,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        return START_NOT_STICKY
    }
}
