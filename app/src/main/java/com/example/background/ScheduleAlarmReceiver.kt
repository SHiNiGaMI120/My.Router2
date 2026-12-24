package com.example.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.network.HiLinkClient
import com.example.data.network.HiLinkExtendedApi
import com.example.data.network.LocalNetworkHelper
import com.example.data.storage.AppPreferencesStorage
import com.example.data.storage.CredentialStorage
import com.example.util.AppNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ScheduleAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pendingResult = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(Dispatchers.IO).launch {
            val prefs = AppPreferencesStorage(appContext)
            val schedules = prefs.getSchedules()
            try {
                // Re-arm immediately so the schedule never dies even if phone is currently offline
                ScheduleManager.syncAll(appContext, schedules)

                val networkHelper = LocalNetworkHelper(appContext)
                if (!networkHelper.isConnectedToWifiOrLan()) {
                    if (action != ScheduleManager.ACTION_PERIODIC_MONITOR) {
                        prefs.appendEvent("جدولة", "تعذّر تنفيذ [$action]: الهاتف غير متصل بواي فاي الراوتر.")
                    }
                    return@launch
                }

                val creds = CredentialStorage(appContext).load() ?: return@launch
                val client = HiLinkClient(networkHelper)
                val extApi = HiLinkExtendedApi(client)

                when (action) {
                    ScheduleManager.ACTION_DAILY_REBOOT -> {
                        client.login(creds)
                        client.rebootRouter()
                        prefs.appendEvent("جدولة", "تم تنفيذ إعادة التشغيل اليومية المجدولة.")
                        AppNotificationHelper.showNotification(
                            appContext, 2001, AppNotificationHelper.CHANNEL_SCHEDULES,
                            "إعادة تشغيل مجدولة", "تم إرسال أمر إعادة تشغيل الراوتر."
                        )
                    }
                    ScheduleManager.ACTION_BLOCK_START -> {
                        if (schedules.blockDeviceMac.isBlank()) return@launch
                        client.login(creds)
                        client.setDeviceBlocked(
                            macAddress = schedules.blockDeviceMac,
                            hostName = schedules.blockDeviceName.ifBlank { schedules.blockDeviceMac },
                            block = true
                        )
                        val msg = "تم حظر ${schedules.blockDeviceName.ifBlank { schedules.blockDeviceMac }} حسب الجدول."
                        prefs.appendEvent("حظر مجدول", msg)
                        AppNotificationHelper.showNotification(
                            appContext, 2002, AppNotificationHelper.CHANNEL_SCHEDULES,
                            "حظر مجدول من التطبيق", msg
                        )
                    }
                    ScheduleManager.ACTION_BLOCK_END -> {
                        if (schedules.blockDeviceMac.isBlank()) return@launch
                        client.login(creds)
                        client.setDeviceBlocked(
                            macAddress = schedules.blockDeviceMac,
                            hostName = schedules.blockDeviceName.ifBlank { schedules.blockDeviceMac },
                            block = false
                        )
                        val msg = "تم فك حظر ${schedules.blockDeviceName.ifBlank { schedules.blockDeviceMac }} حسب الجدول."
                        prefs.appendEvent("حظر مجدول", msg)
                        AppNotificationHelper.showNotification(
                            appContext, 2003, AppNotificationHelper.CHANNEL_SCHEDULES,
                            "فك حظر مجدول", msg
                        )
                    }
                    ScheduleManager.ACTION_WIFI_OFF -> {
                        client.login(creds)
                        extApi.toggleWifiEnabled(false)
                        prefs.appendEvent("جدولة", "تم إيقاف الواي فاي حسب الجدول.")
                        AppNotificationHelper.showNotification(
                            appContext, 2004, AppNotificationHelper.CHANNEL_SCHEDULES,
                            "جدولة الواي فاي", "تم إيقاف الواي فاي حسب الموعد."
                        )
                    }
                    ScheduleManager.ACTION_WIFI_ON -> {
                        client.login(creds)
                        extApi.toggleWifiEnabled(true)
                        prefs.appendEvent("جدولة", "تم تشغيل الواي فاي حسب الجدول.")
                        AppNotificationHelper.showNotification(
                            appContext, 2005, AppNotificationHelper.CHANNEL_SCHEDULES,
                            "جدولة الواي فاي", "تم تشغيل الواي فاي حسب الموعد."
                        )
                    }
                    ScheduleManager.ACTION_PERIODIC_MONITOR -> {
                        runBackgroundChecks(appContext, client, extApi, creds, prefs)
                    }
                }
            } catch (e: Exception) {
                val msg = e.message?.take(180) ?: e.javaClass.simpleName
                if (action == ScheduleManager.ACTION_PERIODIC_MONITOR) {
                    val wasOnline = prefs.getLastRouterOnlineState()
                    if (wasOnline == true) {
                        prefs.setLastRouterOnlineState(false)
                        prefs.appendEvent("اتصال", "انقطع الاتصال بالراوتر.")
                        AppNotificationHelper.showNotification(
                            appContext, 3001, AppNotificationHelper.CHANNEL_ALERTS,
                            "الراوتر فصل", "تعذّر الوصول إلى راوتر Flybox الآن."
                        )
                    }
                } else {
                    prefs.appendEvent("خطأ جدولة", "فشل [$action]: $msg")
                    AppNotificationHelper.showNotification(
                        appContext, 2099, AppNotificationHelper.CHANNEL_SCHEDULES,
                        "فشل تنفيذ مهمة مجدولة", msg
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun runBackgroundChecks(
        context: Context,
        client: HiLinkClient,
        extApi: HiLinkExtendedApi,
        creds: com.example.data.model.RouterCredentials,
        prefs: AppPreferencesStorage
    ) {
        client.login(creds)
        val snap = client.fetchDashboardSnapshot()

        // 1. Router back online alert
        if (prefs.getLastRouterOnlineState() == false) {
            prefs.appendEvent("اتصال", "عاد الاتصال بالراوتر.")
            AppNotificationHelper.showNotification(
                context, 3001, AppNotificationHelper.CHANNEL_ALERTS,
                "الراوتر عاد للاتصال", "عاد راوتر Flybox للعمل عبر الشبكة المحلية."
            )
        }
        prefs.setLastRouterOnlineState(true)

        // 2. New device detection (first run stores baseline without alerting)
        val currentMacs = snap.connectedDevices.map { it.macAddress.uppercase() }.toSet()
        if (!prefs.hasInitializedKnownMacs()) {
            if (currentMacs.isNotEmpty()) prefs.saveKnownMacs(currentMacs)
        } else if (currentMacs.isNotEmpty()) {
            val known = prefs.getKnownMacs()
            val newDevices = snap.connectedDevices.filter { !known.contains(it.macAddress.uppercase()) }
            if (newDevices.isNotEmpty()) {
                val names = newDevices.joinToString("، ") { it.displayName }
                prefs.appendEvent("جهاز جديد", "اتصل: $names")
                AppNotificationHelper.showNotification(
                    context, 3002, AppNotificationHelper.CHANNEL_ALERTS,
                    "جهاز جديد متصل بالشبكة", names
                )
                prefs.saveKnownMacs(known + currentMacs)
            }
        }

        // 3. Weak signal alert
        if (snap.status.isConnected && snap.status.signalBars in 1..2) {
            prefs.appendEvent("إشارة", "الإشارة ضعيفة (${snap.status.signalBars}/${snap.status.maxSignalBars}).")
            AppNotificationHelper.showNotification(
                context, 3003, AppNotificationHelper.CHANNEL_ALERTS,
                "إشارة الراوتر ضعيفة", "مستوى الإشارة الآن ${snap.status.signalBars} من ${snap.status.maxSignalBars}."
            )
        }

        // 4. Monthly & session quota alerts
        if (snap.traffic.hasMonthlyStats) {
            val monthBytes = snap.traffic.monthDownloadBytes + snap.traffic.monthUploadBytes
            prefs.recordUsagePoint(monthBytes)
            val thresholdGb = prefs.getMonthlyAlertGb()
            if (thresholdGb > 0) {
                val monthGb = monthBytes / (1024.0 * 1024.0 * 1024.0)
                val alertKey = "${thresholdGb}_${snap.traffic.monthStartDate.orEmpty()}"
                if (monthGb >= thresholdGb * 0.9 && prefs.getLastMonthlyAlertKey() != alertKey) {
                    prefs.setLastMonthlyAlertKey(alertKey)
                    val msg = "الاستهلاك الشهري وصل إلى ${"%.1f".format(monthGb)} GB (الحد: $thresholdGb GB)."
                    prefs.appendEvent("استهلاك", msg)
                    AppNotificationHelper.showNotification(
                        context, 3004, AppNotificationHelper.CHANNEL_ALERTS,
                        "اقتربت من الحد الشهري", msg
                    )
                }
            }
        }

        if (snap.traffic.hasSessionStats) {
            val lastSecs = prefs.getLastSessionConnectSeconds()
            if (lastSecs > 0 && snap.traffic.currentConnectSeconds < lastSecs) {
                prefs.setSessionAlertFired(false)
            }
            prefs.setLastSessionConnectSeconds(snap.traffic.currentConnectSeconds)
            val sessThreshold = prefs.getSessionAlertGb()
            if (sessThreshold > 0 && !prefs.wasSessionAlertFired()) {
                val sessGb = (snap.traffic.currentDownloadBytes + snap.traffic.currentUploadBytes) / (1024.0 * 1024.0 * 1024.0)
                if (sessGb >= sessThreshold) {
                    prefs.setSessionAlertFired(true)
                    val msg = "تجاوز استهلاك الجلسة الحالية $sessThreshold GB."
                    prefs.appendEvent("استهلاك جلسة", msg)
                    AppNotificationHelper.showNotification(
                        context, 3005, AppNotificationHelper.CHANNEL_ALERTS,
                        "تنبيه استهلاك الجلسة", msg
                    )
                }
            }
        }

        // 5. New SMS check
        runCatching {
            val sms = extApi.fetchSmsState()
            val maxIdx = sms.messages.mapNotNull { it.index.toIntOrNull() }.maxOrNull() ?: -1
            val prevIdx = prefs.getLastSeenSmsIndex()
            if (prevIdx == -1 && maxIdx >= 0) {
                prefs.setLastSeenSmsIndex(maxIdx)
            } else if (maxIdx > prevIdx) {
                prefs.setLastSeenSmsIndex(maxIdx)
                val newest = sms.messages.firstOrNull()
                val text = "رسالة جديدة من ${newest?.phone ?: "غير معروف"}"
                prefs.appendEvent("SMS", text)
                AppNotificationHelper.showNotification(
                    context, 3006, AppNotificationHelper.CHANNEL_ALERTS,
                    "رسالة SMS جديدة على الراوتر", text
                )
            }
        }
    }
}
