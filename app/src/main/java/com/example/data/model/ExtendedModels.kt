package com.example.data.model

data class ParentalControlRule(
    val id: String,
    val deviceName: String,
    val macAddress: String,
    val enabled: Boolean,
    val startTime: String, // HH:mm
    val endTime: String,   // HH:mm
    val activeDays: Set<Int> // 1=Mon..7=Sun or 0..6 convention displayed clearly in Arabic
)

data class ParentalControlState(
    val rules: List<ParentalControlRule> = emptyList(),
    val endpointUsed: String = "",
    val rawXml: String = "",
    val urlFilterEnabled: Boolean? = null,
    val urlFilterItems: List<String> = emptyList()
)

data class SmsMessage(
    val index: String,
    val phone: String,
    val content: String,
    val date: String,
    val isUnread: Boolean,
    val isSent: Boolean
)

data class SmsState(
    val messages: List<SmsMessage> = emptyList(),
    val unreadCount: Int = 0,
    val inboxCount: Int = 0,
    val outboxCount: Int = 0,
    val endpointUsed: String = ""
)

data class WifiSsidConfig(
    val index: String,
    val ssid: String,
    val password: String,
    val enabled: Boolean,
    val securityMode: String,
    val isGuest: Boolean,
    val hideBroadcast: Boolean = false,
    val rawBlock: String = ""
)

data class WifiSettingsState(
    val ssids: List<WifiSsidConfig> = emptyList(),
    val wifiEnabled: Boolean? = null,
    val guestEnabled: Boolean? = null,
    val channel: String? = null,
    val bandwidth: String? = null,
    val wifiMode: String? = null,
    val pmfEnabled: Boolean? = null,
    val nightModeEnabled: Boolean? = null,
    val rawBasicXml: String = "",
    val rawSecurityXml: String = "",
    val endpointUsed: String = ""
)

data class NetworkSettingsState(
    val mobileDataEnabled: Boolean? = null,
    val networkMode: String = "00", // 00 Auto, 03 4G, 02 3G
    val networkBandRaw: String = "",
    val lteBandRaw: String = "",
    val apnName: String? = null,
    val ethernetStatus: String? = null,
    val rawMobileXml: String = "",
    val rawNetModeXml: String = ""
)

data class SecuritySettingsState(
    val firewallEnabled: Boolean? = null,
    val upnpEnabled: Boolean? = null,
    val natType: String? = null,
    val sipAlgEnabled: Boolean? = null,
    val dmzEnabled: Boolean? = null,
    val dmzIp: String = "",
    val vpnSummary: String? = null,
    val bridgeModeEnabled: Boolean? = null,
    val lanIpFilters: List<String> = emptyList(),
    val urlFilters: List<String> = emptyList(),
    val virtualServers: List<String> = emptyList(),
    val specialApps: List<String> = emptyList(),
    val rawFirewallXml: String = "",
    val rawDmzXml: String = "",
    val rawSipXml: String = "",
    val rawUpnpXml: String = "",
    val rawNatXml: String = ""
)

data class DhcpSettingsState(
    val dhcpEnabled: Boolean? = null,
    val ipAddress: String = "",
    val startIp: String = "",
    val endIp: String = "",
    val leaseTimeSeconds: String = "86400",
    val staticLeases: List<Pair<String, String>> = emptyList(), // MAC to IP
    val meshEnabled: Boolean? = null,
    val meshNodes: List<String> = emptyList(),
    val rawDhcpXml: String = ""
)

data class SystemInfoState(
    val fields: List<Pair<String, String>> = emptyList(),
    val sntpEnabled: Boolean? = null,
    val sntpServer: String = "",
    val autoUpgradeEnabled: Boolean? = null,
    val updateStatus: String? = null,
    val scheduledRebootSummary: String? = null,
    val simPinStatus: String? = null
)

data class DiagnosticProbeResult(
    val endpoint: String,
    val httpCode: Int?,
    val errorCode: String?,
    val byteSize: Int,
    val tagNames: List<String>,
    val note: String? = null
)

data class ManualOrangePlan(
    val remainingGb: Double? = null,
    val renewalDateEpochMs: Long? = null,
    val lastUpdatedEpochMs: Long? = null
)

data class UsageHistoryPoint(
    val timestampEpochMs: Long,
    val monthTotalBytes: Long
)

data class AppEventLogEntry(
    val timestampEpochMs: Long,
    val category: String,
    val message: String
)

data class AppScheduleSettings(
    val dailyRebootEnabled: Boolean = false,
    val dailyRebootHour: Int = 4,
    val dailyRebootMinute: Int = 0,
    val blockScheduleEnabled: Boolean = false,
    val blockDeviceMac: String = "",
    val blockDeviceName: String = "",
    val blockStartHour: Int = 23,
    val blockStartMinute: Int = 0,
    val blockEndHour: Int = 7,
    val blockEndMinute: Int = 0,
    val wifiScheduleEnabled: Boolean = false,
    val wifiOffHour: Int = 1,
    val wifiOffMinute: Int = 0,
    val wifiOnHour: Int = 7,
    val wifiOnMinute: Int = 0
)

data class WifiQrConfig(
    val ssid: String = "",
    val password: String = "",
    val security: String = "WPA"
)

data class WidgetSnapshot(
    val signalBars: Int = 0,
    val maxSignalBars: Int = 5,
    val networkLabel: String = "غير متصل",
    val monthTotalBytes: Long = 0L,
    val sessionTotalBytes: Long = 0L,
    val hasMonthlyStats: Boolean = false,
    val hasSessionStats: Boolean = false,
    val connectedCount: Int = 0,
    val updatedEpochMs: Long = 0L
)
