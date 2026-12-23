package com.example.data.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.data.model.FeatureSettings
import java.util.Calendar

object RouterScheduler {

    const val ACTION_REBOOT = "com.example.action.SCHEDULED_REBOOT"
    const val ACTION_BLOCK_START = "com.example.action.SCHEDULED_BLOCK_START"
    const val ACTION_BLOCK_END = "com.example.action.SCHEDULED_BLOCK_END"
    const val ACTION_DEVICE_CHECK = "com.example.action.DEVICE_CHECK"

    private const val REQ_REBOOT = 4101
    private const val REQ_BLOCK_START = 4102
    private const val REQ_BLOCK_END = 4103
    private const val REQ_DEVICE_CHECK = 4104
    private const val DEVICE_CHECK_INTERVAL_MS = 15L * 60L * 1000L

    fun scheduleAll(context: Context, settings: FeatureSettings) {
        val appContext = context.applicationContext
        cancel(appContext, ACTION_REBOOT, REQ_REBOOT)
        cancel(appContext, ACTION_BLOCK_START, REQ_BLOCK_START)
        cancel(appContext, ACTION_BLOCK_END, REQ_BLOCK_END)
        cancel(appContext, ACTION_DEVICE_CHECK, REQ_DEVICE_CHECK)

        if (settings.scheduledRebootEnabled) {
            nextDailyMillis(settings.scheduledRebootTime)?.let { at ->
                setAlarm(appContext, ACTION_REBOOT, REQ_REBOOT, at)
            }
        }
        if (settings.scheduledBlockEnabled && settings.scheduledBlockMac.isNotBlank()) {
            nextDailyMillis(settings.scheduledBlockStart)?.let { at ->
                setAlarm(appContext, ACTION_BLOCK_START, REQ_BLOCK_START, at)
            }
            nextDailyMillis(settings.scheduledBlockEnd)?.let { at ->
                setAlarm(appContext, ACTION_BLOCK_END, REQ_BLOCK_END, at)
            }
        }
        if (settings.newDeviceAlertEnabled || settings.usageAlertEnabled) {
            setAlarm(
                appContext,
                ACTION_DEVICE_CHECK,
                REQ_DEVICE_CHECK,
                System.currentTimeMillis() + DEVICE_CHECK_INTERVAL_MS
            )
        }
    }

    fun parseTime(value: String): Pair<Int, Int>? {
        val parts = value.trim().split(":")
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    private fun nextDailyMillis(time: String): Long? {
        val (hour, minute) = parseTime(time) ?: return null
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, RouterAlarmReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun setAlarm(context: Context, action: String, requestCode: Int, atMillis: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(context, action, requestCode)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, atMillis, pending)
            }
        }
    }

    private fun cancel(context: Context, action: String, requestCode: Int) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { alarmManager.cancel(pendingIntent(context, action, requestCode)) }
    }
}
