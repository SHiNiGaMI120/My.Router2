package com.example.data.storage

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.FeatureSettings

class FeatureSettingsStorage(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FeatureSettings = FeatureSettings(
        newDeviceAlertEnabled = prefs.getBoolean(KEY_NEW_DEVICE, false),
        knownMacs = prefs.getStringSet(KEY_KNOWN_MACS, emptySet()) ?: emptySet(),
        knownMacsSeeded = prefs.getBoolean(KEY_KNOWN_SEEDED, false),
        usageAlertEnabled = prefs.getBoolean(KEY_USAGE_ENABLED, false),
        usageAlertThresholdGb = prefs.getString(KEY_USAGE_GB, null)?.toDoubleOrNull() ?: 5.0,
        usageAlertFired = prefs.getBoolean(KEY_USAGE_FIRED, false),
        scheduledRebootEnabled = prefs.getBoolean(KEY_REBOOT_ENABLED, false),
        scheduledRebootTime = prefs.getString(KEY_REBOOT_TIME, "04:00") ?: "04:00",
        scheduledBlockEnabled = prefs.getBoolean(KEY_BLOCK_ENABLED, false),
        scheduledBlockMac = prefs.getString(KEY_BLOCK_MAC, "") ?: "",
        scheduledBlockHostName = prefs.getString(KEY_BLOCK_NAME, "") ?: "",
        scheduledBlockStart = prefs.getString(KEY_BLOCK_START, "23:00") ?: "23:00",
        scheduledBlockEnd = prefs.getString(KEY_BLOCK_END, "07:00") ?: "07:00",
        wifiSsid = prefs.getString(KEY_WIFI_SSID, "") ?: "",
        wifiPassword = prefs.getString(KEY_WIFI_PASS, "") ?: "",
        packageRemainingGb = prefs.getString(KEY_PKG_REMAINING, "") ?: "",
        packageRenewalDate = prefs.getString(KEY_PKG_RENEWAL, "") ?: "",
        packageUpdatedAtMs = prefs.getLong(KEY_PKG_UPDATED, 0L)
    )

    fun save(settings: FeatureSettings) {
        prefs.edit()
            .putBoolean(KEY_NEW_DEVICE, settings.newDeviceAlertEnabled)
            .putStringSet(KEY_KNOWN_MACS, settings.knownMacs)
            .putBoolean(KEY_KNOWN_SEEDED, settings.knownMacsSeeded)
            .putBoolean(KEY_USAGE_ENABLED, settings.usageAlertEnabled)
            .putString(KEY_USAGE_GB, settings.usageAlertThresholdGb.toString())
            .putBoolean(KEY_USAGE_FIRED, settings.usageAlertFired)
            .putBoolean(KEY_REBOOT_ENABLED, settings.scheduledRebootEnabled)
            .putString(KEY_REBOOT_TIME, settings.scheduledRebootTime)
            .putBoolean(KEY_BLOCK_ENABLED, settings.scheduledBlockEnabled)
            .putString(KEY_BLOCK_MAC, settings.scheduledBlockMac)
            .putString(KEY_BLOCK_NAME, settings.scheduledBlockHostName)
            .putString(KEY_BLOCK_START, settings.scheduledBlockStart)
            .putString(KEY_BLOCK_END, settings.scheduledBlockEnd)
            .putString(KEY_WIFI_SSID, settings.wifiSsid)
            .putString(KEY_WIFI_PASS, settings.wifiPassword)
            .putString(KEY_PKG_REMAINING, settings.packageRemainingGb)
            .putString(KEY_PKG_RENEWAL, settings.packageRenewalDate)
            .putLong(KEY_PKG_UPDATED, settings.packageUpdatedAtMs)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "flybox_feature_prefs"
        private const val KEY_NEW_DEVICE = "new_device_alert"
        private const val KEY_KNOWN_MACS = "known_macs"
        private const val KEY_KNOWN_SEEDED = "known_macs_seeded"
        private const val KEY_USAGE_ENABLED = "usage_alert_enabled"
        private const val KEY_USAGE_GB = "usage_alert_gb"
        private const val KEY_USAGE_FIRED = "usage_alert_fired"
        private const val KEY_REBOOT_ENABLED = "sched_reboot_enabled"
        private const val KEY_REBOOT_TIME = "sched_reboot_time"
        private const val KEY_BLOCK_ENABLED = "sched_block_enabled"
        private const val KEY_BLOCK_MAC = "sched_block_mac"
        private const val KEY_BLOCK_NAME = "sched_block_name"
        private const val KEY_BLOCK_START = "sched_block_start"
        private const val KEY_BLOCK_END = "sched_block_end"
        private const val KEY_WIFI_SSID = "wifi_ssid"
        private const val KEY_WIFI_PASS = "wifi_password"
        private const val KEY_PKG_REMAINING = "package_remaining_gb"
        private const val KEY_PKG_RENEWAL = "package_renewal_date"
        private const val KEY_PKG_UPDATED = "package_updated_at"
    }
}
