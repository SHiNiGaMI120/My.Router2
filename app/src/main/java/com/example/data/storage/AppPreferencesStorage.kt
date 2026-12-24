package com.example.data.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.data.model.AppEventLogEntry
import com.example.data.model.AppScheduleSettings
import com.example.data.model.ManualOrangePlan
import com.example.data.model.UsageHistoryPoint
import com.example.data.model.WidgetSnapshot
import com.example.data.model.WifiQrConfig
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

class AppPreferencesStorage(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val secretPrefs: SharedPreferences? by lazy {
        runCatching {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                SECRET_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrNull()
    }

    // ------------------------------------------------------------------
    // App Lock (PIN stored strictly as SHA-256 hash + biometric toggle)
    // ------------------------------------------------------------------

    fun isPinEnabled(): Boolean = !secretPrefs?.getString(KEY_PIN_HASH, null).isNullOrBlank() ||
        !prefs.getString(KEY_PIN_HASH_FALLBACK, null).isNullOrBlank()

    fun setPin(pin: String) {
        val hash = sha256Hex(pin.trim())
        val sp = secretPrefs
        if (sp != null) {
            sp.edit().putString(KEY_PIN_HASH, hash).apply()
            prefs.edit().remove(KEY_PIN_HASH_FALLBACK).apply()
        } else {
            prefs.edit().putString(KEY_PIN_HASH_FALLBACK, hash).apply()
        }
    }

    fun clearPin() {
        secretPrefs?.edit()?.remove(KEY_PIN_HASH)?.apply()
        prefs.edit().remove(KEY_PIN_HASH_FALLBACK).putBoolean(KEY_BIOMETRIC_ENABLED, false).apply()
    }

    fun verifyPin(pin: String): Boolean {
        val saved = secretPrefs?.getString(KEY_PIN_HASH, null)
            ?: prefs.getString(KEY_PIN_HASH_FALLBACK, null)
            ?: return true
        return saved.equals(sha256Hex(pin.trim()), ignoreCase = true)
    }

    fun isBiometricEnabled(): Boolean = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false)

    fun setBiometricEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).apply()
    }

    // ------------------------------------------------------------------
    // Manual Orange Quota Card
    // ------------------------------------------------------------------

    fun getManualOrangePlan(): ManualOrangePlan {
        val rem = prefs.getString(KEY_ORANGE_REMAINING_GB, null)?.toDoubleOrNull()
        val renew = prefs.getLong(KEY_ORANGE_RENEWAL_MS, 0L).takeIf { it > 0L }
        val updated = prefs.getLong(KEY_ORANGE_UPDATED_MS, 0L).takeIf { it > 0L }
        return ManualOrangePlan(rem, renew, updated)
    }

    fun saveManualOrangePlan(plan: ManualOrangePlan) {
        prefs.edit()
            .putString(KEY_ORANGE_REMAINING_GB, plan.remainingGb?.toString())
            .putLong(KEY_ORANGE_RENEWAL_MS, plan.renewalDateEpochMs ?: 0L)
            .putLong(KEY_ORANGE_UPDATED_MS, plan.lastUpdatedEpochMs ?: System.currentTimeMillis())
            .apply()
    }

    // ------------------------------------------------------------------
    // Alert thresholds (monthly & session)
    // ------------------------------------------------------------------

    fun getMonthlyAlertGb(): Int = prefs.getInt(KEY_MONTHLY_ALERT_GB, 0)

    fun setMonthlyAlertGb(gb: Int) {
        prefs.edit().putInt(KEY_MONTHLY_ALERT_GB, gb.coerceAtLeast(0)).apply()
    }

    fun getSessionAlertGb(): Int = prefs.getInt(KEY_SESSION_ALERT_GB, 0)

    fun setSessionAlertGb(gb: Int) {
        prefs.edit()
            .putInt(KEY_SESSION_ALERT_GB, gb.coerceAtLeast(0))
            .putBoolean(KEY_SESSION_ALERTED, false)
            .apply()
    }

    fun wasSessionAlertFired(): Boolean = prefs.getBoolean(KEY_SESSION_ALERTED, false)

    fun setSessionAlertFired(fired: Boolean) {
        prefs.edit().putBoolean(KEY_SESSION_ALERTED, fired).apply()
    }

    fun getLastSessionConnectSeconds(): Long = prefs.getLong(KEY_LAST_SESSION_SECS, -1L)

    fun setLastSessionConnectSeconds(seconds: Long) {
        prefs.edit().putLong(KEY_LAST_SESSION_SECS, seconds).apply()
    }

    fun getLastMonthlyAlertKey(): String? = prefs.getString(KEY_LAST_MONTHLY_ALERT_KEY, null)

    fun setLastMonthlyAlertKey(key: String) {
        prefs.edit().putString(KEY_LAST_MONTHLY_ALERT_KEY, key).apply()
    }

    // ------------------------------------------------------------------
    // Known MACs & SMS cursor for notifications
    // ------------------------------------------------------------------

    fun hasInitializedKnownMacs(): Boolean = prefs.getBoolean(KEY_MACS_INIT, false)

    fun getKnownMacs(): Set<String> = prefs.getStringSet(KEY_KNOWN_MACS, emptySet()).orEmpty()

    fun saveKnownMacs(macs: Set<String>) {
        prefs.edit()
            .putBoolean(KEY_MACS_INIT, true)
            .putStringSet(KEY_KNOWN_MACS, macs.map { it.uppercase() }.toSet())
            .apply()
    }

    fun getLastSeenSmsIndex(): Int = prefs.getInt(KEY_LAST_SMS_INDEX, -1)

    fun setLastSeenSmsIndex(index: Int) {
        prefs.edit().putInt(KEY_LAST_SMS_INDEX, index).apply()
    }

    fun getLastRouterOnlineState(): Boolean? {
        return if (prefs.contains(KEY_LAST_ROUTER_ONLINE)) {
            prefs.getBoolean(KEY_LAST_ROUTER_ONLINE, false)
        } else null
    }

    fun setLastRouterOnlineState(online: Boolean) {
        prefs.edit().putBoolean(KEY_LAST_ROUTER_ONLINE, online).apply()
    }

    // ------------------------------------------------------------------
    // Wi-Fi QR credentials (stored encrypted)
    // ------------------------------------------------------------------

    fun getWifiQrConfig(): WifiQrConfig {
        val sp = secretPrefs
        val ssid = sp?.getString(KEY_QR_SSID, null) ?: prefs.getString(KEY_QR_SSID_FB, "").orEmpty()
        val pass = sp?.getString(KEY_QR_PASS, null) ?: ""
        val sec = sp?.getString(KEY_QR_SEC, null) ?: prefs.getString(KEY_QR_SEC_FB, "WPA").orEmpty()
        return WifiQrConfig(ssid = ssid, password = pass, security = sec.ifBlank { "WPA" })
    }

    fun saveWifiQrConfig(config: WifiQrConfig) {
        val sp = secretPrefs
        if (sp != null) {
            sp.edit()
                .putString(KEY_QR_SSID, config.ssid.trim())
                .putString(KEY_QR_PASS, config.password)
                .putString(KEY_QR_SEC, config.security.ifBlank { "WPA" })
                .apply()
        } else {
            prefs.edit()
                .putString(KEY_QR_SSID_FB, config.ssid.trim())
                .putString(KEY_QR_SEC_FB, config.security.ifBlank { "WPA" })
                .apply()
        }
    }

    // ------------------------------------------------------------------
    // App Schedules (AlarmManager)
    // ------------------------------------------------------------------

    fun getSchedules(): AppScheduleSettings {
        val raw = prefs.getString(KEY_SCHEDULES_JSON, null) ?: return AppScheduleSettings()
        return runCatching {
            val o = JSONObject(raw)
            AppScheduleSettings(
                dailyRebootEnabled = o.optBoolean("dailyRebootEnabled", false),
                dailyRebootHour = o.optInt("dailyRebootHour", 4),
                dailyRebootMinute = o.optInt("dailyRebootMinute", 0),
                blockScheduleEnabled = o.optBoolean("blockScheduleEnabled", false),
                blockDeviceMac = o.optString("blockDeviceMac", ""),
                blockDeviceName = o.optString("blockDeviceName", ""),
                blockStartHour = o.optInt("blockStartHour", 23),
                blockStartMinute = o.optInt("blockStartMinute", 0),
                blockEndHour = o.optInt("blockEndHour", 7),
                blockEndMinute = o.optInt("blockEndMinute", 0),
                wifiScheduleEnabled = o.optBoolean("wifiScheduleEnabled", false),
                wifiOffHour = o.optInt("wifiOffHour", 1),
                wifiOffMinute = o.optInt("wifiOffMinute", 0),
                wifiOnHour = o.optInt("wifiOnHour", 7),
                wifiOnMinute = o.optInt("wifiOnMinute", 0)
            )
        }.getOrDefault(AppScheduleSettings())
    }

    fun saveSchedules(s: AppScheduleSettings) {
        val o = JSONObject().apply {
            put("dailyRebootEnabled", s.dailyRebootEnabled)
            put("dailyRebootHour", s.dailyRebootHour)
            put("dailyRebootMinute", s.dailyRebootMinute)
            put("blockScheduleEnabled", s.blockScheduleEnabled)
            put("blockDeviceMac", s.blockDeviceMac)
            put("blockDeviceName", s.blockDeviceName)
            put("blockStartHour", s.blockStartHour)
            put("blockStartMinute", s.blockStartMinute)
            put("blockEndHour", s.blockEndHour)
            put("blockEndMinute", s.blockEndMinute)
            put("wifiScheduleEnabled", s.wifiScheduleEnabled)
            put("wifiOffHour", s.wifiOffHour)
            put("wifiOffMinute", s.wifiOffMinute)
            put("wifiOnHour", s.wifiOnHour)
            put("wifiOnMinute", s.wifiOnMinute)
        }
        prefs.edit().putString(KEY_SCHEDULES_JSON, o.toString()).apply()
    }

    // ------------------------------------------------------------------
    // Usage history (local points from router monthly counter)
    // ------------------------------------------------------------------

    fun getUsageHistory(): List<UsageHistoryPoint> {
        val raw = prefs.getString(KEY_USAGE_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                UsageHistoryPoint(o.getLong("ts"), o.getLong("bytes"))
            }
        }.getOrDefault(emptyList())
    }

    fun recordUsagePoint(monthTotalBytes: Long, nowMs: Long = System.currentTimeMillis()) {
        if (monthTotalBytes <= 0L) return
        val existing = getUsageHistory().toMutableList()
        val last = existing.lastOrNull()
        // Record at most once every 15 minutes unless value jumped significantly
        if (last != null && nowMs - last.timestampEpochMs < 15 * 60_000L && last.monthTotalBytes == monthTotalBytes) {
            return
        }
        existing.add(UsageHistoryPoint(nowMs, monthTotalBytes))
        val trimmed = if (existing.size > MAX_HISTORY_POINTS) existing.takeLast(MAX_HISTORY_POINTS) else existing
        val arr = JSONArray()
        trimmed.forEach { pt ->
            arr.put(JSONObject().put("ts", pt.timestampEpochMs).put("bytes", pt.monthTotalBytes))
        }
        prefs.edit().putString(KEY_USAGE_HISTORY, arr.toString()).apply()
    }

    // ------------------------------------------------------------------
    // Event Log (last 100 local events)
    // ------------------------------------------------------------------

    fun getEventLog(): List<AppEventLogEntry> {
        val raw = prefs.getString(KEY_EVENT_LOG, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AppEventLogEntry(
                    timestampEpochMs = o.getLong("ts"),
                    category = o.optString("cat", "عام"),
                    message = o.optString("msg", "")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun appendEvent(category: String, message: String, nowMs: Long = System.currentTimeMillis()) {
        if (message.isBlank()) return
        val list = getEventLog().toMutableList()
        list.add(0, AppEventLogEntry(nowMs, category, message))
        val trimmed = if (list.size > MAX_EVENTS) list.take(MAX_EVENTS) else list
        val arr = JSONArray()
        trimmed.forEach { e ->
            arr.put(JSONObject().put("ts", e.timestampEpochMs).put("cat", e.category).put("msg", e.message))
        }
        prefs.edit().putString(KEY_EVENT_LOG, arr.toString()).apply()
    }

    fun clearEventLog() {
        prefs.edit().remove(KEY_EVENT_LOG).apply()
    }

    // ------------------------------------------------------------------
    // Widget snapshot (last saved real values only)
    // ------------------------------------------------------------------

    fun getWidgetSnapshot(): WidgetSnapshot {
        return WidgetSnapshot(
            signalBars = prefs.getInt(KEY_WIDGET_BARS, 0),
            maxSignalBars = prefs.getInt(KEY_WIDGET_MAX_BARS, 5),
            networkLabel = prefs.getString(KEY_WIDGET_NET, "غير متصل").orEmpty(),
            monthTotalBytes = prefs.getLong(KEY_WIDGET_MONTH_BYTES, 0L),
            sessionTotalBytes = prefs.getLong(KEY_WIDGET_SESSION_BYTES, 0L),
            hasMonthlyStats = prefs.getBoolean(KEY_WIDGET_HAS_MONTH, false),
            hasSessionStats = prefs.getBoolean(KEY_WIDGET_HAS_SESSION, false),
            connectedCount = prefs.getInt(KEY_WIDGET_DEVICES, 0),
            updatedEpochMs = prefs.getLong(KEY_WIDGET_UPDATED_MS, 0L)
        )
    }

    fun saveWidgetSnapshot(ws: WidgetSnapshot) {
        prefs.edit()
            .putInt(KEY_WIDGET_BARS, ws.signalBars)
            .putInt(KEY_WIDGET_MAX_BARS, ws.maxSignalBars)
            .putString(KEY_WIDGET_NET, ws.networkLabel)
            .putLong(KEY_WIDGET_MONTH_BYTES, ws.monthTotalBytes)
            .putLong(KEY_WIDGET_SESSION_BYTES, ws.sessionTotalBytes)
            .putBoolean(KEY_WIDGET_HAS_MONTH, ws.hasMonthlyStats)
            .putBoolean(KEY_WIDGET_HAS_SESSION, ws.hasSessionStats)
            .putInt(KEY_WIDGET_DEVICES, ws.connectedCount)
            .putLong(KEY_WIDGET_UPDATED_MS, ws.updatedEpochMs)
            .apply()
    }

    // ------------------------------------------------------------------
    // Backup / Restore (STRICTLY excludes passwords, PIN hash, tokens!)
    // ------------------------------------------------------------------

    fun exportSafeBackupJson(): String {
        val orange = getManualOrangePlan()
        val sched = getSchedules()
        return JSONObject().apply {
            put("app", "FlyboxRouter")
            put("version", 1)
            put("monthlyAlertGb", getMonthlyAlertGb())
            put("sessionAlertGb", getSessionAlertGb())
            put("orangeRemainingGb", orange.remainingGb)
            put("orangeRenewalMs", orange.renewalDateEpochMs ?: 0L)
            put("schedules", JSONObject().apply {
                put("dailyRebootEnabled", sched.dailyRebootEnabled)
                put("dailyRebootHour", sched.dailyRebootHour)
                put("dailyRebootMinute", sched.dailyRebootMinute)
                put("blockScheduleEnabled", sched.blockScheduleEnabled)
                put("blockDeviceMac", sched.blockDeviceMac)
                put("blockDeviceName", sched.blockDeviceName)
                put("blockStartHour", sched.blockStartHour)
                put("blockStartMinute", sched.blockStartMinute)
                put("blockEndHour", sched.blockEndHour)
                put("blockEndMinute", sched.blockEndMinute)
                put("wifiScheduleEnabled", sched.wifiScheduleEnabled)
                put("wifiOffHour", sched.wifiOffHour)
                put("wifiOffMinute", sched.wifiOffMinute)
                put("wifiOnHour", sched.wifiOnHour)
                put("wifiOnMinute", sched.wifiOnMinute)
            })
        }.toString(2)
    }

    fun importSafeBackupJson(rawJson: String): Result<Unit> = runCatching {
        val o = JSONObject(rawJson.trim())
        require(o.optString("app") == "FlyboxRouter") { "النص ليس نسخة احتياطية صالحة من تطبيق راوتري Flybox." }
        setMonthlyAlertGb(o.optInt("monthlyAlertGb", getMonthlyAlertGb()))
        setSessionAlertGb(o.optInt("sessionAlertGb", getSessionAlertGb()))
        val rem = if (o.has("orangeRemainingGb") && !o.isNull("orangeRemainingGb")) {
            o.optDouble("orangeRemainingGb").takeIf { it.isFinite() && it >= 0.0 }
        } else null
        val renew = o.optLong("orangeRenewalMs", 0L).takeIf { it > 0L }
        if (rem != null || renew != null) {
            saveManualOrangePlan(ManualOrangePlan(rem, renew, System.currentTimeMillis()))
        }
        o.optJSONObject("schedules")?.let { s ->
            saveSchedules(
                AppScheduleSettings(
                    dailyRebootEnabled = s.optBoolean("dailyRebootEnabled", false),
                    dailyRebootHour = s.optInt("dailyRebootHour", 4).coerceIn(0, 23),
                    dailyRebootMinute = s.optInt("dailyRebootMinute", 0).coerceIn(0, 59),
                    blockScheduleEnabled = s.optBoolean("blockScheduleEnabled", false),
                    blockDeviceMac = s.optString("blockDeviceMac", ""),
                    blockDeviceName = s.optString("blockDeviceName", ""),
                    blockStartHour = s.optInt("blockStartHour", 23).coerceIn(0, 23),
                    blockStartMinute = s.optInt("blockStartMinute", 0).coerceIn(0, 59),
                    blockEndHour = s.optInt("blockEndHour", 7).coerceIn(0, 23),
                    blockEndMinute = s.optInt("blockEndMinute", 0).coerceIn(0, 59),
                    wifiScheduleEnabled = s.optBoolean("wifiScheduleEnabled", false),
                    wifiOffHour = s.optInt("wifiOffHour", 1).coerceIn(0, 23),
                    wifiOffMinute = s.optInt("wifiOffMinute", 0).coerceIn(0, 59),
                    wifiOnHour = s.optInt("wifiOnHour", 7).coerceIn(0, 23),
                    wifiOnMinute = s.optInt("wifiOnMinute", 0).coerceIn(0, 59)
                )
            )
        }
    }

    companion object {
        private const val PREFS_NAME = "flybox_app_prefs"
        private const val SECRET_PREFS_NAME = "flybox_app_secret_prefs"
        private const val MAX_EVENTS = 100
        private const val MAX_HISTORY_POINTS = 60

        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_HASH_FALLBACK = "pin_hash_fb"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_ORANGE_REMAINING_GB = "orange_rem_gb"
        private const val KEY_ORANGE_RENEWAL_MS = "orange_renew_ms"
        private const val KEY_ORANGE_UPDATED_MS = "orange_updated_ms"
        private const val KEY_MONTHLY_ALERT_GB = "monthly_alert_gb"
        private const val KEY_SESSION_ALERT_GB = "session_alert_gb"
        private const val KEY_SESSION_ALERTED = "session_alerted"
        private const val KEY_LAST_SESSION_SECS = "last_session_secs"
        private const val KEY_LAST_MONTHLY_ALERT_KEY = "last_monthly_alert_key"
        private const val KEY_MACS_INIT = "macs_init"
        private const val KEY_KNOWN_MACS = "known_macs"
        private const val KEY_LAST_SMS_INDEX = "last_sms_index"
        private const val KEY_LAST_ROUTER_ONLINE = "last_router_online"
        private const val KEY_QR_SSID = "qr_ssid"
        private const val KEY_QR_PASS = "qr_pass"
        private const val KEY_QR_SEC = "qr_sec"
        private const val KEY_QR_SSID_FB = "qr_ssid_fb"
        private const val KEY_QR_SEC_FB = "qr_sec_fb"
        private const val KEY_SCHEDULES_JSON = "schedules_json"
        private const val KEY_USAGE_HISTORY = "usage_history"
        private const val KEY_EVENT_LOG = "event_log"
        private const val KEY_WIDGET_BARS = "widget_bars"
        private const val KEY_WIDGET_MAX_BARS = "widget_max_bars"
        private const val KEY_WIDGET_NET = "widget_net"
        private const val KEY_WIDGET_MONTH_BYTES = "widget_month_bytes"
        private const val KEY_WIDGET_SESSION_BYTES = "widget_session_bytes"
        private const val KEY_WIDGET_HAS_MONTH = "widget_has_month"
        private const val KEY_WIDGET_HAS_SESSION = "widget_has_session"
        private const val KEY_WIDGET_DEVICES = "widget_devices"
        private const val KEY_WIDGET_UPDATED_MS = "widget_updated_ms"

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
