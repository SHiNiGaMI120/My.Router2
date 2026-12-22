package com.example.data.model

enum class WifiBand(val labelAr: String) {
    BAND_24_GHZ("2.4GHz"),
    BAND_5_GHZ("5GHz"),
    ETHERNET("كابل LAN"),
    UNKNOWN("غير محدد")
}

enum class RouterErrorType {
    NOT_ON_WIFI,
    INVALID_LOCAL_HOST,
    ROUTER_UNREACHABLE,
    INVALID_CREDENTIALS,
    TOO_MANY_ATTEMPTS,
    SESSION_EXPIRED,
    UNAUTHORIZED,
    TOKEN_ERROR,
    INVALID_RESPONSE,
    API_ERROR,
    MISSING_FIELDS
}

class RouterException(
    val type: RouterErrorType,
    override val message: String,
    val errorCode: String? = null,
    cause: Throwable? = null,
    val reloginFailed: Boolean = false
) : Exception(message, cause)

data class RouterCredentials(
    val host: String,
    val username: String,
    val password: String
)

data class NetworkStatus(
    val isConnected: Boolean = false,
    val networkTypeLabel: String = "غير معروف",
    val networkTypeCode: String = "",
    val signalBars: Int = 0,
    val maxSignalBars: Int = 5,
    val operatorName: String = "—",
    val wanIp: String? = null,
    val rsrp: String? = null,
    val sinr: String? = null,
    val rsrq: String? = null,
    val band: String? = null,
    val wifiEnabled: Boolean? = null
)

data class TrafficStats(
    val currentDownloadBytes: Long = 0L,
    val currentUploadBytes: Long = 0L,
    val hasSessionStats: Boolean = false,
    val totalDownloadBytes: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val hasCumulativeStats: Boolean = false,
    val monthDownloadBytes: Long = 0L,
    val monthUploadBytes: Long = 0L,
    val monthDurationSeconds: Long = 0L,
    val monthStartDate: String? = null,
    val hasMonthlyStats: Boolean = false,
    val currentConnectSeconds: Long = 0L,
    val downloadRateBps: Long = 0L,
    val uploadRateBps: Long = 0L,
    val isMonthly: Boolean = false,
    val isAvailable: Boolean = false
)

data class DataPlanSettings(
    val quotaGb: Double? = null,
    val renewalDay: Int = 1
) {
    val isConfigured: Boolean
        get() = quotaGb != null && quotaGb.isFinite() && quotaGb > 0.0 && quotaGb <= MAX_QUOTA_GB && renewalDay in 1..31

    companion object {
        const val MAX_QUOTA_GB = 100_000.0
    }
}

data class QuotaSummary(
    val quotaBytes: Long,
    val renewalDay: Int,
    val cycleStartLabel: String,
    val nextRenewalLabel: String,
    val hasCycleData: Boolean,
    val isCycleMatchedToRenewalDay: Boolean = false,
    val routerMonthStartLabel: String? = null,
    val consumedBytes: Long = 0L,
    val remainingBytes: Long = 0L,
    val overageBytes: Long = 0L,
    val usedPercent: Double = 0.0
)

data class ConnectedDevice(
    val macAddress: String,
    val hostName: String,
    val ipAddress: String,
    val band: WifiBand,
    val associatedTimeSeconds: Long?,
    val interfaceType: String,
    val associatedSsid: String? = null,
    val isCurrentDevice: Boolean = false,
    val isBlocked: Boolean = false,
    val downloadBytes: Long? = null,
    val uploadBytes: Long? = null,
    val totalTrafficBytes: Long? = null,
    val downloadRateBps: Long? = null,
    val uploadRateBps: Long? = null
) {
    val displayName: String
        get() = hostName.trim().ifBlank { "جهاز غير مسمى" }

    val hasTrafficData: Boolean
        get() = totalTrafficBytes != null ||
            downloadBytes != null ||
            uploadBytes != null ||
            downloadRateBps != null ||
            uploadRateBps != null
}

data class BlockedDevice(
    val macAddress: String,
    val hostName: String,
    val appliedSsidIndices: List<String> = emptyList()
) {
    val displayName: String
        get() = hostName.trim().ifBlank { "جهاز محظور" }
}

data class MacFilterEntry(
    val macAddress: String,
    val hostName: String
)

data class SsidMacFilter(
    val index: String,
    val status: Int, // 0 = disabled, 1 = whitelist, 2 = blacklist
    val entries: List<MacFilterEntry>,
    val extraFields: Map<String, String> = emptyMap(),
    val macSlotFormat: MacSlotFormat = MacSlotFormat.INDEXED_LEGACY,
    val indexTagName: String = "Index",
    val statusTagName: String = "WifiMacFilterStatus",
    val macFiltersTagName: String = "macfilters",
    val macFilterItemTagName: String = "macfilter",
    val macValueTagName: String = "value",
    val macHostTagName: String = "hostname",
    val orderedFields: List<Pair<String, String>> = emptyList(),
    val macSlotCount: Int = 0,
    val macTagPrefix: String = "WifiMacFilterMac",
    val hostTagPrefix: String = "wifihostname",
    val ssidName: String? = null,
    val hasExplicitBlacklist: Boolean = false
)

enum class MacSlotFormat {
    INDEXED_LEGACY, // WifiMacFilterMac0 + wifihostname0
    INDEXED_LIST_EX // nested macfilters/macfilter (including empty <macfilters/>)
}

data class MacFilterState(
    val endpointUsed: String,
    val ssidFilters: List<SsidMacFilter>,
    val usedFallbackEndpoint: Boolean = false,
    val parseComplete: Boolean = true,
    val parseError: String? = null,
    val isFlatResponse: Boolean = false,
    val rawXml: String = ""
) {
    fun allBlockedDevices(): List<BlockedDevice> {
        val byMac = linkedMapOf<String, Pair<String, MutableList<String>>>()
        ssidFilters.filter { it.hasExplicitBlacklist || it.status == BLACKLIST_STATUS }.forEach { ssid ->
            ssid.entries.forEach { entry ->
                val normalized = entry.macAddress.uppercase()
                val existing = byMac[normalized]
                if (existing == null) {
                    byMac[normalized] = entry.hostName to mutableListOf(ssid.index)
                } else {
                    val bestName = if (existing.first.isBlank()) entry.hostName else existing.first
                    if (!existing.second.contains(ssid.index)) {
                        existing.second.add(ssid.index)
                    }
                    byMac[normalized] = bestName to existing.second
                }
            }
        }
        return byMac.map { (mac, pair) ->
            BlockedDevice(
                macAddress = mac,
                hostName = pair.first,
                appliedSsidIndices = pair.second.toList()
            )
        }
    }

    companion object {
        const val BLACKLIST_STATUS = 2
    }
}

data class DiagnosticsInfo(
    val loginMode: String = "غير محدد",
    val hostInfoEndpoint: String = "—",
    val macFilterEndpoint: String = "—",
    val statusEndpoint: String = "—",
    val trafficEndpoint: String = "—",
    val localDeviceIp: String? = null,
    val lastUpdatedEpochMs: Long = 0L,
    val notes: List<String> = emptyList()
)

data class DashboardSnapshot(
    val status: NetworkStatus = NetworkStatus(),
    val traffic: TrafficStats = TrafficStats(),
    val connectedDevices: List<ConnectedDevice> = emptyList(),
    val blockedDevices: List<BlockedDevice> = emptyList(),
    val diagnostics: DiagnosticsInfo = DiagnosticsInfo()
)

sealed interface RouterActionResult {
    data class Success(val message: String) : RouterActionResult
    data class Error(val message: String, val type: RouterErrorType) : RouterActionResult
}
