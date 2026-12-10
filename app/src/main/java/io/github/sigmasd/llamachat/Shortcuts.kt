package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.RemoteViews

/** The sheet for a quick question, from a tile or the widget; [listen] starts with the microphone. */
private fun quick(context: Context, listen: Boolean) =
    Intent(context, QuickActivity::class.java)
        .setAction(QuickActivity.ACTION_QUICK)
        .putExtra(QuickActivity.EXTRA_LISTEN, listen)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

/** A quick-settings tile: the sheet, listening. */
class AskTile : TileService() {
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val intent = quick(this, listen = true)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

/** A home-screen widget: a search-bar-like pill that opens the sheet, and a mic that opens it listening. */
class AskWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget_ask).apply {
            setOnClickPendingIntent(R.id.widget_ask, PendingIntent.getActivity(context, 1, quick(context, false), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            setOnClickPendingIntent(R.id.widget_mic, PendingIntent.getActivity(context, 2, quick(context, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        ids.forEach { manager.updateAppWidget(it, views) }
    }
}
