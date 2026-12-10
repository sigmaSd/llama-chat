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

    fun init(context: Context) {
        app = context.applicationContext
        app.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Answering", NotificationManager.IMPORTANCE_LOW))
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
