package com.example.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.data.model.AppScheduleSettings
import java.util.Calendar

object ScheduleManager {
    const val ACTION_DAILY_REBOOT = "com.example.flybox.ACTION_DAILY_REBOOT"
    const val ACTION_BLOCK_START = "com.example.flybox.ACTION_BLOCK_START"
    const val ACTION_BLOCK_END = "com.example.flybox.ACTION_BLOCK_END"
    const val ACTION_WIFI_OFF = "com.example.flybox.ACTION_WIFI_OFF"
    const val ACTION_WIFI_ON = "com.example.flybox.ACTION_WIFI_ON"
    const val ACTION_PERIODIC_MONITOR = "com.example.flybox.ACTION_PERIODIC_MONITOR"

    private const val REQ_REBOOT = 1001
    private const val REQ_BLOCK_START = 1002
    private const val REQ_BLOCK_END = 1003
    private const val REQ_WIFI_OFF = 1004
    private const val REQ_WIFI_ON = 1005
    private const val REQ_MONITOR = 1006

    fun syncAll(context: Context, settings: AppScheduleSettings) {
        if (settings.dailyRebootEnabled) {
            scheduleDaily(context, REQ_REBOOT, ACTION_DAILY_REBOOT, settings.dailyRebootHour, settings.dailyRebootMinute)
        } else {
            cancel(context, REQ_REBOOT, ACTION_DAILY_REBOOT)
        }

        if (settings.blockScheduleEnabled && settings.blockDeviceMac.isNotBlank()) {
            scheduleDaily(context, REQ_BLOCK_START, ACTION_BLOCK_START, settings.blockStartHour, settings.blockStartMinute)
            scheduleDaily(context, REQ_BLOCK_END, ACTION_BLOCK_END, settings.blockEndHour, settings.blockEndMinute)
        } else {
            cancel(context, REQ_BLOCK_START, ACTION_BLOCK_START)
            cancel(context, REQ_BLOCK_END, ACTION_BLOCK_END)
        }

        if (settings.wifiScheduleEnabled) {
            scheduleDaily(context, REQ_WIFI_OFF, ACTION_WIFI_OFF, settings.wifiOffHour, settings.wifiOffMinute)
            scheduleDaily(context, REQ_WIFI_ON, ACTION_WIFI_ON, settings.wifiOnHour, settings.wifiOnMinute)
        } else {
            cancel(context, REQ_WIFI_OFF, ACTION_WIFI_OFF)
            cancel(context, REQ_WIFI_ON, ACTION_WIFI_ON)
        }

        schedulePeriodicMonitor(context)
    }

    fun scheduleDaily(context: Context, requestCode: Int, action: String, hour: Int, minute: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = nextOccurrenceMillis(hour, minute)
        val pi = pendingIntentFor(context, requestCode, action)
        // Use inexact-safe setAndAllowWhileIdle so no SCHEDULE_EXACT_ALARM special access is required
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    fun schedulePeriodicMonitor(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntentFor(context, REQ_MONITOR, ACTION_PERIODIC_MONITOR)
        val triggerAt = System.currentTimeMillis() + 15L * 60_000L
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    fun cancel(context: Context, requestCode: Int, action: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pendingIntentFor(context, requestCode, action))
    }

    private fun pendingIntentFor(context: Context, requestCode: Int, action: String): PendingIntent {
        val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun nextOccurrenceMillis(hour: Int, minute: Int): Long {
        val now = Calendar.getInstance()
        val cal = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now.timeInMillis + 15_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }
}
