package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.BlockedDevice
import com.example.data.model.ConnectedDevice
import com.example.data.model.DashboardSnapshot
import com.example.data.model.DataPlanSettings
import com.example.data.model.FeatureSettings
import com.example.data.model.GuestWifiState
import com.example.data.model.RouterSms
import com.example.data.model.RouterCredentials
import com.example.data.model.RouterErrorType
import com.example.data.model.RouterException
import com.example.data.model.WifiBand
import com.example.data.network.HiLinkClient
import com.example.data.network.LocalNetworkHelper
import com.example.data.storage.CredentialStorage
import com.example.data.schedule.FeatureAlertChecker
import com.example.data.schedule.RouterScheduler
import com.example.data.storage.FeatureSettingsStorage
import com.example.data.storage.QuotaStorage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class AppTab {
    DASHBOARD,
    DEVICES,
    BLOCKED,
    ORANGE,
    ADVANCED
}

enum class BandFilter {
    ALL,
    BAND_24,
    BAND_5,
    ETHERNET
}

sealed interface PendingConfirmAction {
    data class BlockDevice(val device: ConnectedDevice) : PendingConfirmAction
    data class UnblockConnectedDevice(val device: ConnectedDevice) : PendingConfirmAction
    data class UnblockBlockedDevice(val device: BlockedDevice) : PendingConfirmAction
    data object DeleteSavedCredentials : PendingConfirmAction
    data object RebootRouter : PendingConfirmAction
}

data class FeedbackBanner(
    val message: String,
    val isError: Boolean = false
)

data class RouterUiState(
    val isAuthenticated: Boolean = false,
    val activeTab: AppTab = AppTab.DASHBOARD,
    // Login form fields (never hardcoded with real passwords!)
    val hostInput: String = CredentialStorage.DEFAULT_HOST,
    val usernameInput: String = "",
    val passwordInput: String = "",
    val hasSavedCredentials: Boolean = false,
    val isLoggingIn: Boolean = false,
    val loginError: String? = null,
    // Live router data
    val snapshot: DashboardSnapshot = DashboardSnapshot(),
    val isRefreshing: Boolean = false,
    val isPerformingAction: Boolean = false,
    val isRebooting: Boolean = false,
    val activeActionMac: String? = null,
    val refreshError: String? = null,
    val autoRefreshCountdownSec: Int = 10,
    // Search & filter
    val searchQuery: String = "",
    val bandFilter: BandFilter = BandFilter.ALL,
    // Data plan settings (saved locally)
    val dataPlan: DataPlanSettings = DataPlanSettings(),
    val showPlanSettingsDialog: Boolean = false,
    val planSettingsError: String? = null,
    // Dialogs & feedback
    val pendingConfirm: PendingConfirmAction? = null,
    val feedbackBanner: FeedbackBanner? = null,
    // Sanitized MAC filter structure diagnostic
    val macFilterStructureText: String? = null,
    val isLoadingMacStructure: Boolean = false,
    // Feature settings (alerts, schedules, QR, manual package)
    val featureSettings: FeatureSettings = FeatureSettings(),
    val smsInbox: List<RouterSms> = emptyList(),
    val smsMessage: String? = null,
    val isLoadingSms: Boolean = false,
    val guestWifi: GuestWifiState? = null,
    val isLoadingGuestWifi: Boolean = false
) {
    val filteredConnectedDevices: List<ConnectedDevice>
        get() {
            val q = searchQuery.trim().lowercase()
            return snapshot.connectedDevices.filter { device ->
                val matchesBand = when (bandFilter) {
                    BandFilter.ALL -> true
                    BandFilter.BAND_24 -> device.band == WifiBand.BAND_24_GHZ
                    BandFilter.BAND_5 -> device.band == WifiBand.BAND_5_GHZ
                    BandFilter.ETHERNET -> device.band == WifiBand.ETHERNET
                }
                val matchesQuery = q.isEmpty() ||
                    device.displayName.lowercase().contains(q) ||
                    device.ipAddress.lowercase().contains(q) ||
                    device.macAddress.lowercase().contains(q)
                matchesBand && matchesQuery
            }
        }
}

class RouterViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = CredentialStorage(application)
    private val quotaStorage = QuotaStorage(application)
    private val featureStorage = FeatureSettingsStorage(application)
    private val localNetworkHelper = LocalNetworkHelper(application)
    private val client = HiLinkClient(localNetworkHelper)

    /** Shared authenticated client for the advanced settings screen. */
    val hiLinkClient: HiLinkClient
        get() = client

    private val _uiState = MutableStateFlow(RouterUiState())
    val uiState: StateFlow<RouterUiState> = _uiState.asStateFlow()

    private var autoRefreshJob: Job? = null
    private var feedbackClearJob: Job? = null
    private var isForegroundActive = false

    init {
        val saved = storage.load()
        val savedPlan = quotaStorage.load()
        _uiState.update {
            it.copy(
                hostInput = saved?.host ?: it.hostInput,
                usernameInput = saved?.username ?: it.usernameInput,
                passwordInput = saved?.password ?: it.passwordInput,
                hasSavedCredentials = saved != null,
                dataPlan = savedPlan,
                featureSettings = featureStorage.load()
            )
        }
    }

    fun openPlanSettings() {
        _uiState.update { it.copy(showPlanSettingsDialog = true, planSettingsError = null) }
    }

    fun dismissPlanSettings() {
        _uiState.update { it.copy(showPlanSettingsDialog = false, planSettingsError = null) }
    }

    fun saveDataPlan(quotaGbText: String, renewalDayText: String) {
        val normalizedGb = quotaGbText.trim().replace(',', '.')
        val gb = normalizedGb.toDoubleOrNull()
        if (gb == null || !gb.isFinite() || gb <= 0.0 || gb > DataPlanSettings.MAX_QUOTA_GB) {
            _uiState.update { it.copy(planSettingsError = "أدخل حجم باقة صحيحًا بين 0.1 و100000 جيجا.") }
            return
        }
        val day = renewalDayText.trim().toIntOrNull()
        if (day == null || day !in 1..31) {
            _uiState.update { it.copy(planSettingsError = "أدخل يوم تجديد بين 1 و31.") }
            return
        }
        val settings = DataPlanSettings(quotaGb = gb, renewalDay = day)
        quotaStorage.save(settings)
        _uiState.update {
            it.copy(
                dataPlan = settings,
                showPlanSettingsDialog = false,
                planSettingsError = null
            )
        }
        showBanner("تم حفظ إعدادات الباقة بنجاح.", isError = false)
    }

    fun clearDataPlan() {
        quotaStorage.clear()
        _uiState.update {
            it.copy(
                dataPlan = DataPlanSettings(),
                showPlanSettingsDialog = false,
                planSettingsError = null
            )
        }
        showBanner("تم مسح إعدادات الباقة.", isError = false)
    }

    fun onHostChanged(value: String) {
        _uiState.update { it.copy(hostInput = value, loginError = null) }
    }

    fun onUsernameChanged(value: String) {
        _uiState.update { it.copy(usernameInput = value, loginError = null) }
    }

    fun onPasswordChanged(value: String) {
        _uiState.update { it.copy(passwordInput = value, loginError = null) }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onBandFilterChanged(filter: BandFilter) {
        _uiState.update { it.copy(bandFilter = filter) }
    }

    fun requestConfirmAction(action: PendingConfirmAction) {
        _uiState.update { it.copy(pendingConfirm = action) }
    }

    fun dismissConfirmAction() {
        _uiState.update { it.copy(pendingConfirm = null) }
    }

    fun dismissBanner() {
        feedbackClearJob?.cancel()
        _uiState.update { it.copy(feedbackBanner = null) }
    }

    fun fetchMacFilterStructure(onReady: (String) -> Unit) {
        if (_uiState.value.isLoadingMacStructure) return
        _uiState.update { it.copy(isLoadingMacStructure = true) }
        viewModelScope.launch {
            try {
                val structure = client.fetchMacFilterExStructure()
                _uiState.update {
                    it.copy(
                        macFilterStructureText = structure,
                        isLoadingMacStructure = false
                    )
                }
                onReady(structure)
                showBanner("تم جلب بنية قائمة الحظر ونسخها للحافظة.", isError = false)
            } catch (e: RouterException) {
                _uiState.update { it.copy(isLoadingMacStructure = false) }
                showBanner(e.message, isError = true)
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoadingMacStructure = false) }
                showBanner("تعذّر جلب بنية قائمة الحظر من الراوتر.", isError = true)
            }
        }
    }

    private fun showBanner(message: String, isError: Boolean = false) {
        feedbackClearJob?.cancel()
        _uiState.update { it.copy(feedbackBanner = FeedbackBanner(message, isError)) }
        feedbackClearJob = viewModelScope.launch {
            delay(4500)
            _uiState.update { state ->
                if (state.feedbackBanner?.message == message) state.copy(feedbackBanner = null)
                else state
            }
        }
    }

    fun connectAndLogin() {
        val state = _uiState.value
        if (state.isLoggingIn) return
        val host = LocalNetworkHelper.normalizeHost(state.hostInput)
        val user = state.usernameInput.trim()
        val pass = state.passwordInput

        if (host.isBlank()) {
            _uiState.update { it.copy(loginError = "يرجى إدخال عنوان الراوتر المحلي (مثل 192.168.1.1).") }
            return
        }
        if (!LocalNetworkHelper.isAllowedLocalHost(host)) {
            _uiState.update { it.copy(loginError = "يُسمح فقط بعناوين الشبكة المحلية الخاصة (مثل 192.168.1.1).") }
            return
        }
        if (user.isBlank() || pass.isEmpty()) {
            _uiState.update { it.copy(loginError = "يرجى إدخال اسم المستخدم وكلمة المرور.") }
            return
        }

        val credentials = RouterCredentials(host = host, username = user, password = pass)

        // Set busy flag synchronously before launching to prevent double-taps
        _uiState.update { it.copy(isLoggingIn = true, loginError = null) }
        viewModelScope.launch {
            try {
                client.login(credentials)
                storage.save(credentials)
                val snapshot = client.fetchDashboardSnapshot()
                FeatureAlertChecker.check(getApplication<Application>(), featureStorage, snapshot)
                _uiState.update {
                    it.copy(
                        isLoggingIn = false,
                        isAuthenticated = true,
                        hasSavedCredentials = true,
                        hostInput = host,
                        snapshot = snapshot,
                        refreshError = null,
                        autoRefreshCountdownSec = AUTO_REFRESH_SECONDS,
                        activeTab = AppTab.DASHBOARD
                    )
                }
                startAutoRefreshIfNeeded()
                showBanner("تم الاتصال بالراوتر بنجاح.")
            } catch (e: RouterException) {
                _uiState.update {
                    it.copy(
                        isLoggingIn = false,
                        isAuthenticated = false,
                        loginError = e.message
                    )
                }
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isLoggingIn = false,
                        isAuthenticated = false,
                        loginError = "تعذّر الاتصال بالراوتر. تحقق من اتصال الواي فاي والعنوان."
                    )
                }
            }
        }
    }

    fun confirmDeleteSavedCredentials() {
        storage.clear()
        client.clearSession()
        stopAutoRefresh()
        _uiState.update {
            it.copy(
                pendingConfirm = null,
                hostInput = CredentialStorage.DEFAULT_HOST,
                usernameInput = "",
                passwordInput = "",
                hasSavedCredentials = false,
                loginError = null,
                isAuthenticated = false,
                snapshot = DashboardSnapshot()
            )
        }
        showBanner("تم حذف البيانات المحفوظة بنجاح.")
    }

    fun logout() {
        stopAutoRefresh()
        viewModelScope.launch {
            client.logout()
            _uiState.update {
                it.copy(
                    isAuthenticated = false,
                    refreshError = null,
                    snapshot = DashboardSnapshot(),
                    activeTab = AppTab.DASHBOARD,
                    pendingConfirm = null
                )
            }
        }
    }

    fun refreshNow() {
        val state = _uiState.value
        if (!state.isAuthenticated || state.isRefreshing || state.isPerformingAction || state.isRebooting || state.isLoggingIn) return
        _uiState.update { it.copy(isRefreshing = true) }
        viewModelScope.launch {
            performRefresh()
        }
    }

    private suspend fun performRefresh() {
        _uiState.update { it.copy(isRefreshing = true) }
        try {
            val snapshot = client.fetchDashboardSnapshot()
            FeatureAlertChecker.check(getApplication<Application>(), featureStorage, snapshot)
            _uiState.update {
                it.copy(
                    snapshot = snapshot,
                    featureSettings = featureStorage.load(),
                    isRefreshing = false,
                    refreshError = null,
                    autoRefreshCountdownSec = AUTO_REFRESH_SECONDS
                )
            }
        } catch (e: RouterException) {
            if (e.type == RouterErrorType.INVALID_CREDENTIALS || e.type == RouterErrorType.TOO_MANY_ATTEMPTS) {
                stopAutoRefresh()
                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        isAuthenticated = false,
                        loginError = e.message
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        refreshError = e.message,
                        autoRefreshCountdownSec = AUTO_REFRESH_SECONDS
                    )
                }
            }
        } catch (_: Exception) {
            _uiState.update {
                it.copy(
                    isRefreshing = false,
                    refreshError = "تعذّر تحديث البيانات من الراوتر.",
                    autoRefreshCountdownSec = AUTO_REFRESH_SECONDS
                )
            }
        }
    }

    fun executePendingConfirmAction() {
        val state = _uiState.value
        val action = state.pendingConfirm ?: return
        when (action) {
            is PendingConfirmAction.DeleteSavedCredentials -> {
                confirmDeleteSavedCredentials()
            }
            is PendingConfirmAction.BlockDevice -> {
                if (state.isPerformingAction || state.isRebooting || state.isLoggingIn) return
                if (action.device.isCurrentDevice) {
                    _uiState.update { it.copy(pendingConfirm = null) }
                    showBanner("لا يمكن حظر جهازك الحالي لتجنب فقدان الاتصال بالراوتر.", isError = true)
                    return
                }
                _uiState.update { it.copy(pendingConfirm = null) }
                updateBlockStatus(
                    macAddress = action.device.macAddress,
                    hostName = action.device.displayName,
                    block = true,
                    targetSsid = action.device.associatedSsid,
                    targetBand = action.device.band
                )
            }
            is PendingConfirmAction.UnblockConnectedDevice -> {
                if (state.isPerformingAction || state.isRebooting || state.isLoggingIn) return
                _uiState.update { it.copy(pendingConfirm = null) }
                updateBlockStatus(
                    macAddress = action.device.macAddress,
                    hostName = action.device.displayName,
                    block = false,
                    targetSsid = action.device.associatedSsid,
                    targetBand = action.device.band
                )
            }
            is PendingConfirmAction.UnblockBlockedDevice -> {
                if (state.isPerformingAction || state.isRebooting || state.isLoggingIn) return
                _uiState.update { it.copy(pendingConfirm = null) }
                updateBlockStatus(
                    macAddress = action.device.macAddress,
                    hostName = action.device.displayName,
                    block = false,
                    targetSsid = null,
                    targetSsidIndices = action.device.appliedSsidIndices
                )
            }
            PendingConfirmAction.RebootRouter -> {
                if (state.isRebooting || state.isPerformingAction || state.isLoggingIn) return
                _uiState.update { it.copy(pendingConfirm = null) }
                performRouterReboot()
            }
        }
    }

    private fun performRouterReboot() {
        val state = _uiState.value
        if (state.isRebooting || state.isPerformingAction || state.isLoggingIn) return
        stopAutoRefresh()
        // Set busy flag synchronously before launching to prevent double-taps
        _uiState.update {
            it.copy(
                isRebooting = true,
                refreshError = null
            )
        }
        viewModelScope.launch {
            try {
                client.rebootRouter()
                _uiState.update {
                    it.copy(
                        isRebooting = false,
                        isAuthenticated = false,
                        snapshot = DashboardSnapshot(),
                        activeTab = AppTab.DASHBOARD,
                        loginError = null
                    )
                }
                showBanner(
                    "تم إرسال أمر إعادة التشغيل بنجاح. قد يستغرق عودة الاتصال دقيقة إلى دقيقتين.",
                    isError = false
                )
            } catch (e: RouterException) {
                _uiState.update { it.copy(isRebooting = false) }
                if (e.reloginFailed) {
                    _uiState.update {
                        it.copy(
                            isAuthenticated = false,
                            loginError = e.message
                        )
                    }
                } else {
                    startAutoRefreshIfNeeded()
                }
                showBanner(e.message, isError = true)
            } catch (_: Exception) {
                _uiState.update { it.copy(isRebooting = false) }
                startAutoRefreshIfNeeded()
                showBanner("تعذّر إعادة تشغيل الراوتر. تحقق من الاتصال وحاول مجددًا.", isError = true)
            }
        }
    }

    private fun updateBlockStatus(
        macAddress: String,
        hostName: String,
        block: Boolean,
        targetSsid: String? = null,
        targetBand: WifiBand? = null,
        targetSsidIndices: List<String> = emptyList()
    ) {
        val state = _uiState.value
        if (state.isPerformingAction || state.isRebooting || state.isLoggingIn) return
        stopAutoRefresh()
        // Set busy flag synchronously before launching to prevent double-taps
        _uiState.update {
            it.copy(
                isPerformingAction = true,
                activeActionMac = macAddress.uppercase()
            )
        }
        viewModelScope.launch {
            try {
                val updatedSnapshot = client.setDeviceBlocked(
                    macAddress = macAddress,
                    hostName = hostName,
                    block = block,
                    targetSsid = targetSsid,
                    targetBand = targetBand,
                    targetSsidIndices = targetSsidIndices,
                    onBeforeSendPayload = { ssidIndex, payloadBytes, rawBytes ->
                        _uiState.update {
                            it.copy(
                                feedbackBanner = FeedbackBanner(
                                    message = "جارٍ إرسال التعديل لـ SSID=$ssidIndex • حجم الطلب: $payloadBytes بايت (الأصلي: $rawBytes بايت)",
                                    isError = false
                                )
                            )
                        }
                    }
                )
                _uiState.update {
                    it.copy(
                        snapshot = updatedSnapshot,
                        isPerformingAction = false,
                        activeActionMac = null,
                        refreshError = null,
                        autoRefreshCountdownSec = AUTO_REFRESH_SECONDS
                    )
                }
                val msg = if (block) {
                    "تم حظر «$hostName» بنجاح وتحديث القائمة."
                } else {
                    "تم فك حظر «$hostName» بنجاح وتحديث القائمة."
                }
                showBanner(msg, isError = false)
            } catch (e: RouterException) {
                _uiState.update {
                    it.copy(
                        isPerformingAction = false,
                        activeActionMac = null
                    )
                }
                showBanner(e.message, isError = true)
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isPerformingAction = false,
                        activeActionMac = null
                    )
                }
                showBanner("تعذّر تنفيذ العملية. تحقق من الاتصال وحاول مجددًا.", isError = true)
            } finally {
                _uiState.update {
                    if (it.isPerformingAction) it.copy(isPerformingAction = false, activeActionMac = null)
                    else it
                }
                startAutoRefreshIfNeeded()
            }
        }
    }


    fun saveFeatureSettings(settings: FeatureSettings) {
        val timesValid = listOf(
            settings.scheduledRebootTime,
            settings.scheduledBlockStart,
            settings.scheduledBlockEnd
        ).all { RouterScheduler.parseTime(it) != null }
        if (!timesValid) {
            showBanner("اكتب الأوقات بصيغة ساعة:دقيقة مثل 04:00.", isError = true)
            return
        }
        if (settings.scheduledBlockEnabled && settings.scheduledBlockMac.isBlank()) {
            showBanner("اختار جهاز للحظر المجدول الأول.", isError = true)
            return
        }
        featureStorage.save(settings)
        RouterScheduler.scheduleAll(getApplication<Application>(), settings)
        _uiState.update { it.copy(featureSettings = settings) }
        showBanner("تم حفظ إعدادات المزايا والجدولة.")
    }

    fun fetchSmsInbox() {
        if (_uiState.value.isLoadingSms || !_uiState.value.isAuthenticated) return
        _uiState.update { it.copy(isLoadingSms = true, smsMessage = null) }
        viewModelScope.launch {
            try {
                val sms = client.fetchSmsInbox()
                _uiState.update {
                    it.copy(
                        smsInbox = sms,
                        isLoadingSms = false,
                        smsMessage = if (sms.isEmpty()) "مفيش رسائل في شريحة الراوتر." else null
                    )
                }
            } catch (e: RouterException) {
                _uiState.update { it.copy(isLoadingSms = false, smsMessage = e.message) }
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(isLoadingSms = false, smsMessage = "تعذّر قراءة رسائل الشريحة من الراوتر.")
                }
            }
        }
    }

    fun fetchGuestWifi() {
        if (_uiState.value.isLoadingGuestWifi || !_uiState.value.isAuthenticated) return
        _uiState.update { it.copy(isLoadingGuestWifi = true) }
        viewModelScope.launch {
            try {
                val state = client.fetchGuestWifiState()
                _uiState.update { it.copy(guestWifi = state, isLoadingGuestWifi = false) }
            } catch (e: RouterException) {
                _uiState.update {
                    it.copy(
                        guestWifi = GuestWifiState(supported = false, message = e.message),
                        isLoadingGuestWifi = false
                    )
                }
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        guestWifi = GuestWifiState(
                            supported = false,
                            message = "تعذّر قراءة شبكة الضيوف من الراوتر."
                        ),
                        isLoadingGuestWifi = false
                    )
                }
            }
        }
    }

    fun setGuestWifiEnabled(enabled: Boolean) {
        if (_uiState.value.isLoadingGuestWifi || !_uiState.value.isAuthenticated) return
        _uiState.update { it.copy(isLoadingGuestWifi = true) }
        viewModelScope.launch {
            try {
                val state = client.setGuestWifiEnabled(enabled)
                _uiState.update { it.copy(guestWifi = state, isLoadingGuestWifi = false) }
                showBanner(if (enabled) "تم تشغيل شبكة الضيوف." else "تم قفل شبكة الضيوف.")
            } catch (e: RouterException) {
                _uiState.update { it.copy(isLoadingGuestWifi = false) }
                showBanner(e.message, isError = true)
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoadingGuestWifi = false) }
                showBanner("تعذّر تعديل شبكة الضيوف.", isError = true)
            }
        }
    }

    fun setForegroundActive(active: Boolean) {
        isForegroundActive = active
        if (active) {
            startAutoRefreshIfNeeded()
        } else {
            stopAutoRefresh()
        }
    }

    private fun startAutoRefreshIfNeeded() {
        if (!isForegroundActive || !_uiState.value.isAuthenticated) return
        if (autoRefreshJob?.isActive == true) return
        autoRefreshJob = viewModelScope.launch {
            while (isActive && isForegroundActive && _uiState.value.isAuthenticated) {
                for (sec in AUTO_REFRESH_SECONDS downTo 1) {
                    if (!isActive || !isForegroundActive || !_uiState.value.isAuthenticated) return@launch
                    _uiState.update { it.copy(autoRefreshCountdownSec = sec) }
                    delay(1_000)
                }
                if (!_uiState.value.isRefreshing && !_uiState.value.isPerformingAction && !_uiState.value.isRebooting) {
                    performRefresh()
                }
            }
        }
    }

    private fun stopAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    override fun onCleared() {
        stopAutoRefresh()
        feedbackClearJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val AUTO_REFRESH_SECONDS = 10
    }
}
