package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R

/**
 * Home-screen widget. Shows the last snapshot the app saved
 * (signal / usage / device count) — it never invents live data.
 */
class RouterWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = context.getSharedPreferences("advanced_local", Context.MODE_PRIVATE)
        val signal = prefs.getString("widget_signal", "—") ?: "—"
        val usage = prefs.getString("widget_usage", "—") ?: "—"
        val devices = prefs.getString("widget_devices", "—") ?: "—"
        val updated = prefs.getString("widget_updated", "") ?: ""
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_router)
            views.setTextViewText(R.id.widget_signal, "الإشارة: $signal")
            views.setTextViewText(R.id.widget_usage, "الاستهلاك: $usage")
            views.setTextViewText(R.id.widget_devices, "الأجهزة: $devices")
            views.setTextViewText(R.id.widget_updated, updated)
            val intent = Intent(context, MainActivity::class.java)
            val pending = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pending)
            appWidgetManager.updateAppWidget(id, views)
        }
    }
}
