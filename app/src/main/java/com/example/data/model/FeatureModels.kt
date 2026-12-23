package com.example.data.model

data class FeatureSettings(
    val newDeviceAlertEnabled: Boolean = false,
    val knownMacs: Set<String> = emptySet(),
    val knownMacsSeeded: Boolean = false,
    val usageAlertEnabled: Boolean = false,
    val usageAlertThresholdGb: Double = 5.0,
    val usageAlertFired: Boolean = false,
    val scheduledRebootEnabled: Boolean = false,
    val scheduledRebootTime: String = "04:00",
    val scheduledBlockEnabled: Boolean = false,
    val scheduledBlockMac: String = "",
    val scheduledBlockHostName: String = "",
    val scheduledBlockStart: String = "23:00",
    val scheduledBlockEnd: String = "07:00",
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val packageRemainingGb: String = "",
    val packageRenewalDate: String = "",
    val packageUpdatedAtMs: Long = 0L
)

data class RouterSms(
    val phone: String,
    val content: String,
    val date: String
)

data class GuestWifiState(
    val supported: Boolean,
    val enabled: Boolean = false,
    val ssidName: String = "",
    val message: String = ""
)
