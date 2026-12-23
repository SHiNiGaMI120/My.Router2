package com.example.data.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.network.AdvancedRouterApi
import com.example.data.network.HiLinkClient
import com.example.data.network.LocalNetworkHelper
import com.example.data.notify.RouterNotifier
import com.example.data.storage.CredentialStorage
import com.example.data.storage.FeatureSettingsStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class RouterAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action ?: return
        val settingsStorage = FeatureSettingsStorage(appContext)
        val settings = settingsStorage.load()

        if (action == Intent.ACTION_BOOT_COMPLETED) {
            RouterScheduler.scheduleAll(appContext, settings)
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val credentials = CredentialStorage(appContext).load()
                if (credentials != null) {
                    val client = HiLinkClient(LocalNetworkHelper(appContext))
                    client.login(credentials)
                    when (action) {
                        RouterScheduler.ACTION_REBOOT -> {
                            client.rebootRouter()
                            RouterNotifier.notify(
                                appContext, 5001,
                                "إعادة تشغيل مجدولة",
                                "تم إرسال أمر إعادة تشغيل الراوتر في الوقت المجدول."
                            )
                        }
                        RouterScheduler.ACTION_BLOCK_START,
                        RouterScheduler.ACTION_BLOCK_END -> {
                            val block = action == RouterScheduler.ACTION_BLOCK_START
                            if (settings.scheduledBlockMac.isNotBlank()) {
                                client.setDeviceBlocked(
                                    macAddress = settings.scheduledBlockMac,
                                    hostName = settings.scheduledBlockHostName
                                        .ifBlank { "جهاز مجدول" },
                                    block = block
                                )
                                RouterNotifier.notify(
                                    appContext, 5002,
                                    if (block) "حظر مجدول" else "فك حظر مجدول",
                                    if (block) "تم حظر الجهاز في الوقت المجدول."
                                    else "تم فك حظر الجهاز في الوقت المجدول."
                                )
                            }
                        }
                        ACTION_WIFI_ON, ACTION_WIFI_OFF -> {
                            val enable = action == ACTION_WIFI_ON
                            AdvancedRouterApi(client).setWifiEnabled(enable)
                            RouterNotifier.notify(
                                appContext, 5003,
                                "جدولة الواي فاي",
                                if (enable) "تم تشغيل الواي فاي في الوقت المجدول."
                                else "تم إيقاف الواي فاي في الوقت المجدول."
                            )
                        }
                        RouterScheduler.ACTION_DEVICE_CHECK -> {
                            val snapshot = client.fetchDashboardSnapshot()
                            FeatureAlertChecker.check(appContext, settingsStorage, snapshot)
                        }
                    }
                }
            } catch (_: Exception) {
                // Scheduled work is best-effort: phone may be off the router Wi-Fi.
            } finally {
                // Re-arm daily/check alarms for the next occurrence.
                RouterScheduler.scheduleAll(appContext, settingsStorage.load())
                pendingResult.finish()
            }
        }
    }
    companion object {
        const val ACTION_WIFI_ON = "com.example.action.WIFI_ON"
        const val ACTION_WIFI_OFF = "com.example.action.WIFI_OFF"
    }
}
