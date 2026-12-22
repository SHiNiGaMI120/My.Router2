package com.example.data.network

import com.example.data.model.MacFilterEntry
import com.example.data.model.MacFilterState
import com.example.data.model.MacSlotFormat
import com.example.data.model.NetworkStatus
import com.example.data.model.SsidMacFilter
import com.example.data.model.TrafficStats
import com.example.data.model.WifiBand
import com.example.data.model.ConnectedDevice
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.Locale

data class SesTokInfo(
    val sesInfo: String,
    val tokInfo: String
)

data class ChallengeResponse(
    val salt: String,
    val iterations: Int,
    val serverNonce: String,
    val modeSelected: String? = null
)

data class StateLoginInfo(
    val state: Int?,
    val passwordType: Int?,
    val username: String?
)

object HiLinkXmlParser {

    fun parseFlatMap(xml: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        if (xml.isBlank()) return result
        val parser = createParser(xml) ?: return result
        var currentTag: String? = null
        val textBuffer = StringBuilder()

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        currentTag = parser.name
                        textBuffer.clear()
                    }
                    XmlPullParser.TEXT -> {
                        if (currentTag != null) {
                            textBuffer.append(parser.text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name
                        if (tag != null && tag == currentTag) {
                            val value = textBuffer.toString().trim()
                            if (tag != "response" && tag != "request" && tag != "error") {
                                result[tag] = value
                            }
                        }
                        currentTag = null
                        textBuffer.clear()
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            return result
        }
        return result
    }

    fun parseErrorCode(body: String): String? {
        val trimmed = body.trim()
        if (!trimmed.startsWith("<")) return null
        if (!trimmed.contains("<error", ignoreCase = true)) return null
        val flat = parseFlatMap(trimmed)
        return flat["code"]?.takeIf { it.isNotBlank() }
    }

    fun isOkResponse(body: String): Boolean {
        val trimmed = body.trim()
        if (trimmed.equals("OK", ignoreCase = true)) return true
        if (trimmed.contains("<response>OK</response>", ignoreCase = true)) return true
        if (parseErrorCode(trimmed) != null) return false
        val flat = parseFlatMap(trimmed)
        return flat["response"]?.equals("OK", ignoreCase = true) == true
    }

    fun parseSesTokInfo(xml: String): SesTokInfo? {
        val flat = parseFlatMap(xml)
        val ses = flat["SesInfo"].orEmpty()
        val tok = flat["TokInfo"].orEmpty()
        if (ses.isBlank() && tok.isBlank()) return null
        return SesTokInfo(sesInfo = ses, tokInfo = tok)
    }

    fun parseCsrfTokensFromHtml(html: String): List<String> {
        val regex = Regex("""name\s*=\s*["']csrf_token["']\s+content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        return regex.findAll(html).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
    }

    fun parseStateLogin(xml: String): StateLoginInfo {
        val flat = parseFlatMap(xml)
        return StateLoginInfo(
            state = flat["State"]?.toIntOrNull(),
            passwordType = flat["password_type"]?.toIntOrNull(),
            username = flat["Username"]
        )
    }

    fun parseChallengeResponse(xml: String): ChallengeResponse? {
        val flat = parseFlatMap(xml)
        val salt = flat["salt"].orEmpty()
        val iterations = flat["iterations"]?.toIntOrNull() ?: return null
        val serverNonce = flat["servernonce"].orEmpty()
        if (salt.isBlank() || serverNonce.isBlank()) return null
        return ChallengeResponse(
            salt = salt,
            iterations = iterations,
            serverNonce = serverNonce,
            modeSelected = flat["modeselected"]
        )
    }

    fun parseNetworkStatus(
        statusXml: String,
        signalXml: String?,
        plmnXml: String?
    ): NetworkStatus {
        val status = parseFlatMap(statusXml)
        val signal = if (!signalXml.isNullOrBlank()) parseFlatMap(signalXml) else emptyMap()
        val plmn = if (!plmnXml.isNullOrBlank()) parseFlatMap(plmnXml) else emptyMap()

        val connStatus = status["ConnectionStatus"] ?: status["connectionstatus"]
        val isConnected = connStatus == "901" || connStatus.equals("connected", ignoreCase = true)

        val netTypeEx = status["CurrentNetworkTypeEx"] ?: status["currentnetworktypeex"]
        val netType = status["CurrentNetworkType"] ?: status["currentnetworktype"]
        val networkCode = netTypeEx?.takeIf { it.isNotBlank() && it != "0" } ?: netType.orEmpty()

        val signalBars = (status["SignalIcon"] ?: status["SignalIconNr"] ?: status["signalicon"])
            ?.toIntOrNull()
            ?.coerceIn(0, 5) ?: 0
        val maxBars = (status["maxsignal"] ?: status["MaxSignal"])?.toIntOrNull()?.coerceIn(1, 5) ?: 5

        val operator = plmn["FullName"]?.takeIf { it.isNotBlank() }
            ?: plmn["ShortName"]?.takeIf { it.isNotBlank() }
            ?: status["NetworkName"]?.takeIf { it.isNotBlank() }
            ?: "غير متاح"

        val rsrp = cleanMetric(signal["nrrsrp"] ?: signal["rsrp"])
        val sinr = cleanMetric(signal["nrsinr"] ?: signal["sinr"])
        val rsrq = cleanMetric(signal["nrrsrq"] ?: signal["rsrq"])
        val band = cleanMetric(signal["band"] ?: signal["nrca"] ?: signal["lteca"])
        val wanIp = status["WanIPAddress"]?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
        val wifiEnabled = status["WifiStatus"]?.let { it == "1" }

        val label = mapNetworkTypeLabel(networkCode, signal)

        return NetworkStatus(
            isConnected = isConnected,
            networkTypeLabel = label,
            networkTypeCode = networkCode,
            signalBars = signalBars,
            maxSignalBars = maxBars,
            operatorName = operator,
            wanIp = wanIp,
            rsrp = rsrp,
            sinr = sinr,
            rsrq = rsrq,
            band = band,
            wifiEnabled = wifiEnabled
        )
    }

    private fun cleanMetric(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "N/A" || trimmed.equals("unknown", ignoreCase = true)) {
            return null
        }
        return trimmed
    }

    private fun mapNetworkTypeLabel(code: String, signal: Map<String, String>): String {
        val hasNrSignal = !cleanMetric(signal["nrrsrp"]).isNullOrBlank() ||
            !cleanMetric(signal["nrsinr"]).isNullOrBlank()
        return when (code.trim()) {
            "111", "112", "113", "114", "115" -> "5G"
            "101", "1011", "1012" -> if (hasNrSignal) "5G NSA" else "4G+"
            "19" -> if (hasNrSignal) "5G NSA" else "4G LTE"
            "41", "44", "45", "46", "61", "62", "63", "64", "65" -> "3G+"
            "4", "5", "6", "7", "8", "9", "10", "12", "13", "14", "15", "16", "17", "18" -> "3G"
            "1", "2", "3" -> "2G"
            else -> if (hasNrSignal) "5G" else "غير محدد"
        }
    }

    fun parseTrafficStats(xml: String): TrafficStats {
        val flat = parseFlatMap(xml)
        if (flat.isEmpty()) return TrafficStats(isAvailable = false)
        val currDownRaw = flat["CurrentDownload"]?.toLongOrNull()
        val currUpRaw = flat["CurrentUpload"]?.toLongOrNull()
        val totalDownRaw = flat["TotalDownload"]?.toLongOrNull()
        val totalUpRaw = flat["TotalUpload"]?.toLongOrNull()
        val currTimeRaw = flat["CurrentConnectTime"]?.toLongOrNull()
        val downRate = flat["CurrentDownloadRate"]?.toLongOrNull() ?: 0L
        val upRate = flat["CurrentUploadRate"]?.toLongOrNull() ?: 0L
        val hasSession = currDownRaw != null || currUpRaw != null || currTimeRaw != null
        val hasCumulative = totalDownRaw != null || totalUpRaw != null
        return TrafficStats(
            currentDownloadBytes = currDownRaw ?: 0L,
            currentUploadBytes = currUpRaw ?: 0L,
            hasSessionStats = hasSession,
            totalDownloadBytes = totalDownRaw ?: 0L,
            totalUploadBytes = totalUpRaw ?: 0L,
            hasCumulativeStats = hasCumulative,
            currentConnectSeconds = currTimeRaw ?: 0L,
            downloadRateBps = downRate,
            uploadRateBps = upRate,
            isMonthly = false,
            isAvailable = hasSession || hasCumulative
        )
    }

    fun parseMonthStatistics(xml: String): TrafficStats {
        val flat = parseFlatMap(xml)
        if (flat.isEmpty()) return TrafficStats(isAvailable = false)
        val monthDownRaw = flat["CurrentMonthDownload"]?.toLongOrNull()
        val monthUpRaw = flat["CurrentMonthUpload"]?.toLongOrNull()
        val monthDuration = (flat["MonthDuration"] ?: flat["CurrentConnectTime"])
            ?.toLongOrNull() ?: 0L
        val hasAny = monthDownRaw != null || monthUpRaw != null
        val monthDown = monthDownRaw ?: 0L
        val monthUp = monthUpRaw ?: 0L
        return TrafficStats(
            currentDownloadBytes = monthDown,
            currentUploadBytes = monthUp,
            totalDownloadBytes = monthDown,
            totalUploadBytes = monthUp,
            monthDownloadBytes = monthDown,
            monthUploadBytes = monthUp,
            monthDurationSeconds = monthDuration,
            hasMonthlyStats = hasAny,
            currentConnectSeconds = monthDuration,
            isMonthly = true,
            isAvailable = hasAny
        )
    }

    fun parseConnectedDevices(
        body: String,
        localDeviceIp: String?,
        blockedMacs: Set<String>
    ): List<ConnectedDevice> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()

        val rawDevices = if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            parseDevicesJson(trimmed)
        } else {
            parseDevicesXml(trimmed)
        }

        val normalizedBlocked = blockedMacs.map { it.uppercase(Locale.US) }.toSet()
        return rawDevices
            .filter { it.macAddress.isNotBlank() || it.ipAddress.isNotBlank() }
            .distinctBy { it.macAddress.uppercase(Locale.US).ifBlank { it.ipAddress } }
            .map { dev ->
                val isSelf = !localDeviceIp.isNullOrBlank() &&
                    dev.ipAddress.trim() == localDeviceIp.trim()
                val isBlocked = normalizedBlocked.contains(dev.macAddress.uppercase(Locale.US))
                dev.copy(isCurrentDevice = isSelf, isBlocked = isBlocked)
            }
            .sortedWith(
                compareByDescending<ConnectedDevice> { it.isCurrentDevice }
                    .thenBy { it.band.ordinal }
                    .thenBy { it.displayName.lowercase(Locale.US) }
            )
    }

    private fun parseDevicesJson(jsonStr: String): List<ConnectedDevice> {
        val result = mutableListOf<ConnectedDevice>()
        try {
            val array = if (jsonStr.startsWith("[")) {
                JSONArray(jsonStr)
            } else {
                val obj = JSONObject(jsonStr)
                when {
                    obj.has("Hosts") -> {
                        val h = obj.get("Hosts")
                        if (h is JSONArray) h else (h as? JSONObject)?.optJSONArray("Host") ?: JSONArray()
                    }
                    obj.has("Host") -> obj.optJSONArray("Host") ?: JSONArray()
                    else -> JSONArray()
                }
            }
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val active = item.optString("Active", "1")
                if (active == "0" || active.equals("false", ignoreCase = true)) continue

                val mac = (item.optString("MACAddress").ifBlank { item.optString("MacAddress") })
                    .uppercase(Locale.US)
                val name = item.optString("HostName")
                    .ifBlank { item.optString("Name") }
                    .ifBlank { item.optString("ActualName") }
                val ip = item.optString("IPAddress")
                    .ifBlank { item.optString("IpAddress") }
                    .substringBefore(";")
                val iface = item.optString("InterfaceType")
                    .ifBlank { item.optString("Layer2Interface") }
                val ssid = item.optString("AssociatedSsid")
                val duration = item.optLong("LeaseTime", 0L).takeIf { it > 0 }
                    ?: item.optLong("ActiveTime", 0L).takeIf { it > 0 }
                    ?: item.optLong("AssociatedTime", 0L)
                val band = inferBand(
                    interfaceType = iface,
                    ssid = ssid,
                    frequency = item.optString("Frequency").ifBlank { item.optString("Radio") },
                    isWirelessHint = item.optString("Layer2Interface")
                )
                val downloadBytes = firstLongFromJson(item, DEVICE_DOWNLOAD_KEYS)
                val uploadBytes = firstLongFromJson(item, DEVICE_UPLOAD_KEYS)
                val totalTrafficBytes = firstLongFromJson(item, DEVICE_TOTAL_KEYS)
                val downloadRateBps = firstLongFromJson(item, DEVICE_DOWN_RATE_KEYS)
                val uploadRateBps = firstLongFromJson(item, DEVICE_UP_RATE_KEYS)
                result.add(
                    ConnectedDevice(
                        macAddress = mac,
                        hostName = name,
                        ipAddress = ip,
                        band = band,
                        associatedTimeSeconds = duration,
                        interfaceType = iface,
                        downloadBytes = downloadBytes,
                        uploadBytes = uploadBytes,
                        totalTrafficBytes = totalTrafficBytes,
                        downloadRateBps = downloadRateBps,
                        uploadRateBps = uploadRateBps
                    )
                )
            }
        } catch (_: Exception) {
            return result
        }
        return result
    }

    private fun parseDevicesXml(xml: String): List<ConnectedDevice> {
        val devices = mutableListOf<ConnectedDevice>()
        val parser = createParser(xml) ?: return devices
        var inHost = false
        var currentTag: String? = null
        val textBuffer = StringBuilder()
        var currentMap = linkedMapOf<String, String>()

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name
                        if (tag.equals("Host", ignoreCase = true) || tag.equals("device", ignoreCase = true)) {
                            inHost = true
                            currentMap = linkedMapOf()
                        } else if (inHost) {
                            currentTag = tag
                            textBuffer.clear()
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inHost && currentTag != null) {
                            textBuffer.append(parser.text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name
                        if (inHost && (tag.equals("Host", ignoreCase = true) || tag.equals("device", ignoreCase = true))) {
                            inHost = false
                            val active = currentMap["Active"] ?: currentMap["active"] ?: "1"
                            if (active != "0" && !active.equals("false", ignoreCase = true)) {
                                val mac = (currentMap["MacAddress"]
                                    ?: currentMap["MACAddress"]
                                    ?: currentMap["mac"]
                                    ?: "").uppercase(Locale.US)
                                val name = currentMap["HostName"]
                                    ?: currentMap["ActualName"]
                                    ?: currentMap["Name"]
                                    ?: ""
                                val ip = (currentMap["IpAddress"]
                                    ?: currentMap["IPAddress"]
                                    ?: currentMap["ip"]
                                    ?: "").substringBefore(";")
                                val iface = currentMap["InterfaceType"]
                                    ?: currentMap["Layer2Interface"]
                                    ?: ""
                                val ssid = currentMap["AssociatedSsid"]
                                    ?: currentMap["Ssid"]
                                    ?: ""
                                val freq = currentMap["Frequency"]
                                    ?: currentMap["WifiBand"]
                                    ?: currentMap["AssociatedTimeBand"]
                                    ?: ""
                                val timeStr = currentMap["AssociatedTime"]
                                    ?: currentMap["LeaseTime"]
                                    ?: currentMap["ActiveTime"]
                                    ?: "0"
                                val downloadBytes = firstLongFromMap(currentMap, DEVICE_DOWNLOAD_KEYS)
                                val uploadBytes = firstLongFromMap(currentMap, DEVICE_UPLOAD_KEYS)
                                val totalTrafficBytes = firstLongFromMap(currentMap, DEVICE_TOTAL_KEYS)
                                val downloadRateBps = firstLongFromMap(currentMap, DEVICE_DOWN_RATE_KEYS)
                                val uploadRateBps = firstLongFromMap(currentMap, DEVICE_UP_RATE_KEYS)
                                devices.add(
                                    ConnectedDevice(
                                        macAddress = mac,
                                        hostName = name,
                                        ipAddress = ip,
                                        band = inferBand(iface, ssid, freq, currentMap["Layer2Interface"].orEmpty()),
                                        associatedTimeSeconds = timeStr.toLongOrNull() ?: 0L,
                                        interfaceType = iface,
                                        downloadBytes = downloadBytes,
                                        uploadBytes = uploadBytes,
                                        totalTrafficBytes = totalTrafficBytes,
                                        downloadRateBps = downloadRateBps,
                                        uploadRateBps = uploadRateBps
                                    )
                                )
                            }
                        } else if (inHost && tag != null && tag == currentTag) {
                            currentMap[tag] = textBuffer.toString().trim()
                            currentTag = null
                            textBuffer.clear()
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            return devices
        }
        return devices
    }

    private val DEVICE_DOWNLOAD_KEYS = listOf(
        "TotalDownload", "DownloadBytes", "RxBytes", "RecvBytes", "DownBytes",
        "Download", "DownFlow", "TotalRxBytes", "RecvFlow"
    )
    private val DEVICE_UPLOAD_KEYS = listOf(
        "TotalUpload", "UploadBytes", "TxBytes", "SendBytes", "UpBytes",
        "Upload", "UpFlow", "TotalTxBytes", "SendFlow"
    )
    private val DEVICE_TOTAL_KEYS = listOf(
        "TotalBytes", "TotalTraffic", "TotalFlow", "Traffic", "DataUsage", "UsedFlow"
    )
    private val DEVICE_DOWN_RATE_KEYS = listOf(
        "DownRate", "DownloadRate", "RxRate", "CurrentDownloadRate"
    )
    private val DEVICE_UP_RATE_KEYS = listOf(
        "UpRate", "UploadRate", "TxRate", "CurrentUploadRate"
    )

    private fun firstLongFromMap(map: Map<String, String>, keys: List<String>): Long? {
        for (candidate in keys) {
            val match = map.entries.firstOrNull { it.key.equals(candidate, ignoreCase = true) }
            val parsed = match?.value?.trim()?.toLongOrNull()
            if (parsed != null && parsed >= 0L) return parsed
        }
        return null
    }

    private fun firstLongFromJson(obj: JSONObject, keys: List<String>): Long? {
        val jsonKeys = obj.keys().asSequence().toList()
        for (candidate in keys) {
            val actualKey = jsonKeys.firstOrNull { it.equals(candidate, ignoreCase = true) } ?: continue
            val raw = obj.optString(actualKey, "").trim()
            val parsed = raw.toLongOrNull()
            if (parsed != null && parsed >= 0L) return parsed
        }
        return null
    }

    private fun inferBand(
        interfaceType: String,
        ssid: String,
        frequency: String,
        isWirelessHint: String
    ): WifiBand {
        val combined = "$interfaceType $ssid $frequency $isWirelessHint".lowercase(Locale.US)
        return when {
            combined.contains("5g") ||
                combined.contains("5.0") ||
                combined.contains("ssid5") ||
                combined.contains("ssid2") ||
                combined.contains("ssid4") ||
                combined.contains("wlan1") ||
                combined.contains("eth5") ||
                combined.contains("radio1") -> WifiBand.BAND_5_GHZ
            combined.contains("2.4") ||
                combined.contains("24g") ||
                combined.contains("ssid1") ||
                combined.contains("ssid0") ||
                combined.contains("wlan0") ||
                combined.contains("radio0") -> WifiBand.BAND_24_GHZ
            combined.contains("ethernet") ||
                combined.contains("lan") && !combined.contains("wlan") -> WifiBand.ETHERNET
            combined.contains("wireless") || combined.contains("wi-fi") || combined.contains("wifi") ->
                WifiBand.BAND_24_GHZ
            else -> WifiBand.UNKNOWN
        }
    }

    fun parseMacFilterState(xml: String, endpointUsed: String, usedFallback: Boolean): MacFilterState {
        val ssids = mutableListOf<SsidMacFilter>()
        val parser = createParser(xml) ?: return MacFilterState(endpointUsed, emptyList(), usedFallback)

        var inSsid = false
        var inNestedMacFilter = false
        var sawMacFiltersTag = false
        var macFiltersTagName = "macfilters"
        var macFilterItemTagName = "macfilter"
        var macValueTagName = "value"
        var macHostTagName = "hostname"
        var currentTag: String? = null
        val textBuffer = StringBuilder()

        var ssidFields = linkedMapOf<String, String>()
        var nestedEntries = mutableListOf<MacFilterEntry>()
        var nestedValue = ""
        var nestedHostname = ""

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name
                        when {
                            tag.equals("Ssid", ignoreCase = true) -> {
                                inSsid = true
                                inNestedMacFilter = false
                                sawMacFiltersTag = false
                                macFiltersTagName = "macfilters"
                                macFilterItemTagName = "macfilter"
                                macValueTagName = "value"
                                macHostTagName = "hostname"
                                ssidFields = linkedMapOf()
                                nestedEntries = mutableListOf()
                                currentTag = null
                            }
                            inSsid && tag.equals("macfilters", ignoreCase = true) -> {
                                sawMacFiltersTag = true
                                macFiltersTagName = tag
                                currentTag = null
                            }
                            inSsid && tag.equals("macfilter", ignoreCase = true) -> {
                                inNestedMacFilter = true
                                sawMacFiltersTag = true
                                macFilterItemTagName = tag
                                nestedValue = ""
                                nestedHostname = ""
                                currentTag = null
                            }
                            inSsid -> {
                                currentTag = tag
                                textBuffer.clear()
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inSsid && currentTag != null) {
                            textBuffer.append(parser.text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name
                        when {
                            inSsid && tag.equals("macfilter", ignoreCase = true) -> {
                                inNestedMacFilter = false
                                currentTag = null
                                textBuffer.clear()
                                if (nestedValue.isNotBlank()) {
                                    nestedEntries.add(
                                        MacFilterEntry(
                                            macAddress = nestedValue.trim().uppercase(Locale.US),
                                            hostName = nestedHostname.trim()
                                        )
                                    )
                                }
                            }
                            inSsid && tag.equals("macfilters", ignoreCase = true) -> {
                                currentTag = null
                                textBuffer.clear()
                            }
                            inSsid && tag.equals("Ssid", ignoreCase = true) -> {
                                inSsid = false
                                currentTag = null
                                textBuffer.clear()
                                ssids.add(
                                    buildSsidFilter(
                                        fields = ssidFields,
                                        nestedEntries = nestedEntries,
                                        sawMacFiltersTag = sawMacFiltersTag,
                                        macFiltersTagName = macFiltersTagName,
                                        macFilterItemTagName = macFilterItemTagName,
                                        macValueTagName = macValueTagName,
                                        macHostTagName = macHostTagName
                                    )
                                )
                            }
                            inSsid && inNestedMacFilter && tag == currentTag -> {
                                val v = textBuffer.toString().trim()
                                when {
                                    tag.equals("value", ignoreCase = true) ||
                                        tag.equals("mac", ignoreCase = true) -> {
                                        macValueTagName = tag
                                        nestedValue = v
                                    }
                                    tag.equals("hostname", ignoreCase = true) -> {
                                        macHostTagName = tag
                                        nestedHostname = v
                                    }
                                }
                                currentTag = null
                                textBuffer.clear()
                            }
                            inSsid && tag != null && tag == currentTag -> {
                                ssidFields[tag] = textBuffer.toString().trim()
                                currentTag = null
                                textBuffer.clear()
                            }
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            return MacFilterState(endpointUsed, ssids, usedFallback)
        }

        // Some single-SSID firmwares return fields directly under <response> without <Ssid>
        if (ssids.isEmpty()) {
            val flat = parseFlatMap(xml)
            if (flat.keys.any {
                    it.equals("WifiMacFilterStatus", ignoreCase = true) ||
                        it.startsWith("WifiMacFilterMac", ignoreCase = true)
                }
            ) {
                ssids.add(buildSsidFilter(flat, emptyList()))
            }
        }

        return MacFilterState(
            endpointUsed = endpointUsed,
            ssidFilters = ssids,
            usedFallbackEndpoint = usedFallback
        )
    }

    private fun buildSsidFilter(
        fields: Map<String, String>,
        nestedEntries: List<MacFilterEntry>,
        sawMacFiltersTag: Boolean = false,
        macFiltersTagName: String = "macfilters",
        macFilterItemTagName: String = "macfilter",
        macValueTagName: String = "value",
        macHostTagName: String = "hostname"
    ): SsidMacFilter {
        val indexKey = fields.keys.firstOrNull { it.equals("Index", ignoreCase = true) } ?: "Index"
        val statusKey = fields.keys.firstOrNull { it.equals("WifiMacFilterStatus", ignoreCase = true) }
            ?: "WifiMacFilterStatus"
        val index = fields[indexKey] ?: "0"
        val status = fields[statusKey]?.toIntOrNull() ?: 0

        val legacyEntries = mutableListOf<MacFilterEntry>()
        val macRegex = Regex("^WifiMacFilterMac(\\d+)$", RegexOption.IGNORE_CASE)
        val indexedMacs = fields.entries
            .mapNotNull { (k, v) ->
                val match = macRegex.matchEntire(k) ?: return@mapNotNull null
                val slot = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                slot to v.trim()
            }
            .sortedBy { it.first }

        indexedMacs.forEach { (slot, mac) ->
            if (mac.isNotBlank()) {
                val hostKey = fields.keys.firstOrNull {
                    it.equals("wifihostname$slot", ignoreCase = true)
                }
                val hostName = hostKey?.let { fields[it] }.orEmpty()
                legacyEntries.add(
                    MacFilterEntry(
                        macAddress = mac.uppercase(Locale.US),
                        hostName = hostName
                    )
                )
            }
        }

        val format = if (sawMacFiltersTag || nestedEntries.isNotEmpty()) {
            MacSlotFormat.INDEXED_LIST_EX
        } else {
            MacSlotFormat.INDEXED_LEGACY
        }
        val combinedEntries = (nestedEntries + legacyEntries)
            .distinctBy { it.macAddress.uppercase(Locale.US) }

        val extras = linkedMapOf<String, String>()
        fields.forEach { (key, value) ->
            val skip = key.equals("Index", ignoreCase = true) ||
                key.equals("WifiMacFilterStatus", ignoreCase = true) ||
                key.equals("macfilters", ignoreCase = true) ||
                key.equals("macfilter", ignoreCase = true) ||
                key.matches(Regex("^WifiMacFilterMac\\d+$", RegexOption.IGNORE_CASE)) ||
                key.matches(Regex("^wifihostname\\d+$", RegexOption.IGNORE_CASE))
            if (!skip) {
                extras[key] = value
            }
        }

        return SsidMacFilter(
            index = index,
            status = status,
            entries = combinedEntries,
            extraFields = extras,
            macSlotFormat = format,
            indexTagName = indexKey,
            statusTagName = statusKey,
            macFiltersTagName = macFiltersTagName,
            macFilterItemTagName = macFilterItemTagName,
            macValueTagName = macValueTagName,
            macHostTagName = macHostTagName
        )
    }

    /**
     * Builds XML payload to block or unblock a MAC address while:
     * 1) Preserving ALL previously blocked entries on every SSID.
     * 2) Keeping WifiMacFilterStatus=2 (blacklist mode).
     * 3) Applying the update across ALL returned SSIDs using the exact XML format read.
     */
    fun buildUpdatedMacFilterXml(
        currentState: MacFilterState,
        targetMac: String,
        targetHostName: String,
        block: Boolean,
        useExNestedFormat: Boolean = false
    ): String {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)

        val baseSsids = if (currentState.ssidFilters.isNotEmpty()) {
            currentState.ssidFilters
        } else {
            listOf(
                SsidMacFilter(
                    index = "0",
                    status = MacFilterState.BLACKLIST_STATUS,
                    entries = emptyList(),
                    macSlotFormat = if (useExNestedFormat) MacSlotFormat.INDEXED_LIST_EX else MacSlotFormat.INDEXED_LEGACY
                )
            )
        }

        val updatedSsids = baseSsids.map { ssid ->
            val currentEntries = ssid.entries.toMutableList()
            if (block) {
                val existingIdx = currentEntries.indexOfFirst {
                    it.macAddress.equals(normalizedMac, ignoreCase = true)
                }
                if (existingIdx == -1) {
                    currentEntries.add(MacFilterEntry(normalizedMac, cleanHostName))
                } else if (currentEntries[existingIdx].hostName.isBlank()) {
                    currentEntries[existingIdx] = MacFilterEntry(normalizedMac, cleanHostName)
                }
                ssid.copy(
                    status = MacFilterState.BLACKLIST_STATUS,
                    entries = currentEntries
                )
            } else {
                val filtered = currentEntries.filterNot {
                    it.macAddress.equals(normalizedMac, ignoreCase = true)
                }
                ssid.copy(
                    status = if (ssid.status == 0) 0 else MacFilterState.BLACKLIST_STATUS,
                    entries = filtered
                )
            }
        }

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.append("<request><Ssids>")
        for (ssid in updatedSsids) {
            sb.append("<Ssid>")
            sb.append("<${ssid.indexTagName}>${escapeXml(ssid.index)}</${ssid.indexTagName}>")
            sb.append("<${ssid.statusTagName}>${ssid.status}</${ssid.statusTagName}>")
            ssid.extraFields.forEach { (key, value) ->
                sb.append("<$key>${escapeXml(value)}</$key>")
            }
            val writeNested = ssid.macSlotFormat == MacSlotFormat.INDEXED_LIST_EX ||
                (currentState.ssidFilters.isEmpty() && useExNestedFormat)
            if (writeNested) {
                sb.append("<${ssid.macFiltersTagName}>")
                ssid.entries.forEach { entry ->
                    sb.append("<${ssid.macFilterItemTagName}>")
                    sb.append("<${ssid.macValueTagName}>${escapeXml(entry.macAddress)}</${ssid.macValueTagName}>")
                    sb.append("<${ssid.macHostTagName}>${escapeXml(entry.hostName)}</${ssid.macHostTagName}>")
                    sb.append("</${ssid.macFilterItemTagName}>")
                }
                sb.append("</${ssid.macFiltersTagName}>")
            } else {
                ssid.entries.forEachIndexed { idx, entry ->
                    sb.append("<WifiMacFilterMac$idx>${escapeXml(entry.macAddress)}</WifiMacFilterMac$idx>")
                    sb.append("<wifihostname$idx>${escapeXml(entry.hostName)}</wifihostname$idx>")
                }
            }
            sb.append("</Ssid>")
        }
        sb.append("</Ssids></request>")
        return sb.toString()
    }

    fun buildChallengeLoginXml(username: String, firstNonce: String): String {
        return """<?xml version="1.0" encoding="UTF-8"?><request><username>${escapeXml(username)}</username><firstnonce>${escapeXml(firstNonce)}</firstnonce><mode>1</mode></request>"""
    }

    fun buildAuthLoginXml(username: String, clientProofHex: String, finalNonce: String): String {
        return """<?xml version="1.0" encoding="UTF-8"?><request><username>${escapeXml(username)}</username><clientproof>${escapeXml(clientProofHex)}</clientproof><finalnonce>${escapeXml(finalNonce)}</finalnonce></request>"""
    }

    fun buildLegacyLoginXml(username: String, encodedPassword: String): String {
        return """<?xml version="1.0" encoding="UTF-8"?><request><Username>${escapeXml(username)}</Username><Password>${escapeXml(encodedPassword)}</Password><password_type>4</password_type></request>"""
    }

    fun buildLogoutXml(): String {
        return """<?xml version="1.0" encoding="UTF-8"?><request><Logout>1</Logout></request>"""
    }

    fun buildRebootXml(): String {
        return """<?xml version="1.0" encoding="UTF-8"?><request><Control>1</Control></request>"""
    }

    fun escapeXml(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private fun createParser(xml: String): XmlPullParser? {
        return try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
            }
            factory.newPullParser().apply {
                setInput(StringReader(xml))
            }
        } catch (_: Exception) {
            null
        }
    }
}
