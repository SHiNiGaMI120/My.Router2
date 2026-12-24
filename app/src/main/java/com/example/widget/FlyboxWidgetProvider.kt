package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.data.network.LocalNetworkHelper
import com.example.data.storage.AppPreferencesStorage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FlyboxWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val prefs = AppPreferencesStorage(context)
        val snap = prefs.getWidgetSnapshot()
        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_flybox)
            views.setTextViewText(R.id.widget_title, context.getString(R.string.app_name))
            val signalText = if (snap.updatedEpochMs > 0L) {
                "${snap.networkLabel} • إشارة ${snap.signalBars}/${snap.maxSignalBars}"
            } else {
                "لا توجد بيانات محفوظة بعد"
            }
            val devicesText = if (snap.updatedEpochMs > 0L) {
                "الأجهزة المتصلة: ${snap.connectedCount}"
            } else {
                "افتح التطبيق لتحديث الحالة"
            }
            val usageText = when {
                snap.hasMonthlyStats -> "الشهر: ${LocalNetworkHelper.formatBytes(snap.monthTotalBytes)}"
                snap.hasSessionStats -> "الجلسة: ${LocalNetworkHelper.formatBytes(snap.sessionTotalBytes)}"
                else -> "الاستهلاك: غير متاح"
            }
            val updatedText = if (snap.updatedEpochMs > 0L) {
                "آخر تحديث: " + SimpleDateFormat("HH:mm", Locale.US).format(Date(snap.updatedEpochMs))
            } else {
                "—"
            }
            views.setTextViewText(R.id.widget_signal, signalText)
            views.setTextViewText(R.id.widget_devices, devicesText)
            views.setTextViewText(R.id.widget_usage, usageText)
            views.setTextViewText(R.id.widget_updated, updatedText)

            val launchIntent = Intent(context, MainActivity::class.java)
            val pi = PendingIntent.getActivity(
                context, 0, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pi)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    companion object {
        fun refreshAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, FlyboxWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                val intent = Intent(context, FlyboxWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                context.sendBroadcast(intent)
            }
        }
    }
}
