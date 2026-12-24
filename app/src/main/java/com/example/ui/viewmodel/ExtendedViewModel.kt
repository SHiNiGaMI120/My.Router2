package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.background.ScheduleManager
import com.example.data.model.AppEventLogEntry
import com.example.data.model.AppScheduleSettings
import com.example.data.model.DhcpSettingsState
import com.example.data.model.DiagnosticProbeResult
import com.example.data.model.ManualOrangePlan
import com.example.data.model.NetworkSettingsState
import com.example.data.model.ParentalControlRule
import com.example.data.model.ParentalControlState
import com.example.data.model.RouterException
import com.example.data.model.SecuritySettingsState
import com.example.data.model.SmsState
import com.example.data.model.SystemInfoState
import com.example.data.model.UsageHistoryPoint
import com.example.data.model.WifiQrConfig
import com.example.data.model.WifiSettingsState
import com.example.data.network.HiLinkClient
import com.example.data.network.HiLinkExtendedApi
import com.example.data.storage.AppPreferencesStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExtendedUiState(
    val parentalState: ParentalControlState = ParentalControlState(),
    val smsState: SmsState = SmsState(),
    val wifiState: WifiSettingsState = WifiSettingsState(),
    val networkState: NetworkSettingsState = NetworkSettingsState(),
    val securityState: SecuritySettingsState = SecuritySettingsState(),
    val dhcpState: DhcpSettingsState = DhcpSettingsState(),
    val systemState: SystemInfoState = SystemInfoState(),
    val diagnosticResults: List<DiagnosticProbeResult> = emptyList(),
    val diagnosticReportText: String = "",
    val manualOrangePlan: ManualOrangePlan = ManualOrangePlan(),
    val schedules: AppScheduleSettings = AppScheduleSettings(),
    val wifiQr: WifiQrConfig = WifiQrConfig(),
    val eventLog: List<AppEventLogEntry> = emptyList(),
    val usageHistory: List<UsageHistoryPoint> = emptyList(),
    val monthlyAlertGb: Int = 0,
    val sessionAlertGb: Int = 0,
    val pinEnabled: Boolean = false,
    val biometricEnabled: Boolean = false,
    val isAppUnlocked: Boolean = true,
    val isBusy: Boolean = false,
    val busyLabel: String? = null,
    val lastMessage: String? = null,
    val lastError: String? = null
)

class ExtendedViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = AppPreferencesStorage(application)
    private var sharedClient: HiLinkClient? = null
    private var api: HiLinkExtendedApi? = null

    private val _uiState = MutableStateFlow(
        ExtendedUiState(
            manualOrangePlan = prefs.getManualOrangePlan(),
            schedules = prefs.getSchedules(),
            wifiQr = prefs.getWifiQrConfig(),
            eventLog = prefs.getEventLog(),
            usageHistory = prefs.getUsageHistory(),
            monthlyAlertGb = prefs.getMonthlyAlertGb(),
            sessionAlertGb = prefs.getSessionAlertGb(),
            pinEnabled = prefs.isPinEnabled(),
            biometricEnabled = prefs.isBiometricEnabled(),
            isAppUnlocked = !prefs.isPinEnabled()
        )
    )
    val uiState: StateFlow<ExtendedUiState> = _uiState.asStateFlow()

    fun attachClient(client: HiLinkClient) {
        if (sharedClient !== client) {
            sharedClient = client
            api = HiLinkExtendedApi(client)
        }
    }

    fun reloadLocalData() {
        _uiState.update {
            it.copy(
                manualOrangePlan = prefs.getManualOrangePlan(),
                schedules = prefs.getSchedules(),
                wifiQr = prefs.getWifiQrConfig(),
                eventLog = prefs.getEventLog(),
                usageHistory = prefs.getUsageHistory(),
                monthlyAlertGb = prefs.getMonthlyAlertGb(),
                sessionAlertGb = prefs.getSessionAlertGb(),
                pinEnabled = prefs.isPinEnabled(),
                biometricEnabled = prefs.isBiometricEnabled()
            )
        }
    }

    fun clearNotices() {
        _uiState.update { it.copy(lastMessage = null, lastError = null) }
    }

    private fun runApiTask(
        label: String,
        eventCategory: String,
        successMessage: String? = null,
        block: suspend (HiLinkExtendedApi) -> Unit
    ) {
        val currentApi = api ?: run {
            _uiState.update { it.copy(lastError = "يرجى الاتصال بالراوتر أولًا لتنفيذ [$label].") }
            return
        }
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true, busyLabel = label, lastError = null, lastMessage = null) }
        viewModelScope.launch {
            try {
                block(currentApi)
                if (!successMessage.isNullOrBlank()) {
                    prefs.appendEvent(eventCategory, successMessage)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = null,
                        lastMessage = successMessage,
                        eventLog = prefs.getEventLog(),
                        usageHistory = prefs.getUsageHistory()
                    )
                }
            } catch (e: RouterException) {
                prefs.appendEvent("خطأ", "$label: ${e.message}")
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = null,
                        lastError = e.message,
                        eventLog = prefs.getEventLog()
                    )
                }
            } catch (e: Exception) {
                val msg = "تعذّر تنفيذ [$label]: ${e.message ?: e.javaClass.simpleName}"
                prefs.appendEvent("خطأ", msg)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = null,
                        lastError = msg,
                        eventLog = prefs.getEventLog()
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 1. Parental Controls (childrenprotect)
    // ------------------------------------------------------------------

    fun loadParentalControls() = runApiTask(
        label = "قراءة التحكم الأسري",
        eventCategory = "التحكم الأسري",
        successMessage = "تم تحديث قواعد التحكم الأسري."
    ) { ext ->
        val state = ext.fetchParentalControls()
        _uiState.update { it.copy(parentalState = state) }
    }

    fun saveParentalRule(rule: ParentalControlRule) = runApiTask(
        label = "حفظ قاعدة التحكم الأسري",
        eventCategory = "التحكم الأسري",
        successMessage = "تم حفظ قاعدة «${rule.deviceName}»."
    ) { ext ->
        val updated = ext.saveParentalRule(_uiState.value.parentalState, rule)
        _uiState.update { it.copy(parentalState = updated) }
    }

    fun deleteParentalRule(ruleId: String) = runApiTask(
        label = "حذف قاعدة التحكم الأسري",
        eventCategory = "التحكم الأسري",
        successMessage = "تم حذف القاعدة بنجاح."
    ) { ext ->
        val updated = ext.deleteParentalRule(_uiState.value.parentalState, ruleId)
        _uiState.update { it.copy(parentalState = updated) }
    }

    // ------------------------------------------------------------------
    // 2. Traffic stats reset
    // ------------------------------------------------------------------

    fun clearTrafficStats(onCleared: () -> Unit = {}) = runApiTask(
        label = "تصفير إحصائيات الاستهلاك",
        eventCategory = "الاستهلاك",
        successMessage = "تم إرسال أمر تصفير إحصائيات الاستهلاك إلى الراوتر."
    ) { ext ->
        ext.clearTrafficStats()
        onCleared()
    }

    // ------------------------------------------------------------------
    // 3. SMS
    // ------------------------------------------------------------------

    fun loadSms() = runApiTask(
        label = "قراءة الرسائل (SMS)",
        eventCategory = "SMS",
        successMessage = "تم تحديث صندوق الرسائل."
    ) { ext ->
        val state = ext.fetchSmsState()
        _uiState.update { it.copy(smsState = state) }
    }

    fun sendSms(phone: String, body: String) {
        if (phone.isBlank() || body.isBlank()) {
            _uiState.update { it.copy(lastError = "يرجى إدخال رقم المستلم ونص الرسالة.") }
            return
        }
        runApiTask(
            label = "إرسال رسالة SMS",
            eventCategory = "SMS",
            successMessage = "تم إرسال الرسالة إلى ${phone.trim()}."
        ) { ext ->
            ext.sendSms(phone.trim(), body)
            val refreshed = runCatching { ext.fetchSmsState() }.getOrNull()
            if (refreshed != null) _uiState.update { it.copy(smsState = refreshed) }
        }
    }

    fun deleteSms(index: String) = runApiTask(
        label = "حذف رسالة SMS",
        eventCategory = "SMS",
        successMessage = "تم حذف الرسالة رقم $index."
    ) { ext ->
        ext.deleteSms(index)
        val refreshed = runCatching { ext.fetchSmsState() }.getOrNull()
        if (refreshed != null) _uiState.update { it.copy(smsState = refreshed) }
    }

    // ------------------------------------------------------------------
    // 4. Device rename / delete (candidates)
    // ------------------------------------------------------------------

    fun renameDevice(mac: String, newName: String, onDone: () -> Unit = {}) {
        if (mac.isBlank() || newName.isBlank()) {
            _uiState.update { it.copy(lastError = "اختر الجهاز وأدخل الاسم الجديد.") }
            return
        }
        runApiTask(
            label = "إعادة تسمية الجهاز",
            eventCategory = "الأجهزة",
            successMessage = "تم إرسال طلب تغيير اسم الجهاز إلى «${newName.trim()}»."
        ) { ext ->
            ext.renameDevice(mac, newName)
            onDone()
        }
    }

    fun deleteOfflineDevice(mac: String, onDone: () -> Unit = {}) {
        if (mac.isBlank()) {
            _uiState.update { it.copy(lastError = "أدخل عنوان MAC صحيحًا للحذف.") }
            return
        }
        runApiTask(
            label = "حذف جهاز غير متصل",
            eventCategory = "الأجهزة",
            successMessage = "تم إرسال طلب حذف الجهاز $mac."
        ) { ext ->
            ext.deleteOfflineDevice(mac)
            onDone()
        }
    }

    // ------------------------------------------------------------------
    // 5. Wi-Fi
    // ------------------------------------------------------------------

    fun loadWifi() = runApiTask(
        label = "قراءة إعدادات الواي فاي",
        eventCategory = "واي فاي",
        successMessage = "تم تحديث إعدادات الواي فاي."
    ) { ext ->
        val state = ext.fetchWifiSettings()
        _uiState.update { it.copy(wifiState = state) }
    }

    fun toggleWifi(enabled: Boolean) = runApiTask(
        label = if (enabled) "تشغيل الواي فاي" else "إيقاف الواي فاي",
        eventCategory = "واي فاي",
        successMessage = if (enabled) "تم تشغيل الواي فاي." else "تم إيقاف الواي فاي."
    ) { ext ->
        ext.toggleWifiEnabled(enabled)
        _uiState.update { it.copy(wifiState = it.wifiState.copy(wifiEnabled = enabled)) }
    }

    fun updateSsid(index: String, ssid: String, password: String, enabled: Boolean) = runApiTask(
        label = "تعديل شبكة SSID$index",
        eventCategory = "واي فاي",
        successMessage = "تم حفظ إعدادات الشبكة SSID$index."
    ) { ext ->
        ext.updateSsidCredentials(_uiState.value.wifiState, index, ssid, password, enabled)
        val refreshed = runCatching { ext.fetchWifiSettings() }.getOrNull()
        if (refreshed != null) _uiState.update { it.copy(wifiState = refreshed) }
    }

    fun toggleGuestWifi(enabled: Boolean) = runApiTask(
        label = if (enabled) "تشغيل شبكة الضيوف" else "إيقاف شبكة الضيوف",
        eventCategory = "واي فاي",
        successMessage = if (enabled) "تم تشغيل شبكة الضيوف." else "تم إيقاف شبكة الضيوف."
    ) { ext ->
        ext.toggleGuestWifi(_uiState.value.wifiState, enabled)
        val refreshed = runCatching { ext.fetchWifiSettings() }.getOrNull()
        if (refreshed != null) {
            _uiState.update { it.copy(wifiState = refreshed) }
        } else {
            _uiState.update { it.copy(wifiState = it.wifiState.copy(guestEnabled = enabled)) }
        }
    }

    fun triggerWps() = runApiTask(
        label = "تشغيل WPS PBC",
        eventCategory = "واي فاي",
        successMessage = "تم إرسال أمر WPS PBC."
    ) { ext ->
        ext.triggerWpsPbc()
    }

    fun updateWifiAdvanced(channel: String, bandwidth: String, mode: String) = runApiTask(
        label = "تعديل إعدادات الواي فاي المتقدمة",
        eventCategory = "واي فاي",
        successMessage = "تم حفظ القناة وعرض النطاق والوضع."
    ) { ext ->
        ext.updateWifiAdvanced(channel, bandwidth, mode)
        val refreshed = runCatching { ext.fetchWifiSettings() }.getOrNull()
        if (refreshed != null) _uiState.update { it.copy(wifiState = refreshed) }
    }

    // ------------------------------------------------------------------
    // 6. Network
    // ------------------------------------------------------------------

    fun loadNetwork() = runApiTask(
        label = "قراءة إعدادات الشبكة",
        eventCategory = "الشبكة",
        successMessage = "تم تحديث إعدادات الشبكة."
    ) { ext ->
        val state = ext.fetchNetworkSettings()
        _uiState.update { it.copy(networkState = state) }
    }

    fun setMobileData(enabled: Boolean) = runApiTask(
        label = "تغيير حالة بيانات الجوال",
        eventCategory = "الشبكة",
        successMessage = if (enabled) "تم تشغيل بيانات الجوال." else "تم إيقاف بيانات الجوال."
    ) { ext ->
        ext.setMobileDataEnabled(enabled)
        _uiState.update { it.copy(networkState = it.networkState.copy(mobileDataEnabled = enabled)) }
    }

    fun setNetworkMode(modeCode: String) = runApiTask(
        label = "تغيير وضع الشبكة",
        eventCategory = "الشبكة",
        successMessage = "تم تحديث وضع الشبكة المفضل."
    ) { ext ->
        ext.setNetworkMode(_uiState.value.networkState, modeCode)
        _uiState.update { it.copy(networkState = it.networkState.copy(networkMode = modeCode)) }
    }

    // ------------------------------------------------------------------
    // 7. Security
    // ------------------------------------------------------------------

    fun loadSecurity() = runApiTask(
        label = "قراءة إعدادات الحماية",
        eventCategory = "الحماية",
        successMessage = "تم تحديث إعدادات الحماية."
    ) { ext ->
        val state = ext.fetchSecuritySettings()
        _uiState.update { it.copy(securityState = state) }
    }

    fun toggleFirewall(enabled: Boolean) = runApiTask(
        label = "جدار الحماية",
        eventCategory = "الحماية",
        successMessage = if (enabled) "تم تفعيل جدار الحماية." else "تم إيقاف جدار الحماية."
    ) { ext ->
        ext.toggleFirewall(_uiState.value.securityState, enabled)
        _uiState.update { it.copy(securityState = it.securityState.copy(firewallEnabled = enabled)) }
    }

    fun toggleUpnp(enabled: Boolean) = runApiTask(
        label = "UPnP",
        eventCategory = "الحماية",
        successMessage = if (enabled) "تم تفعيل UPnP." else "تم إيقاف UPnP."
    ) { ext ->
        ext.toggleUpnp(enabled)
        _uiState.update { it.copy(securityState = it.securityState.copy(upnpEnabled = enabled)) }
    }

    fun toggleSipAlg(enabled: Boolean) = runApiTask(
        label = "SIP ALG",
        eventCategory = "الحماية",
        successMessage = if (enabled) "تم تفعيل SIP ALG." else "تم إيقاف SIP ALG."
    ) { ext ->
        ext.toggleSipAlg(enabled)
        _uiState.update { it.copy(securityState = it.securityState.copy(sipAlgEnabled = enabled)) }
    }

    fun setDmz(enabled: Boolean, ip: String) = runApiTask(
        label = "إعداد DMZ",
        eventCategory = "الحماية",
        successMessage = if (enabled) "تم تفعيل DMZ للعنوان $ip." else "تم إيقاف DMZ."
    ) { ext ->
        ext.setDmz(enabled, ip)
        _uiState.update { it.copy(securityState = it.securityState.copy(dmzEnabled = enabled, dmzIp = ip.trim())) }
    }

    fun addUrlFilter(url: String) {
        if (url.isBlank()) {
            _uiState.update { it.copy(lastError = "أدخل رابط الموقع المراد حظره.") }
            return
        }
        runApiTask(
            label = "إضافة موقع محظور",
            eventCategory = "الحماية",
            successMessage = "تم إرسال طلب حظر الموقع ${url.trim()}."
        ) { ext ->
            ext.addUrlFilter(url.trim())
            val refreshed = runCatching { ext.fetchSecuritySettings() }.getOrNull()
            if (refreshed != null) _uiState.update { it.copy(securityState = refreshed) }
        }
    }

    // ------------------------------------------------------------------
    // 8. DHCP & EasyMesh
    // ------------------------------------------------------------------

    fun loadDhcp() = runApiTask(
        label = "قراءة DHCP وMesh",
        eventCategory = "DHCP",
        successMessage = "تم تحديث إعدادات DHCP وMesh."
    ) { ext ->
        val state = ext.fetchDhcpAndMesh()
        _uiState.update { it.copy(dhcpState = state) }
    }

    fun updateDhcpLease(leaseSeconds: String) = runApiTask(
        label = "تعديل مدة إيجار DHCP",
        eventCategory = "DHCP",
        successMessage = "تم تحديث مدة الإيجار إلى $leaseSeconds ثانية."
    ) { ext ->
        ext.updateDhcpLease(_uiState.value.dhcpState, leaseSeconds)
        _uiState.update { it.copy(dhcpState = it.dhcpState.copy(leaseTimeSeconds = leaseSeconds)) }
    }

    fun pinStaticIp(mac: String, ip: String) {
        if (mac.isBlank() || ip.isBlank()) {
            _uiState.update { it.copy(lastError = "اختر الجهاز وأدخل عنوان IP المطلوب تثبيته.") }
            return
        }
        runApiTask(
            label = "تثبيت عنوان IP",
            eventCategory = "DHCP",
            successMessage = "تم إرسال طلب تثبيت $ip للجهاز $mac."
        ) { ext ->
            ext.pinStaticIp(mac, ip)
            val refreshed = runCatching { ext.fetchDhcpAndMesh() }.getOrNull()
            if (refreshed != null) _uiState.update { it.copy(dhcpState = refreshed) }
        }
    }

    // ------------------------------------------------------------------
    // 9. System
    // ------------------------------------------------------------------

    fun loadSystem() = runApiTask(
        label = "قراءة معلومات النظام",
        eventCategory = "النظام",
        successMessage = "تم تحديث معلومات النظام."
    ) { ext ->
        val state = ext.fetchSystemInfo()
        _uiState.update { it.copy(systemState = state) }
    }

    fun runPing(targetHost: String) = runApiTask(
        label = "فحص Ping",
        eventCategory = "النظام"
    ) { ext ->
        val res = ext.runPingDiagnostic(targetHost.ifBlank { "192.168.1.1" })
        _uiState.update { it.copy(lastMessage = "نتيجة Ping: $res") }
    }

    fun checkUpdate() = runApiTask(
        label = "فحص تحديثات الراوتر",
        eventCategory = "النظام"
    ) { ext ->
        val res = ext.checkRouterUpdate()
        _uiState.update {
            it.copy(
                systemState = it.systemState.copy(updateStatus = res),
                lastMessage = "حالة التحديث: $res"
            )
        }
    }

    fun setScheduledReboot(hour: Int, minute: Int, enabled: Boolean) = runApiTask(
        label = "جدولة إعادة التشغيل بالراوتر",
        eventCategory = "النظام",
        successMessage = if (enabled) "تم تفعيل إعادة التشغيل المجدولة الساعة %02d:%02d.".format(hour, minute)
        else "تم إيقاف إعادة التشغيل المجدولة بالراوتر."
    ) { ext ->
        ext.setRouterScheduledReboot(hour, minute, enabled)
    }

    fun changeAdminPassword(oldPass: String, newPass: String) {
        if (oldPass.isEmpty() || newPass.length < 8) {
            _uiState.update { it.copy(lastError = "أدخل كلمة المرور الحالية وكلمة مرور جديدة (8 أحرف على الأقل).") }
            return
        }
        runApiTask(
            label = "تغيير كلمة مرور الأدمن",
            eventCategory = "النظام",
            successMessage = "تم إرسال أمر تغيير كلمة مرور الأدمن. حدّث بيانات الدخول إذا تغيرت."
        ) { ext ->
            ext.changeAdminPassword(oldPass, newPass)
        }
    }

    fun changeSimPin(oldPin: String, newPin: String) {
        if (oldPin.length < 4 || newPin.length < 4) {
            _uiState.update { it.copy(lastError = "أدخل رمز PIN الحالي والجديد (4 أرقام على الأقل).") }
            return
        }
        runApiTask(
            label = "تغيير PIN الشريحة",
            eventCategory = "النظام",
            successMessage = "تم إرسال طلب تغيير PIN الشريحة."
        ) { ext ->
            ext.changeSimPin(oldPin, newPin)
        }
    }

    fun restoreFactoryDefaults() = runApiTask(
        label = "استعادة ضبط المصنع",
        eventCategory = "النظام",
        successMessage = "تم إرسال أمر استعادة ضبط المصنع للراوتر."
    ) { ext ->
        ext.restoreFactoryDefaults()
    }

    // ------------------------------------------------------------------
    // 10. Read-only Diagnostic Scan (51 GET endpoints, tag names only)
    // ------------------------------------------------------------------

    fun runDiagnosticScan() = runApiTask(
        label = "الفحص التشخيصي الشامل (GET فقط)",
        eventCategory = "صيانة"
    ) { ext ->
        val results = ext.runDiagnosticScan()
        val report = results.joinToString("\n") { r ->
            val tagsStr = if (r.tagNames.isEmpty()) "[]" else "[${r.tagNames.joinToString(",")}]"
            val noteStr = r.note?.let { " | $it" }.orEmpty()
            "${r.endpoint} | HTTP=${r.httpCode ?: "—"} | err=${r.errorCode ?: "—"} | ${r.byteSize}B | tags=$tagsStr$noteStr"
        }
        val okCount = results.count { it.httpCode in 200..299 && it.errorCode == null && it.byteSize > 0 }
        _uiState.update {
            it.copy(
                diagnosticResults = results,
                diagnosticReportText = report,
                lastMessage = "اكتمل الفحص: استجاب $okCount من أصل ${results.size} مسارًا (أسماء الوسوم فقط بدون قيم)."
            )
        }
        prefs.appendEvent("صيانة", "فحص تشخيصي: $okCount/${results.size} مسارًا متاحًا.")
    }

    // ------------------------------------------------------------------
    // 11. Local Features (Orange manual quota, Alerts, Schedules, QR, Lock, Log, Backup)
    // ------------------------------------------------------------------

    fun saveManualOrangePlan(remainingGb: Double?, renewalDateEpochMs: Long?) {
        val plan = ManualOrangePlan(
            remainingGb = remainingGb?.takeIf { it.isFinite() && it >= 0.0 },
            renewalDateEpochMs = renewalDateEpochMs,
            lastUpdatedEpochMs = System.currentTimeMillis()
        )
        prefs.saveManualOrangePlan(plan)
        prefs.appendEvent("باقة أورنج", "تم تحديث الرصيد اليدوي.")
        _uiState.update {
            it.copy(
                manualOrangePlan = plan,
                eventLog = prefs.getEventLog(),
                lastMessage = "تم حفظ باقة أورنج اليدوية محليًا."
            )
        }
    }

    fun setMonthlyAlertGb(gb: Int) {
        prefs.setMonthlyAlertGb(gb)
        _uiState.update {
            it.copy(
                monthlyAlertGb = gb,
                lastMessage = if (gb > 0) "تنبيه الاستهلاك الشهري عند 90% من $gb GB." else "تم إيقاف تنبيه الاستهلاك الشهري."
            )
        }
    }

    fun setSessionAlertGb(gb: Int) {
        prefs.setSessionAlertGb(gb)
        _uiState.update {
            it.copy(
                sessionAlertGb = gb,
                lastMessage = if (gb > 0) "تنبيه الجلسة عند $gb GB." else "تم إيقاف تنبيه الجلسة."
            )
        }
    }

    fun saveSchedules(settings: AppScheduleSettings) {
        prefs.saveSchedules(settings)
        ScheduleManager.syncAll(getApplication(), settings)
        prefs.appendEvent("جدولة", "تم تحديث وحفظ الجداول المحلية.")
        _uiState.update {
            it.copy(
                schedules = settings,
                eventLog = prefs.getEventLog(),
                lastMessage = "تم حفظ الجداول وتحديث المنبّهات."
            )
        }
    }

    fun saveWifiQr(config: WifiQrConfig) {
        prefs.saveWifiQrConfig(config)
        _uiState.update {
            it.copy(
                wifiQr = config,
                lastMessage = "تم حفظ بيانات QR للواي فاي مشفرة محليًا."
            )
        }
    }

    fun setPin(pin: String): Boolean {
        val clean = pin.trim()
        if (clean.length !in 4..6 || !clean.all { it.isDigit() }) {
            _uiState.update { it.copy(lastError = "رمز PIN يجب أن يكون من 4 إلى 6 أرقام.") }
            return false
        }
        prefs.setPin(clean)
        prefs.appendEvent("أمان", "تم تفعيل قفل التطبيق برمز PIN.")
        _uiState.update {
            it.copy(
                pinEnabled = true,
                eventLog = prefs.getEventLog(),
                lastMessage = "تم تفعيل قفل التطبيق برمز PIN (مخزن كـ SHA-256 فقط)."
            )
        }
        return true
    }

    fun clearPin() {
        prefs.clearPin()
        prefs.appendEvent("أمان", "تم إلغاء قفل التطبيق.")
        _uiState.update {
            it.copy(
                pinEnabled = false,
                biometricEnabled = false,
                isAppUnlocked = true,
                eventLog = prefs.getEventLog(),
                lastMessage = "تم إيقاف قفل التطبيق."
            )
        }
    }

    fun verifyPin(pin: String): Boolean = prefs.verifyPin(pin)

    fun setBiometricEnabled(enabled: Boolean) {
        prefs.setBiometricEnabled(enabled)
        _uiState.update {
            it.copy(
                biometricEnabled = enabled,
                lastMessage = if (enabled) "تم تفعيل فتح التطبيق بالبصمة." else "تم إيقاف فتح التطبيق بالبصمة."
            )
        }
    }

    fun unlockApp() {
        _uiState.update { it.copy(isAppUnlocked = true) }
    }

    fun clearEventLog() {
        prefs.clearEventLog()
        _uiState.update {
            it.copy(
                eventLog = emptyList(),
                lastMessage = "تم مسح سجل الأحداث."
            )
        }
    }

    fun exportSafeBackup(): String {
        prefs.appendEvent("نسخ احتياطي", "تم نسخ الإعدادات الآمنة للحافظة.")
        _uiState.update {
            it.copy(
                eventLog = prefs.getEventLog(),
                lastMessage = "تم نسخ النسخة الاحتياطية الآمنة (بدون كلمات مرور أو PIN)."
            )
        }
        return prefs.exportSafeBackupJson()
    }

    fun importSafeBackup(rawJson: String) {
        val result = prefs.importSafeBackupJson(rawJson)
        result.fold(
            onSuccess = {
                val sched = prefs.getSchedules()
                ScheduleManager.syncAll(getApplication(), sched)
                prefs.appendEvent("نسخ احتياطي", "تم استعادة الإعدادات الآمنة.")
                reloadLocalData()
                _uiState.update { it.copy(lastMessage = "تمت استعادة الإعدادات الآمنة بنجاح.") }
            },
            onFailure = { err ->
                _uiState.update { it.copy(lastError = "فشلت الاستعادة: ${err.message ?: "صيغة غير صالحة"}") }
            }
        )
    }
}
