package com.example.data.storage

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.DataPlanSettings

class QuotaStorage(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(settings: DataPlanSettings) {
        val editor = prefs.edit()
        val gb = settings.quotaGb
        if (gb != null && gb.isFinite() && gb > 0.0 && gb <= DataPlanSettings.MAX_QUOTA_GB) {
            editor.putString(KEY_QUOTA_GB, gb.toString())
        } else {
            editor.remove(KEY_QUOTA_GB)
        }
        editor.putInt(KEY_RENEWAL_DAY, settings.renewalDay.coerceIn(1, 31))
        editor.apply()
    }

    fun load(): DataPlanSettings {
        val quotaGb = prefs.getString(KEY_QUOTA_GB, null)
            ?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 && it <= DataPlanSettings.MAX_QUOTA_GB }
        val renewalDay = prefs.getInt(KEY_RENEWAL_DAY, 1).coerceIn(1, 31)
        return DataPlanSettings(
            quotaGb = quotaGb,
            renewalDay = renewalDay
        )
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "flybox_quota_prefs"
        private const val KEY_QUOTA_GB = "quota_gb"
        private const val KEY_RENEWAL_DAY = "renewal_day"
    }
}
