package com.example.data.schedule

import android.content.Context
import com.example.data.model.DashboardSnapshot
import com.example.data.notify.RouterNotifier
import com.example.data.storage.FeatureSettingsStorage
import java.util.Locale

object FeatureAlertChecker {

    fun check(
        context: Context,
        storage: FeatureSettingsStorage,
        snapshot: DashboardSnapshot
    ) {
        var settings = storage.load()
        var changed = false

        if (settings.newDeviceAlertEnabled) {
            val currentMacs = snapshot.connectedDevices
                .map { it.macAddress.uppercase(Locale.US) }
                .filter { it.isNotBlank() }
                .toSet()
            if (!settings.knownMacsSeeded) {
                settings = settings.copy(knownMacs = currentMacs, knownMacsSeeded = true)
                changed = true
            } else {
                val newDevices = snapshot.connectedDevices.filter {
                    it.macAddress.uppercase(Locale.US) !in settings.knownMacs
                }
                newDevices.forEachIndexed { index, device ->
                    RouterNotifier.notify(
                        context,
                        5100 + index,
                        "جهاز جديد على الشبكة",
                        "دخل «${device.displayName}» (${device.ipAddress}) على شبكة الراوتر."
                    )
                }
                if (newDevices.isNotEmpty()) {
                    settings = settings.copy(knownMacs = settings.knownMacs + currentMacs)
                    changed = true
                }
            }
        }

        if (settings.usageAlertEnabled && snapshot.traffic.hasSessionStats) {
            val sessionBytes = snapshot.traffic.currentDownloadBytes +
                snapshot.traffic.currentUploadBytes
            val thresholdBytes = (settings.usageAlertThresholdGb * 1024.0 * 1024.0 * 1024.0)
                .toLong()
            if (sessionBytes >= thresholdBytes && !settings.usageAlertFired) {
                RouterNotifier.notify(
                    context,
                    5200,
                    "تنبيه استهلاك الجلسة",
                    "استهلاك الجلسة الحالية وصل ${formatGb(sessionBytes)} جيجا، " +
                        "وعدّى الحد اللي اخترته (${settings.usageAlertThresholdGb} جيجا)."
                )
                settings = settings.copy(usageAlertFired = true)
                changed = true
            } else if (sessionBytes < thresholdBytes && settings.usageAlertFired) {
                // New session (router restarted): allow the alert to fire again.
                settings = settings.copy(usageAlertFired = false)
                changed = true
            }
        }

        if (changed) storage.save(settings)
    }

    private fun formatGb(bytes: Long): String =
        String.format(Locale.US, "%.2f", bytes / (1024.0 * 1024.0 * 1024.0))
}
