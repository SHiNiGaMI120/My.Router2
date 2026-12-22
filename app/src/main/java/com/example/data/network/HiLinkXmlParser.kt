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

    private val DANGEROUS_XML_REGEX = Regex("""<!\s*(DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)
    private const val MACFILTERS_SENTINEL = "__MACFILTERS_SENTINEL__"

    /**
     * Case-insensitive flat XML parser keeping ALL duplicate values per tag without losing any.
     * Keys are lowercased for reliable lookup regardless of firmware casing.
     */
    fun parseFlatMapAll(xml: String): Map<String, List<String>> {
        val result = linkedMapOf<String, MutableList<String>>()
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
                            if (!tag.equals("response", ignoreCase = true) &&
                                !tag.equals("request", ignoreCase = true) &&
                                !tag.equals("error", ignoreCase = true)
                            ) {
                                val key = tag.lowercase(Locale.US)
                                result.getOrPut(key) { mutableListOf() }.add(value)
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

    /**
     * Case-insensitive flat XML map preserving insertion order.
     * Lookups match regardless of casing; duplicate tags preserve the first non-blank value
     * (use [parseFlatMapAll] when all duplicate entries are needed).
     */
    fun parseFlatMap(xml: String): Map<String, String> {
        val all = parseFlatMapAll(xml)
        val map = object : LinkedHashMap<String, String>() {
            override fun containsKey(key: String): Boolean {
                return super.containsKey(key.lowercase(Locale.US))
            }

            override fun get(key: String): String? {
                return super.get(key.lowercase(Locale.US))
            }
        }
        all.forEach { (key, values) ->
            val chosen = values.firstOrNull { it.isNotBlank() } ?: values.firstOrNull().orEmpty()
            map[key.lowercase(Locale.US)] = chosen
        }
        return map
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
        val monthDownRaw = firstLong(
            flat,
            "CurrentMonthDownload",
            "MonthDownload",
            "MonthlyDownload",
            "CurrentMonthRx",
            "TotalMonthDownload",
            "MonthRx",
            "RxMonth",
            "MonthDown",
            "CurrentMonthDownloadBytes"
        )
        val monthUpRaw = firstLong(
            flat,
            "CurrentMonthUpload",
            "MonthUpload",
            "MonthlyUpload",
            "CurrentMonthTx",
            "TotalMonthUpload",
            "MonthTx",
            "TxMonth",
            "MonthUp",
            "CurrentMonthUploadBytes"
        )
        val monthDurationRaw = firstLong(
            flat,
            "MonthDuration",
            "CurrentMonthDuration",
            "MonthlyDuration",
            "MonthConnectTime",
            "CurrentMonthTime"
        )
        val monthStart = firstNonBlank(
            flat,
            "MonthLastClearTime",
            "StartDate",
            "CycleStart",
            "StartDay",
            "MonthStartTime",
            "LastClearTime"
        )
        val hasAny = monthDownRaw != null || monthUpRaw != null
        return TrafficStats(
            monthDownloadBytes = monthDownRaw ?: 0L,
            monthUploadBytes = monthUpRaw ?: 0L,
            monthDurationSeconds = monthDurationRaw ?: 0L,
            monthStartDate = monthStart,
            hasMonthlyStats = hasAny,
            isMonthly = hasAny,
            isAvailable = hasAny
        )
    }

    private fun firstLong(flat: Map<String, String>, vararg keys: String): Long? {
        for (key in keys) {
            val parsed = flat[key]?.trim()?.toLongOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun firstNonBlank(flat: Map<String, String>, vararg keys: String): String? {
        for (key in keys) {
            val value = flat[key]?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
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
                    .ifBlank { item.optString("SsidName") }
                    .ifBlank { item.optString("Ssid") }
                    .takeIf { it.isNotBlank() }
                // Only read actual connection duration fields (never fall back to DHCP LeaseTime)
                val duration = firstLongFromJson(item, DEVICE_DURATION_KEYS)
                val band = inferBand(
                    interfaceType = iface,
                    ssid = ssid.orEmpty(),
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
                        associatedSsid = ssid,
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
                                val ssid = (currentMap["AssociatedSsid"]
                                    ?: currentMap["SsidName"]
                                    ?: currentMap["Ssid"]
                                    ?: "").takeIf { it.isNotBlank() }
                                val freq = currentMap["Frequency"]
                                    ?: currentMap["WifiBand"]
                                    ?: currentMap["AssociatedTimeBand"]
                                    ?: ""
                                // Only read actual connection duration fields (never fall back to DHCP LeaseTime)
                                val duration = firstLongFromMap(currentMap, DEVICE_DURATION_KEYS)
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
                                        band = inferBand(iface, ssid.orEmpty(), freq, currentMap["Layer2Interface"].orEmpty()),
                                        associatedTimeSeconds = duration,
                                        interfaceType = iface,
                                        associatedSsid = ssid,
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

    private val DEVICE_DURATION_KEYS = listOf(
        "AssociatedTime", "ActiveTime", "OnlineTime", "UpTime", "ConnectTime"
    )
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
            combined.contains("5ghz") ||
                combined.contains("5.0") ||
                combined.contains("wifi_5g") ||
                combined.contains("5g") ||
                combined.contains("wlan1") ||
                combined.contains("radio1") -> WifiBand.BAND_5_GHZ
            combined.contains("2.4ghz") ||
                combined.contains("2.4") ||
                combined.contains("24g") ||
                combined.contains("wifi_24g") ||
                combined.contains("wlan0") ||
                combined.contains("radio0") -> WifiBand.BAND_24_GHZ
            combined.contains("ethernet") ||
                (Regex("""\blan\b""").containsMatchIn(combined) && !combined.contains("wlan")) -> WifiBand.ETHERNET
            else -> WifiBand.UNKNOWN
        }
    }

    fun parseMacFilterState(xml: String, endpointUsed: String, usedFallback: Boolean): MacFilterState {
        val ssids = mutableListOf<SsidMacFilter>()
        val parser = createParser(xml) ?: return MacFilterState(
            endpointUsed = endpointUsed,
            ssidFilters = emptyList(),
            usedFallbackEndpoint = usedFallback,
            parseComplete = false,
            parseError = "تعذّر تهيئة محلل XML لقائمة الحظر"
        )

        var inSsid = false
        var inWhitelist = false
        var inBlacklist = false
        var sawBlacklistTag = false
        var inNestedMacFilter = false
        var sawMacFiltersTag = false
        var macFiltersTagName = "macfilters"
        var macFilterItemTagName = "macfilter"
        var macValueTagName = "value"
        var macHostTagName = "hostname"
        var rootStatus: Int? = null
        val ssidsWithoutExplicitStatus = mutableSetOf<Int>()
        var currentTag: String? = null
        val textBuffer = StringBuilder()

        var ssidFields = linkedMapOf<String, String>()
        var blacklistFields = linkedMapOf<String, String>()
        var ssidOrderedFields = mutableListOf<Pair<String, String>>()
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
                            !inSsid && tag.equals("wifimacfilterstatus", ignoreCase = true) -> {
                                currentTag = tag
                                textBuffer.clear()
                            }
                            tag.equals("Ssid", ignoreCase = true) -> {
                                inSsid = true
                                inWhitelist = false
                                inBlacklist = false
                                sawBlacklistTag = false
                                inNestedMacFilter = false
                                sawMacFiltersTag = false
                                macFiltersTagName = "macfilters"
                                macFilterItemTagName = "macfilter"
                                macValueTagName = "value"
                                macHostTagName = "hostname"
                                ssidFields = linkedMapOf()
                                blacklistFields = linkedMapOf()
                                ssidOrderedFields = mutableListOf()
                                nestedEntries = mutableListOf()
                                currentTag = null
                            }
                            inSsid && tag.equals("wifimacwhitelist", ignoreCase = true) -> {
                                inWhitelist = true
                                inBlacklist = false
                                currentTag = null
                            }
                            inSsid && tag.equals("wifimacblacklist", ignoreCase = true) -> {
                                inBlacklist = true
                                inWhitelist = false
                                sawBlacklistTag = true
                                currentTag = null
                            }
                            inSsid && tag.equals("macfilters", ignoreCase = true) -> {
                                sawMacFiltersTag = true
                                macFiltersTagName = tag
                                if (ssidOrderedFields.none { it.first == MACFILTERS_SENTINEL }) {
                                    ssidOrderedFields.add(MACFILTERS_SENTINEL to "")
                                }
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
                        if (currentTag != null) {
                            textBuffer.append(parser.text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name
                        when {
                            !inSsid && tag != null && tag.equals("wifimacfilterstatus", ignoreCase = true) && tag == currentTag -> {
                                rootStatus = textBuffer.toString().trim().toIntOrNull()
                                currentTag = null
                                textBuffer.clear()
                            }
                            inSsid && tag.equals("wifimacwhitelist", ignoreCase = true) -> {
                                inWhitelist = false
                                currentTag = null
                                textBuffer.clear()
                            }
                            inSsid && tag.equals("wifimacblacklist", ignoreCase = true) -> {
                                inBlacklist = false
                                currentTag = null
                                textBuffer.clear()
                            }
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
                                inWhitelist = false
                                inBlacklist = false
                                currentTag = null
                                textBuffer.clear()
                                val fieldsForBuild = if (sawBlacklistTag) {
                                    linkedMapOf<String, String>().apply {
                                        putAll(ssidFields)
                                        putAll(blacklistFields)
                                    }
                                } else {
                                    ssidFields
                                }
                                val parsedSsid = buildSsidFilter(
                                    fields = fieldsForBuild,
                                    orderedFields = ssidOrderedFields,
                                    nestedEntries = nestedEntries,
                                    sawMacFiltersTag = sawMacFiltersTag,
                                    macFiltersTagName = macFiltersTagName,
                                    macFilterItemTagName = macFilterItemTagName,
                                    macValueTagName = macValueTagName,
                                    macHostTagName = macHostTagName,
                                    hasExplicitBlacklist = sawBlacklistTag
                                )
                                val hasExplicitSsidStatus = ssidFields.keys.any {
                                    it.equals("WifiMacFilterStatus", ignoreCase = true)
                                }
                                if (!hasExplicitSsidStatus) {
                                    ssidsWithoutExplicitStatus.add(ssids.size)
                                }
                                ssids.add(parsedSsid)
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
                            inSsid && inWhitelist && tag != null && tag == currentTag -> {
                                // Ignore whitelist MAC/hostname tags so they never mix with blacklist entries
                                currentTag = null
                                textBuffer.clear()
                            }
                            inSsid && inBlacklist && tag != null && tag == currentTag -> {
                                val v = textBuffer.toString().trim()
                                blacklistFields[tag] = v
                                ssidOrderedFields.add(tag to v)
                                currentTag = null
                                textBuffer.clear()
                            }
                            inSsid && tag != null && tag == currentTag -> {
                                val v = textBuffer.toString().trim()
                                ssidFields[tag] = v
                                ssidOrderedFields.add(tag to v)
                                currentTag = null
                                textBuffer.clear()
                            }
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            return MacFilterState(
                endpointUsed = endpointUsed,
                ssidFilters = ssids,
                usedFallbackEndpoint = usedFallback,
                parseComplete = false,
                parseError = "خطأ أثناء تحليل رد قائمة الحظر: ${e.javaClass.simpleName}: ${e.message}"
            )
        }

        if (inSsid || inNestedMacFilter) {
            return MacFilterState(
                endpointUsed = endpointUsed,
                ssidFilters = ssids,
                usedFallbackEndpoint = usedFallback,
                parseComplete = false,
                parseError = "رد قائمة الحظر غير مكتمل (وسم XML غير مغلق)"
            )
        }

        // Single-SSID firmwares returning fields directly under <response> without <Ssid>
        var isFlat = false
        if (ssids.isEmpty()) {
            val flatOrdered = parseFlatOrdered(xml)
            val flat = parseFlatMap(xml)
            if (flat.keys.any {
                    it.equals("WifiMacFilterStatus", ignoreCase = true) ||
                        it.startsWith("WifiMacFilterMac", ignoreCase = true)
                }
            ) {
                isFlat = true
                ssids.add(buildSsidFilter(flat, flatOrdered, emptyList()))
            }
        }

        if (ssids.isEmpty()) {
            return MacFilterState(
                endpointUsed = endpointUsed,
                ssidFilters = emptyList(),
                usedFallbackEndpoint = usedFallback,
                parseComplete = false,
                parseError = "لم يُعثر على أي شبكة SSID صالحة في رد قائمة الحظر"
            )
        }

        // Apply root <wifimacfilterstatus> AFTER parsing finishes so tag order (before or after <Ssids>) never matters
        val finalSsids = if (rootStatus != null) {
            ssids.mapIndexed { idx, ssid ->
                if (ssidsWithoutExplicitStatus.contains(idx)) ssid.copy(status = rootStatus) else ssid
            }
        } else {
            ssids
        }

        return MacFilterState(
            endpointUsed = endpointUsed,
            ssidFilters = finalSsids,
            usedFallbackEndpoint = usedFallback,
            parseComplete = true,
            parseError = null,
            isFlatResponse = isFlat,
            rawXml = xml
        )
    }

    private fun parseFlatOrdered(xml: String): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        val parser = createParser(xml) ?: return list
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
                        if (currentTag != null) textBuffer.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name
                        if (tag != null && tag == currentTag &&
                            !tag.equals("response", ignoreCase = true) &&
                            !tag.equals("request", ignoreCase = true) &&
                            !tag.equals("error", ignoreCase = true)
                        ) {
                            list.add(tag to textBuffer.toString().trim())
                        }
                        currentTag = null
                        textBuffer.clear()
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            return list
        }
        return list
    }

    private fun buildSsidFilter(
        fields: Map<String, String>,
        orderedFields: List<Pair<String, String>>,
        nestedEntries: List<MacFilterEntry>,
        sawMacFiltersTag: Boolean = false,
        macFiltersTagName: String = "macfilters",
        macFilterItemTagName: String = "macfilter",
        macValueTagName: String = "value",
        macHostTagName: String = "hostname",
        hasExplicitBlacklist: Boolean = false
    ): SsidMacFilter {
        val effectiveOrdered = if (orderedFields.isNotEmpty()) {
            orderedFields
        } else {
            fields.entries.map { it.key to it.value }
        }
        val indexKey = effectiveOrdered.firstOrNull { it.first.equals("Index", ignoreCase = true) }?.first ?: "Index"
        val statusKey = effectiveOrdered.firstOrNull { it.first.equals("WifiMacFilterStatus", ignoreCase = true) }?.first
            ?: "WifiMacFilterStatus"
        val index = effectiveOrdered.firstOrNull { it.first.equals("Index", ignoreCase = true) }?.second ?: "0"
        val status = effectiveOrdered.firstOrNull { it.first.equals("WifiMacFilterStatus", ignoreCase = true) }
            ?.second?.toIntOrNull() ?: 0
        val ssidName = effectiveOrdered.firstOrNull {
            it.first.equals("WifiSsid", ignoreCase = true) ||
                it.first.equals("SsidName", ignoreCase = true) ||
                it.first.equals("Name", ignoreCase = true)
        }?.second?.takeIf { it.isNotBlank() }

        val legacyEntries = mutableListOf<MacFilterEntry>()
        val macRegex = Regex("^(WifiMacFilterMac)(\\d+)$", RegexOption.IGNORE_CASE)
        val hostRegex = Regex("^(wifihostname)(\\d+)$", RegexOption.IGNORE_CASE)

        var macTagPrefix = "WifiMacFilterMac"
        var hostTagPrefix = "wifihostname"
        val seenSlots = mutableSetOf<Int>()

        val indexedMacs = effectiveOrdered.mapNotNull { (k, v) ->
            val match = macRegex.matchEntire(k) ?: return@mapNotNull null
            macTagPrefix = match.groupValues[1]
            val slot = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            seenSlots.add(slot)
            slot to v.trim()
        }.sortedBy { it.first }

        effectiveOrdered.forEach { (k, _) ->
            hostRegex.matchEntire(k)?.let { m ->
                hostTagPrefix = m.groupValues[1]
                m.groupValues[2].toIntOrNull()?.let { seenSlots.add(it) }
            }
        }

        indexedMacs.forEach { (slot, mac) ->
            if (mac.isNotBlank()) {
                val hostName = effectiveOrdered.firstOrNull {
                    it.first.equals("${hostTagPrefix}$slot", ignoreCase = true) ||
                        it.first.equals("wifihostname$slot", ignoreCase = true)
                }?.second.orEmpty()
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
        effectiveOrdered.forEach { (key, value) ->
            val skip = key == MACFILTERS_SENTINEL ||
                key.equals("Index", ignoreCase = true) ||
                key.equals("WifiMacFilterStatus", ignoreCase = true) ||
                key.equals("macfilters", ignoreCase = true) ||
                key.equals("macfilter", ignoreCase = true) ||
                macRegex.matches(key) ||
                hostRegex.matches(key)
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
            macHostTagName = macHostTagName,
            orderedFields = effectiveOrdered,
            macSlotCount = seenSlots.size,
            macTagPrefix = macTagPrefix,
            hostTagPrefix = hostTagPrefix,
            ssidName = ssidName,
            hasExplicitBlacklist = hasExplicitBlacklist
        )
    }

    /**
     * Builds XML payload for a single SSID while strictly preserving:
     * 1) Original field order and tag casing.
     * 2) Exact count of WifiMacFilterMacX / wifihostnameX empty slots.
     * 3) Original WifiMacFilterStatus value (never forcing 2 on unrelated or whitelist SSIDs).
     */
    fun buildUpdatedMacFilterXmlForSingleSsid(
        ssid: SsidMacFilter,
        isFlatResponse: Boolean,
        targetMac: String,
        targetHostName: String,
        block: Boolean
    ): String {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)

        val updatedEntries = ssid.entries.toMutableList()
        if (block) {
            val existingIdx = updatedEntries.indexOfFirst {
                it.macAddress.equals(normalizedMac, ignoreCase = true)
            }
            if (existingIdx == -1) {
                updatedEntries.add(MacFilterEntry(normalizedMac, cleanHostName))
            } else if (updatedEntries[existingIdx].hostName.isBlank()) {
                updatedEntries[existingIdx] = MacFilterEntry(normalizedMac, cleanHostName)
            }
        } else {
            updatedEntries.removeAll { it.macAddress.equals(normalizedMac, ignoreCase = true) }
        }

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        if (isFlatResponse) {
            sb.append("<request>")
        } else {
            sb.append("<request><Ssids><Ssid>")
        }

        appendSsidBodyPreservingOrder(
            sb = sb,
            ssid = ssid,
            updatedEntries = updatedEntries
        )

        if (isFlatResponse) {
            sb.append("</request>")
        } else {
            sb.append("</Ssid></Ssids></request>")
        }
        return sb.toString()
    }

    /**
     * Returns true if the XML uses the /api/wlan/multi-macfilter-settings-ex nested <macfilters>
     * or <wifimacblacklist> format.
     */
    fun isExMacFilterXml(xml: String): Boolean {
        return Regex("""<\s*(macfilters|wifimacblacklist)\b""", RegexOption.IGNORE_CASE).containsMatchIn(xml)
    }

    /**
     * Returns true if the XML uses the root <wifimacfilterstatus> + per-SSID
     * <wifimacwhitelist>/<wifimacblacklist> schema.
     */
    fun isWhitelistBlacklistExXml(xml: String): Boolean {
        return Regex("""<\s*wifimacblacklist\b""", RegexOption.IGNORE_CASE).containsMatchIn(xml)
    }

    /**
     * Patches the real BROVI H153-381 multi-macfilter-settings-ex schema verbatim:
     * <response><wifimacfilterstatus>2</wifimacfilterstatus><enable>...</enable><Ssids>
     *   <Ssid><Index>0</Index><wifimacwhitelist>...</wifimacwhitelist>
     *   <wifimacblacklist><WifiMacFilterMac0>...</WifiMacFilterMac0><wifihostname0>...</wifihostname0></wifimacblacklist>
     *   </Ssid>...
     * </Ssids></response>
     *
     * - Converts root <response> to <request>.
     * - On block: keeps <wifimacfilterstatus>=2, keeps <enable> verbatim, keeps <wifimacwhitelist> and
     *   every other <Ssid> untouched byte-for-byte, and appends the new device into <wifimacblacklist>
     *   of the target SSID using the NEXT slot number after the last existing WifiMacFilterMacN.
     * - On unblock: removes the matching WifiMacFilterMacN/wifihostnameN from <wifimacblacklist>.
     */
    fun patchWhitelistBlacklistMacFilterXml(
        rawXml: String,
        targetSsidIndex: String,
        targetMac: String,
        targetHostName: String,
        block: Boolean
    ): String {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)

        val responseOpenRegex = Regex("""<\s*response(\b[^>]*)>""", RegexOption.IGNORE_CASE)
        val responseCloseRegex = Regex("""<\s*/\s*response\s*>""", RegexOption.IGNORE_CASE)
        var result = responseOpenRegex.find(rawXml)?.let { m ->
            rawXml.replaceRange(m.range, "<request${m.groupValues[1]}>")
        } ?: rawXml
        result = responseCloseRegex.find(result)?.let { m ->
            result.replaceRange(m.range, "</request>")
        } ?: result

        if (block) {
            val statusPaired = Regex("""(<\s*(wifimacfilterstatus)\s*>)([\s\S]*?)(<\s*/\s*\2\s*>)""", RegexOption.IGNORE_CASE)
            val statusSelfClosing = Regex("""<\s*(wifimacfilterstatus)\s*/>""", RegexOption.IGNORE_CASE)
            val pairedMatch = statusPaired.find(result)
            val selfMatch = if (pairedMatch == null) statusSelfClosing.find(result) else null
            result = when {
                pairedMatch != null -> result.replaceRange(
                    pairedMatch.range,
                    "${pairedMatch.groupValues[1]}2${pairedMatch.groupValues[4]}"
                )
                selfMatch != null -> {
                    val tag = selfMatch.groupValues[1]
                    result.replaceRange(selfMatch.range, "<$tag>2</$tag>")
                }
                else -> result
            }
        }

        val ssidBlockRegex = Regex(
            """(<\s*Ssid\b[^>]*>)([\s\S]*?)(<\s*/\s*Ssid\s*>)""",
            RegexOption.IGNORE_CASE
        )
        val indexRegex = Regex("""<\s*Index\s*>([\s\S]*?)<\s*/\s*Index\s*>""", RegexOption.IGNORE_CASE)
        val ssidMatches = ssidBlockRegex.findAll(result).toList()
        if (ssidMatches.isEmpty()) return result

        val sb = StringBuilder(result.length + 128)
        var cursor = 0
        var patched = false

        for (match in ssidMatches) {
            val openTag = match.groupValues[1]
            val inner = match.groupValues[2]
            val closeTag = match.groupValues[3]
            val idxValue = indexRegex.find(inner)?.groupValues?.get(1)?.trim()

            sb.append(result, cursor, match.range.first)
            if (!patched && idxValue == targetSsidIndex) {
                patched = true
                sb.append(openTag)
                sb.append(patchSsidBlacklistBlock(inner, normalizedMac, cleanHostName, block))
                sb.append(closeTag)
            } else {
                sb.append(match.value)
            }
            cursor = match.range.last + 1
        }
        sb.append(result, cursor, result.length)
        return sb.toString()
    }

    private fun patchSsidBlacklistBlock(
        ssidInner: String,
        normalizedMac: String,
        cleanHostName: String,
        block: Boolean
    ): String {
        val pairedBlacklist = Regex(
            """(<\s*(wifimacblacklist)\s*>)([\s\S]*?)(<\s*/\s*\2\s*>)""",
            RegexOption.IGNORE_CASE
        )
        val selfBlacklist = Regex("""<\s*(wifimacblacklist)\s*/>""", RegexOption.IGNORE_CASE)
        val macSlotRegex = Regex(
            """<\s*(WifiMacFilterMac(\d+))\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""",
            RegexOption.IGNORE_CASE
        )
        val hostPrefixRegex = Regex("""<\s*(wifihostname)\d+\s*(?:>|/>)""", RegexOption.IGNORE_CASE)

        val pairedMatch = pairedBlacklist.find(ssidInner)
        if (pairedMatch != null) {
            val openTag = pairedMatch.groupValues[1]
            val inner = pairedMatch.groupValues[3]
            val closeTag = pairedMatch.groupValues[4]
            val macMatches = macSlotRegex.findAll(inner).toList()

            if (block) {
                val alreadyExists = macMatches.any {
                    it.groupValues[3].trim().equals(normalizedMac, ignoreCase = true)
                }
                if (alreadyExists) return ssidInner

                val macPrefix = macMatches.firstOrNull()?.groupValues?.get(1)
                    ?.replace(Regex("\\d+$"), "") ?: "WifiMacFilterMac"
                val hostPrefix = hostPrefixRegex.find(inner)?.groupValues?.get(1) ?: "wifihostname"
                val maxSlot = macMatches.mapNotNull { it.groupValues[2].toIntOrNull() }.maxOrNull() ?: -1
                val nextSlot = maxSlot + 1
                val newEntry = "<$macPrefix$nextSlot>${escapeXml(normalizedMac)}</$macPrefix$nextSlot>" +
                    "<$hostPrefix$nextSlot>${escapeXml(cleanHostName)}</$hostPrefix$nextSlot>"
                return ssidInner.replaceRange(pairedMatch.range, "$openTag$inner$newEntry$closeTag")
            } else {
                var newInner = inner
                val slotsToRemove = macMatches.filter {
                    it.groupValues[3].trim().equals(normalizedMac, ignoreCase = true)
                }.map { it.groupValues[2] }.toSet()
                if (slotsToRemove.isEmpty()) return ssidInner

                val removalMatches = mutableListOf<IntRange>()
                for (slot in slotsToRemove) {
                    val mRegex = Regex(
                        """<\s*(WifiMacFilterMac${Regex.escape(slot)})\s*(?:>[\s\S]*?<\s*/\s*\1\s*>|/>)""",
                        RegexOption.IGNORE_CASE
                    )
                    val hRegex = Regex(
                        """<\s*(wifihostname${Regex.escape(slot)})\s*(?:>[\s\S]*?<\s*/\s*\1\s*>|/>)""",
                        RegexOption.IGNORE_CASE
                    )
                    mRegex.findAll(newInner).forEach { removalMatches.add(it.range) }
                    hRegex.findAll(newInner).forEach { removalMatches.add(it.range) }
                }
                removalMatches.sortedByDescending { it.first }.forEach { range ->
                    newInner = newInner.replaceRange(range, "")
                }
                return ssidInner.replaceRange(pairedMatch.range, "$openTag$newInner$closeTag")
            }
        }

        val selfMatch = selfBlacklist.find(ssidInner)
        if (selfMatch != null && block) {
            val tag = selfMatch.groupValues[1]
            val replacement = "<$tag><WifiMacFilterMac0>${escapeXml(normalizedMac)}</WifiMacFilterMac0>" +
                "<wifihostname0>${escapeXml(cleanHostName)}</wifihostname0></$tag>"
            return ssidInner.replaceRange(selfMatch.range, replacement)
        }

        return ssidInner
    }

    /**
     * Builds the ordered list of (attemptName, xmlPayload) candidates to send to
     * /api/wlan/multi-macfilter-settings, all representing the exact same requested
     * state while preserving unrelated entries and removing duplicate payloads:
     *
     * A) Full structure from -ex after add/remove with WifiMacFilterMacN/wifihostnameN
     *    inside every <wifimacblacklist> renumbered sequentially from 0 with no gaps.
     * B) Same renumbered structure containing ONLY the target <Ssid> inside <Ssids>,
     *    preserving root <enable> and <wifimacfilterstatus>.
     * C) Full renumbered structure without root <enable>.
     * D) Full renumbered structure prefixed with the UTF-8 XML declaration.
     * E) Flat legacy format for ALL SSIDs in [ssidFilters] with WifiMacFilterStatus=2
     *    and all read WifiMacFilterMac0..N / wifihostname0..N slots, modifying only [targetSsidIndex].
     */
    fun buildMacFilterAttemptPayloads(
        rawExXml: String,
        ssidFilters: List<SsidMacFilter>,
        targetSsidIndex: String,
        targetMac: String,
        targetHostName: String,
        block: Boolean
    ): List<Pair<String, String>> {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)
        val candidates = mutableListOf<Pair<String, String>>()

        if (rawExXml.isNotBlank()) {
            val baseRequest = normalizeToRequestRoot(stripXmlDeclaration(rawExXml))
            val variantA = if (isWhitelistBlacklistExXml(baseRequest)) {
                renumberWhitelistBlacklistPayload(
                    requestXml = baseRequest,
                    targetSsidIndex = targetSsidIndex,
                    normalizedMac = normalizedMac,
                    cleanHostName = cleanHostName,
                    block = block
                )
            } else {
                stripXmlDeclaration(
                    patchRawMacFilterXml(
                        rawXml = baseRequest,
                        targetSsidIndex = targetSsidIndex,
                        targetMac = normalizedMac,
                        targetHostName = cleanHostName,
                        block = block
                    )
                )
            }
            val variantB = keepOnlyTargetSsid(variantA, targetSsidIndex)
            val variantC = removeRootEnableTag(variantA)
            val variantD = """<?xml version="1.0" encoding="UTF-8"?>$variantA"""

            candidates.add("A: كامل مُرقّم" to variantA)
            candidates.add("B: SSID مستهدف فقط" to variantB)
            candidates.add("C: كامل بدون enable" to variantC)
            candidates.add("D: كامل بإعلان XML" to variantD)
        }

        if (ssidFilters.isNotEmpty()) {
            val variantE = buildLegacyFlatAllSsidsXml(
                ssidFilters = ssidFilters,
                targetSsidIndex = targetSsidIndex,
                normalizedMac = normalizedMac,
                cleanHostName = cleanHostName,
                block = block
            )
            candidates.add("E: legacy مسطّحة لكل الشبكات" to variantE)
        }

        val seenBodies = mutableSetOf<String>()
        return candidates.filter { (_, body) ->
            body.isNotBlank() && seenBodies.add(body)
        }
    }

    private fun stripXmlDeclaration(xml: String): String {
        return xml.replace(Regex("""^\s*<\?xml[^>]*\?>\s*""", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun normalizeToRequestRoot(xml: String): String {
        val responseOpenRegex = Regex("""<\s*response(\b[^>]*)>""", RegexOption.IGNORE_CASE)
        val responseCloseRegex = Regex("""<\s*/\s*response\s*>""", RegexOption.IGNORE_CASE)
        var result = responseOpenRegex.find(xml)?.let { m ->
            xml.replaceRange(m.range, "<request${m.groupValues[1]}>")
        } ?: xml
        result = responseCloseRegex.findAll(result).lastOrNull()?.let { m ->
            result.replaceRange(m.range, "</request>")
        } ?: result
        return result
    }

    private fun renumberWhitelistBlacklistPayload(
        requestXml: String,
        targetSsidIndex: String,
        normalizedMac: String,
        cleanHostName: String,
        block: Boolean
    ): String {
        var result = requestXml
        if (block) {
            val statusPaired = Regex(
                """(<\s*(wifimacfilterstatus)\s*>)([\s\S]*?)(<\s*/\s*\2\s*>)""",
                RegexOption.IGNORE_CASE
            )
            val statusSelfClosing = Regex("""<\s*(wifimacfilterstatus)\s*/>""", RegexOption.IGNORE_CASE)
            val pairedMatch = statusPaired.find(result)
            val selfMatch = if (pairedMatch == null) statusSelfClosing.find(result) else null
            result = when {
                pairedMatch != null -> result.replaceRange(
                    pairedMatch.range,
                    "${pairedMatch.groupValues[1]}2${pairedMatch.groupValues[4]}"
                )
                selfMatch != null -> {
                    val tag = selfMatch.groupValues[1]
                    result.replaceRange(selfMatch.range, "<$tag>2</$tag>")
                }
                else -> result
            }
        }

        val ssidBlockRegex = Regex(
            """(<\s*Ssid\b[^>]*>)([\s\S]*?)(<\s*/\s*Ssid\s*>)""",
            RegexOption.IGNORE_CASE
        )
        val indexRegex = Regex("""<\s*Index\s*>([\s\S]*?)<\s*/\s*Index\s*>""", RegexOption.IGNORE_CASE)
        val ssidMatches = ssidBlockRegex.findAll(result).toList()
        if (ssidMatches.isEmpty()) return result

        val sb = StringBuilder(result.length + 128)
        var cursor = 0
        var patchedTarget = false

        for (match in ssidMatches) {
            val openTag = match.groupValues[1]
            val inner = match.groupValues[2]
            val closeTag = match.groupValues[3]
            val idxValue = indexRegex.find(inner)?.groupValues?.get(1)?.trim()
            val isTarget = !patchedTarget && idxValue == targetSsidIndex
            if (isTarget) patchedTarget = true

            sb.append(result, cursor, match.range.first)
            sb.append(openTag)
            sb.append(
                rewriteSsidBlacklistRenumbered(
                    ssidInner = inner,
                    modifyTarget = isTarget,
                    normalizedMac = normalizedMac,
                    cleanHostName = cleanHostName,
                    block = block
                )
            )
            sb.append(closeTag)
            cursor = match.range.last + 1
        }
        sb.append(result, cursor, result.length)
        return sb.toString()
    }

    private fun rewriteSsidBlacklistRenumbered(
        ssidInner: String,
        modifyTarget: Boolean,
        normalizedMac: String,
        cleanHostName: String,
        block: Boolean
    ): String {
        val pairedBlacklist = Regex(
            """(<\s*(wifimacblacklist)\s*>)([\s\S]*?)(<\s*/\s*\2\s*>)""",
            RegexOption.IGNORE_CASE
        )
        val selfBlacklist = Regex("""<\s*(wifimacblacklist)\s*/>""", RegexOption.IGNORE_CASE)

        val pairedMatch = pairedBlacklist.find(ssidInner)
        if (pairedMatch != null) {
            val openTag = pairedMatch.groupValues[1]
            val inner = pairedMatch.groupValues[3]
            val closeTag = pairedMatch.groupValues[4]

            val macSlotRegex = Regex(
                """<\s*(WifiMacFilterMac(\d+))\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""",
                RegexOption.IGNORE_CASE
            )
            val hostSlotRegex = Regex(
                """<\s*(wifihostname(\d+))\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""",
                RegexOption.IGNORE_CASE
            )
            val macMatches = macSlotRegex.findAll(inner).toList()
            val hostMatches = hostSlotRegex.findAll(inner).toList()

            val macPrefix = macMatches.firstOrNull()?.groupValues?.get(1)
                ?.replace(Regex("\\d+$"), "") ?: "WifiMacFilterMac"
            val hostPrefix = hostMatches.firstOrNull()?.groupValues?.get(1)
                ?.replace(Regex("\\d+$"), "") ?: "wifihostname"

            val macBySlot = sortedMapOf<Int, String>()
            val hostBySlot = mutableMapOf<Int, String>()
            macMatches.forEach { m ->
                val slot = m.groupValues[2].toIntOrNull() ?: return@forEach
                macBySlot[slot] = m.groupValues[3].trim()
            }
            hostMatches.forEach { h ->
                val slot = h.groupValues[2].toIntOrNull() ?: return@forEach
                hostBySlot[slot] = h.groupValues[3].trim()
            }

            val entries = mutableListOf<MacFilterEntry>()
            for ((slot, mac) in macBySlot) {
                if (mac.isNotBlank()) {
                    entries.add(MacFilterEntry(macAddress = mac, hostName = hostBySlot[slot].orEmpty()))
                }
            }

            if (modifyTarget) {
                if (block) {
                    val existingIdx = entries.indexOfFirst {
                        it.macAddress.equals(normalizedMac, ignoreCase = true)
                    }
                    if (existingIdx == -1) {
                        entries.add(MacFilterEntry(normalizedMac, cleanHostName))
                    } else if (entries[existingIdx].hostName.isBlank()) {
                        entries[existingIdx] = MacFilterEntry(entries[existingIdx].macAddress, cleanHostName)
                    }
                } else {
                    entries.removeAll { it.macAddress.equals(normalizedMac, ignoreCase = true) }
                }
            }

            val rebuilt = buildString {
                entries.forEachIndexed { idx, entry ->
                    append("<$macPrefix$idx>${escapeXml(entry.macAddress)}</$macPrefix$idx>")
                    append("<$hostPrefix$idx>${escapeXml(entry.hostName)}</$hostPrefix$idx>")
                }
            }
            return ssidInner.replaceRange(pairedMatch.range, "$openTag$rebuilt$closeTag")
        }

        val selfMatch = selfBlacklist.find(ssidInner)
        if (selfMatch != null && modifyTarget && block) {
            val tag = selfMatch.groupValues[1]
            val replacement = "<$tag><WifiMacFilterMac0>${escapeXml(normalizedMac)}</WifiMacFilterMac0>" +
                "<wifihostname0>${escapeXml(cleanHostName)}</wifihostname0></$tag>"
            return ssidInner.replaceRange(selfMatch.range, replacement)
        }

        return ssidInner
    }

    private fun keepOnlyTargetSsid(requestXml: String, targetSsidIndex: String): String {
        val ssidsRegex = Regex(
            """(<\s*Ssids\b[^>]*>)([\s\S]*?)(<\s*/\s*Ssids\s*>)""",
            RegexOption.IGNORE_CASE
        )
        val ssidsMatch = ssidsRegex.find(requestXml) ?: return requestXml
        val openSsids = ssidsMatch.groupValues[1]
        val innerSsids = ssidsMatch.groupValues[2]
        val closeSsids = ssidsMatch.groupValues[3]

        val ssidBlockRegex = Regex(
            """<\s*Ssid\b[^>]*>[\s\S]*?<\s*/\s*Ssid\s*>""",
            RegexOption.IGNORE_CASE
        )
        val indexRegex = Regex("""<\s*Index\s*>([\s\S]*?)<\s*/\s*Index\s*>""", RegexOption.IGNORE_CASE)
        val ssidMatches = ssidBlockRegex.findAll(innerSsids).toList()
        if (ssidMatches.isEmpty()) return requestXml

        val targetBlock = ssidMatches.firstOrNull { m ->
            indexRegex.find(m.value)?.groupValues?.get(1)?.trim() == targetSsidIndex
        } ?: ssidMatches.first()

        return requestXml.replaceRange(ssidsMatch.range, "$openSsids${targetBlock.value}$closeSsids")
    }

    private fun removeRootEnableTag(requestXml: String): String {
        val ssidsStart = Regex("""<\s*Ssids\b""", RegexOption.IGNORE_CASE).find(requestXml)?.range?.first
            ?: requestXml.length
        val prefix = requestXml.substring(0, ssidsStart)
        val suffix = requestXml.substring(ssidsStart)
        val enableRegex = Regex(
            """<\s*enable\s*(?:>[\s\S]*?<\s*/\s*enable\s*>|/>)""",
            RegexOption.IGNORE_CASE
        )
        val match = enableRegex.find(prefix) ?: return requestXml
        return prefix.replaceRange(match.range, "") + suffix
    }

    private fun buildLegacyFlatAllSsidsXml(
        ssidFilters: List<SsidMacFilter>,
        targetSsidIndex: String,
        normalizedMac: String,
        cleanHostName: String,
        block: Boolean
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><request><Ssids>""")
        for (ssid in ssidFilters) {
            val updatedEntries = ssid.entries.toMutableList()
            if (ssid.index == targetSsidIndex) {
                if (block) {
                    val existingIdx = updatedEntries.indexOfFirst {
                        it.macAddress.equals(normalizedMac, ignoreCase = true)
                    }
                    if (existingIdx == -1) {
                        updatedEntries.add(MacFilterEntry(normalizedMac, cleanHostName))
                    } else if (updatedEntries[existingIdx].hostName.isBlank()) {
                        updatedEntries[existingIdx] = MacFilterEntry(normalizedMac, cleanHostName)
                    }
                } else {
                    updatedEntries.removeAll { it.macAddress.equals(normalizedMac, ignoreCase = true) }
                }
            }
            val totalSlots = maxOf(ssid.macSlotCount, ssid.entries.size, updatedEntries.size)
            sb.append("<Ssid>")
            sb.append("<Index>${escapeXml(ssid.index)}</Index>")
            sb.append("<WifiMacFilterStatus>${MacFilterState.BLACKLIST_STATUS}</WifiMacFilterStatus>")
            for (i in 0 until totalSlots) {
                val mac = updatedEntries.getOrNull(i)?.macAddress.orEmpty()
                sb.append("<WifiMacFilterMac$i>${escapeXml(mac)}</WifiMacFilterMac$i>")
            }
            for (i in 0 until totalSlots) {
                val host = updatedEntries.getOrNull(i)?.hostName.orEmpty()
                sb.append("<wifihostname$i>${escapeXml(host)}</wifihostname$i>")
            }
            sb.append("</Ssid>")
        }
        sb.append("</Ssids></request>")
        return sb.toString()
    }

    /**
     * Builds the exact legacy XML format for /api/wlan/multi-macfilter-settings targeting ONE SSID:
     * <request><Ssids><Ssid><Index>N</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>
     * <WifiMacFilterMac0>...</WifiMacFilterMac0>...<wifihostname0>...</wifihostname0>...
     * </Ssid></Ssids></request>
     *
     * Never emits <macfilters> / -ex tags.
     */
    fun buildLegacySingleSsidMacFilterXml(
        ssid: SsidMacFilter,
        targetMac: String,
        targetHostName: String,
        block: Boolean,
        slotCountOverride: Int? = null
    ): String {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)

        val updatedEntries = ssid.entries.toMutableList()
        if (block) {
            val existingIdx = updatedEntries.indexOfFirst {
                it.macAddress.equals(normalizedMac, ignoreCase = true)
            }
            if (existingIdx == -1) {
                updatedEntries.add(MacFilterEntry(normalizedMac, cleanHostName))
            } else if (updatedEntries[existingIdx].hostName.isBlank()) {
                updatedEntries[existingIdx] = MacFilterEntry(normalizedMac, cleanHostName)
            }
        } else {
            updatedEntries.removeAll { it.macAddress.equals(normalizedMac, ignoreCase = true) }
        }

        val readSlotCount = maxOf(
            slotCountOverride ?: 0,
            ssid.macSlotCount,
            ssid.entries.size
        )
        val totalSlots = maxOf(readSlotCount, updatedEntries.size)
        val statusToSend = if (block) MacFilterState.BLACKLIST_STATUS else ssid.status

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.append("<request><Ssids><Ssid>")
        sb.append("<Index>${escapeXml(ssid.index)}</Index>")
        sb.append("<WifiMacFilterStatus>$statusToSend</WifiMacFilterStatus>")
        for (i in 0 until totalSlots) {
            val mac = updatedEntries.getOrNull(i)?.macAddress.orEmpty()
            sb.append("<WifiMacFilterMac$i>${escapeXml(mac)}</WifiMacFilterMac$i>")
        }
        for (i in 0 until totalSlots) {
            val host = updatedEntries.getOrNull(i)?.hostName.orEmpty()
            sb.append("<wifihostname$i>${escapeXml(host)}</wifihostname$i>")
        }
        sb.append("</Ssid></Ssids></request>")
        return sb.toString()
    }

    /**
     * Builds the single-device MAC filter XML body for /api/wlan/mac-filter:
     * <request><wifihostname>...</wifihostname><WifiMacFilterMac>...</WifiMacFilterMac></request>
     */
    fun buildSingleMacFilterXml(
        targetHostName: String,
        targetMac: String
    ): String {
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        return """<?xml version="1.0" encoding="UTF-8"?><request><wifihostname>${escapeXml(cleanHostName)}</wifihostname><WifiMacFilterMac>${escapeXml(normalizedMac)}</WifiMacFilterMac></request>"""
    }

    /**
     * Produces a sanitized structural outline of the MAC filter XML showing:
     * - Exact tag names, nesting, and order.
     * - Values ONLY for <Index>, <WifiMacFilterStatus>, and <enable>.
     * - No MAC addresses, hostnames, or other leaf values (non-empty values replaced with ***).
     */
    fun extractSanitizedMacFilterStructure(xml: String): String {
        if (xml.isBlank()) return "رد فارغ."
        val parser = createParser(xml) ?: return "تعذّر إنشاء محلل XML."

        val out = StringBuilder()
        var depth = 0
        val tagStack = ArrayDeque<String>()
        val textBuffer = StringBuilder()
        var hasChildElement = BooleanArray(64)

        fun ensureCapacity(d: Int) {
            if (d >= hasChildElement.size) {
                hasChildElement = hasChildElement.copyOf(d + 32)
            }
        }

        fun indent(level: Int): String = "  ".repeat(level.coerceAtLeast(0))

        return try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name.orEmpty()
                        if (depth > 0) {
                            ensureCapacity(depth - 1)
                            if (!hasChildElement[depth - 1]) {
                                out.append('\n')
                            }
                            hasChildElement[depth - 1] = true
                        }
                        ensureCapacity(depth)
                        hasChildElement[depth] = false
                        tagStack.addLast(name)
                        textBuffer.clear()
                        out.append(indent(depth)).append('<').append(name).append('>')
                        depth++
                    }
                    XmlPullParser.TEXT -> {
                        if (tagStack.isNotEmpty()) {
                            textBuffer.append(parser.text.orEmpty())
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name.orEmpty()
                        depth = (depth - 1).coerceAtLeast(0)
                        if (tagStack.isNotEmpty()) tagStack.removeLast()

                        val hadChildren = if (depth < hasChildElement.size) hasChildElement[depth] else false
                        if (hadChildren) {
                            out.append(indent(depth)).append("</").append(name).append(">\n")
                        } else {
                            val rawText = textBuffer.toString().trim()
                            val keepValue = name.equals("Index", ignoreCase = true) ||
                                name.equals("WifiMacFilterStatus", ignoreCase = true) ||
                                name.equals("enable", ignoreCase = true)
                            val safeValue = when {
                                keepValue -> rawText
                                rawText.isEmpty() -> ""
                                else -> "***"
                            }
                            out.append(safeValue).append("</").append(name).append(">\n")
                        }
                        textBuffer.clear()
                    }
                }
                event = parser.next()
            }
            out.toString().trimEnd().ifBlank { "لا توجد وسوم في الرد." }
        } catch (e: Exception) {
            val partial = out.toString().trimEnd()
            if (partial.isNotBlank()) {
                "$partial\n[تحذير: توقف التحليل - ${e.javaClass.simpleName}]"
            } else {
                "تعذّر تحليل بنية XML (${e.javaClass.simpleName})."
            }
        }
    }

    private fun appendSsidBodyPreservingOrder(
        sb: StringBuilder,
        ssid: SsidMacFilter,
        updatedEntries: List<MacFilterEntry>
    ) {
        val macRegex = Regex("^WifiMacFilterMac(\\d+)$", RegexOption.IGNORE_CASE)
        val hostRegex = Regex("^wifihostname(\\d+)$", RegexOption.IGNORE_CASE)

        val ordered = if (ssid.orderedFields.isNotEmpty()) {
            ssid.orderedFields
        } else {
            buildList {
                add(ssid.indexTagName to ssid.index)
                add(ssid.statusTagName to ssid.status.toString())
                ssid.extraFields.forEach { (k, v) -> add(k to v) }
                if (ssid.macSlotFormat == MacSlotFormat.INDEXED_LIST_EX) {
                    add(MACFILTERS_SENTINEL to "")
                }
            }
        }

        var wroteNested = false
        val maxExistingSlot = ordered.mapNotNull { (tag, _) ->
            macRegex.matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull() ?: -1

        // Map entries cleanly into existing numbered slots, keeping empty slots verbatim
        val slotValues = linkedMapOf<Int, MacFilterEntry?>()
        val slotsToKeep = if (ssid.macSlotCount > 0) {
            (0..maxOf(maxExistingSlot, ssid.macSlotCount - 1)).toList()
        } else emptyList()

        if (ssid.macSlotFormat == MacSlotFormat.INDEXED_LEGACY) {
            for (slot in slotsToKeep) {
                slotValues[slot] = updatedEntries.getOrNull(slot)
            }
        }

        val emittedMacSlots = mutableSetOf<Int>()
        val emittedHostSlots = mutableSetOf<Int>()

        for ((tag, value) in ordered) {
            when {
                tag == MACFILTERS_SENTINEL -> {
                    wroteNested = true
                    appendNestedMacFilters(sb, ssid, updatedEntries)
                }
                tag.equals("Index", ignoreCase = true) -> {
                    sb.append("<$tag>${escapeXml(ssid.index)}</$tag>")
                }
                tag.equals("WifiMacFilterStatus", ignoreCase = true) -> {
                    // Preserve original WifiMacFilterStatus verbatim
                    sb.append("<$tag>${ssid.status}</$tag>")
                }
                macRegex.matches(tag) -> {
                    val slot = macRegex.matchEntire(tag)!!.groupValues[1].toIntOrNull() ?: 0
                    emittedMacSlots.add(slot)
                    val entryMac = if (ssid.macSlotFormat == MacSlotFormat.INDEXED_LEGACY) {
                        slotValues[slot]?.macAddress.orEmpty()
                    } else {
                        value
                    }
                    sb.append("<$tag>${escapeXml(entryMac)}</$tag>")
                }
                hostRegex.matches(tag) -> {
                    val slot = hostRegex.matchEntire(tag)!!.groupValues[1].toIntOrNull() ?: 0
                    emittedHostSlots.add(slot)
                    val entryHost = if (ssid.macSlotFormat == MacSlotFormat.INDEXED_LEGACY) {
                        slotValues[slot]?.hostName.orEmpty()
                    } else {
                        value
                    }
                    sb.append("<$tag>${escapeXml(entryHost)}</$tag>")
                }
                else -> {
                    sb.append("<$tag>${escapeXml(value)}</$tag>")
                }
            }
        }

        if (ssid.macSlotFormat == MacSlotFormat.INDEXED_LIST_EX) {
            if (!wroteNested) {
                appendNestedMacFilters(sb, ssid, updatedEntries)
            }
        } else {
            // Append any extra entries that exceeded original slot count
            val startExtra = (maxExistingSlot + 1).coerceAtLeast(0)
            for (idx in startExtra until updatedEntries.size) {
                val entry = updatedEntries[idx]
                if (!emittedMacSlots.contains(idx)) {
                    sb.append("<${ssid.macTagPrefix}$idx>${escapeXml(entry.macAddress)}</${ssid.macTagPrefix}$idx>")
                }
                if (!emittedHostSlots.contains(idx)) {
                    sb.append("<${ssid.hostTagPrefix}$idx>${escapeXml(entry.hostName)}</${ssid.hostTagPrefix}$idx>")
                }
            }
        }
    }

    private fun appendNestedMacFilters(
        sb: StringBuilder,
        ssid: SsidMacFilter,
        entries: List<MacFilterEntry>
    ) {
        sb.append("<${ssid.macFiltersTagName}>")
        entries.forEach { entry ->
            sb.append("<${ssid.macFilterItemTagName}>")
            sb.append("<${ssid.macValueTagName}>${escapeXml(entry.macAddress)}</${ssid.macValueTagName}>")
            sb.append("<${ssid.macHostTagName}>${escapeXml(entry.hostName)}</${ssid.macHostTagName}>")
            sb.append("</${ssid.macFilterItemTagName}>")
        }
        sb.append("</${ssid.macFiltersTagName}>")
    }

    /**
     * Multi-SSID helper preserving original WifiMacFilterStatus, exact field order, and empty slots per SSID.
     */
    fun buildUpdatedMacFilterXml(
        currentState: MacFilterState,
        targetMac: String,
        targetHostName: String,
        block: Boolean,
        targetSsidIndices: Set<String>? = null
    ): String {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        if (currentState.isFlatResponse) {
            sb.append("<request>")
        } else {
            sb.append("<request><Ssids>")
        }

        for (ssid in currentState.ssidFilters) {
            val shouldModify = targetSsidIndices == null || targetSsidIndices.contains(ssid.index)
            val entries = ssid.entries.toMutableList()
            if (shouldModify) {
                if (block) {
                    val existingIdx = entries.indexOfFirst {
                        it.macAddress.equals(normalizedMac, ignoreCase = true)
                    }
                    if (existingIdx == -1) {
                        entries.add(MacFilterEntry(normalizedMac, cleanHostName))
                    } else if (entries[existingIdx].hostName.isBlank()) {
                        entries[existingIdx] = MacFilterEntry(normalizedMac, cleanHostName)
                    }
                } else {
                    entries.removeAll { it.macAddress.equals(normalizedMac, ignoreCase = true) }
                }
            }
            if (!currentState.isFlatResponse) sb.append("<Ssid>")
            appendSsidBodyPreservingOrder(sb, ssid, entries)
            if (!currentState.isFlatResponse) sb.append("</Ssid>")
        }

        if (currentState.isFlatResponse) {
            sb.append("</request>")
        } else {
            sb.append("</Ssids></request>")
        }
        return sb.toString()
    }

    /**
     * Patches the EXACT raw XML returned by multi-macfilter-settings(-ex) verbatim:
     * - Preserves every field, empty slot, tag casing, whitespace, and every other <Ssid> block byte-for-byte.
     * - Converts root <response> tag to <request>.
     * - Inside ONLY the target <Ssid> block:
     *   - On block: sets WifiMacFilterStatus to 2 and inserts MAC into the FIRST empty slot.
     *   - On unblock: clears/removes matching MAC while keeping the rest of the XML untouched.
     */
    fun patchRawMacFilterXml(
        rawXml: String,
        targetSsidIndex: String,
        targetMac: String,
        targetHostName: String,
        block: Boolean
    ): String {
        val normalizedMac = targetMac.trim().uppercase(Locale.US)
        val cleanHostName = targetHostName.trim().ifBlank { "Device" }.take(32)

        val responseOpenRegex = Regex("""<\s*response(\b[^>]*)>""", RegexOption.IGNORE_CASE)
        val responseCloseRegex = Regex("""<\s*/\s*response\s*>""", RegexOption.IGNORE_CASE)
        var result = responseOpenRegex.find(rawXml)?.let { m ->
            rawXml.replaceRange(m.range, "<request${m.groupValues[1]}>")
        } ?: rawXml
        result = responseCloseRegex.find(result)?.let { m ->
            result.replaceRange(m.range, "</request>")
        } ?: result

        val ssidBlockRegex = Regex(
            """(<\s*Ssid\b[^>]*>)([\s\S]*?)(<\s*/\s*Ssid\s*>)""",
            RegexOption.IGNORE_CASE
        )
        val ssidMatches = ssidBlockRegex.findAll(result).toList()

        if (ssidMatches.isEmpty()) {
            return patchSingleSsidFragment(result, normalizedMac, cleanHostName, block)
        }

        val indexRegex = Regex("""<\s*Index\s*>([\s\S]*?)<\s*/\s*Index\s*>""", RegexOption.IGNORE_CASE)
        var patched = false
        val sb = StringBuilder(result.length + 128)
        var cursor = 0

        for (match in ssidMatches) {
            val openTag = match.groupValues[1]
            val inner = match.groupValues[2]
            val closeTag = match.groupValues[3]
            val idxValue = indexRegex.find(inner)?.groupValues?.get(1)?.trim()

            sb.append(result, cursor, match.range.first)
            if (!patched && idxValue == targetSsidIndex) {
                patched = true
                sb.append(openTag)
                sb.append(patchSingleSsidFragment(inner, normalizedMac, cleanHostName, block))
                sb.append(closeTag)
            } else {
                sb.append(match.value)
            }
            cursor = match.range.last + 1
        }
        sb.append(result, cursor, result.length)
        return sb.toString()
    }

    private fun patchSingleSsidFragment(
        fragment: String,
        normalizedMac: String,
        cleanHostName: String,
        block: Boolean
    ): String {
        var out = fragment

        // 1. On block, switch ONLY this target SSID's WifiMacFilterStatus to 2 (blacklist)
        if (block) {
            val statusPaired = Regex("""(<\s*(WifiMacFilterStatus)\s*>)([\s\S]*?)(<\s*/\s*\2\s*>)""", RegexOption.IGNORE_CASE)
            val statusSelfClosing = Regex("""<\s*(WifiMacFilterStatus)\s*/>""", RegexOption.IGNORE_CASE)
            val pairedStatusMatch = statusPaired.find(out)
            val selfStatusMatch = if (pairedStatusMatch == null) statusSelfClosing.find(out) else null
            out = when {
                pairedStatusMatch != null -> out.replaceRange(
                    pairedStatusMatch.range,
                    "${pairedStatusMatch.groupValues[1]}2${pairedStatusMatch.groupValues[4]}"
                )
                selfStatusMatch != null -> {
                    val tag = selfStatusMatch.groupValues[1]
                    out.replaceRange(selfStatusMatch.range, "<$tag>2</$tag>")
                }
                else -> out
            }
        }

        // 2. Patch indexed WifiMacFilterMacN / wifihostnameN slots in-place when present
        val macSlotRegex = Regex(
            """<\s*(WifiMacFilterMac(\d+))\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""",
            RegexOption.IGNORE_CASE
        )
        val macSlotMatches = macSlotRegex.findAll(out).toList()
        if (macSlotMatches.isNotEmpty()) {
            val existingMatch = macSlotMatches.firstOrNull {
                it.groupValues[3].trim().equals(normalizedMac, ignoreCase = true)
            }
            if (block) {
                if (existingMatch != null) return out
                val firstEmpty = macSlotMatches.firstOrNull {
                    it.groupValues[3].trim().isEmpty()
                }
                if (firstEmpty != null) {
                    val tag = firstEmpty.groupValues[1]
                    val slotNum = firstEmpty.groupValues[2]
                    out = out.replaceRange(firstEmpty.range, "<$tag>${escapeXml(normalizedMac)}</$tag>")
                    out = patchMatchingHostSlot(out, slotNum, cleanHostName, clear = false)
                }
                return out
            } else {
                var clearedOut = out
                // Clear in reverse range order so indices stay valid
                macSlotMatches.filter {
                    it.groupValues[3].trim().equals(normalizedMac, ignoreCase = true)
                }.sortedByDescending { it.range.first }.forEach { match ->
                    val tag = match.groupValues[1]
                    val slotNum = match.groupValues[2]
                    clearedOut = clearedOut.replaceRange(match.range, "<$tag></$tag>")
                    clearedOut = patchMatchingHostSlot(clearedOut, slotNum, "", clear = true)
                }
                return clearedOut
            }
        }

        // 3. Patch nested <macfilters>...</macfilters> or <macfilters/> in-place (-ex format)
        val itemRegex = Regex("""<\s*(macfilter)\s*>([\s\S]*?)<\s*/\s*\1\s*>""", RegexOption.IGNORE_CASE)
        val valRegex = Regex("""<\s*(value|mac)\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""", RegexOption.IGNORE_CASE)
        val hostRegex = Regex("""<\s*(hostname)\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""", RegexOption.IGNORE_CASE)

        val macfiltersPaired = Regex("""(<\s*(macfilters)\s*>)([\s\S]*?)(<\s*/\s*\2\s*>)""", RegexOption.IGNORE_CASE)
        val macfiltersSelfClosing = Regex("""<\s*(macfilters)\s*/>""", RegexOption.IGNORE_CASE)

        val pairedMatch = macfiltersPaired.find(out)
        if (pairedMatch != null) {
            val openTag = pairedMatch.groupValues[1]
            val inner = pairedMatch.groupValues[3]
            val closeTag = pairedMatch.groupValues[4]
            val items = itemRegex.findAll(inner).toList()
            val itemTag = items.firstOrNull()?.groupValues?.get(1) ?: "macfilter"
            val valTag = items.firstOrNull()?.let { valRegex.find(it.groupValues[2])?.groupValues?.get(1) } ?: "value"
            val hostTag = items.firstOrNull()?.let { hostRegex.find(it.groupValues[2])?.groupValues?.get(1) } ?: "hostname"

            if (block) {
                val alreadyPresent = items.any {
                    valRegex.find(it.groupValues[2])?.groupValues?.get(2)?.trim()
                        ?.equals(normalizedMac, ignoreCase = true) == true
                }
                if (alreadyPresent) return out

                val emptyItem = items.firstOrNull {
                    valRegex.find(it.groupValues[2])?.groupValues?.get(2)?.trim().isNullOrEmpty()
                }
                val newInner = if (emptyItem != null) {
                    var itemContent = emptyItem.groupValues[2]
                    val vm = valRegex.find(itemContent)
                    if (vm != null) {
                        val vt = vm.groupValues[1]
                        itemContent = itemContent.replaceRange(vm.range, "<$vt>${escapeXml(normalizedMac)}</$vt>")
                    }
                    val hm = hostRegex.find(itemContent)
                    if (hm != null) {
                        val ht = hm.groupValues[1]
                        itemContent = itemContent.replaceRange(hm.range, "<$ht>${escapeXml(cleanHostName)}</$ht>")
                    }
                    inner.replaceRange(emptyItem.range, "<${emptyItem.groupValues[1]}>$itemContent</${emptyItem.groupValues[1]}>")
                } else {
                    val newEntry = "<$itemTag><$valTag>${escapeXml(normalizedMac)}</$valTag><$hostTag>${escapeXml(cleanHostName)}</$hostTag></$itemTag>"
                    inner + newEntry
                }
                return out.replaceRange(pairedMatch.range, "$openTag$newInner$closeTag")
            } else {
                var newInner = inner
                items.filter {
                    valRegex.find(it.groupValues[2])?.groupValues?.get(2)?.trim()
                        ?.equals(normalizedMac, ignoreCase = true) == true
                }.sortedByDescending { it.range.first }.forEach { m ->
                    newInner = newInner.replaceRange(m.range, "")
                }
                return out.replaceRange(pairedMatch.range, "$openTag$newInner$closeTag")
            }
        }

        val selfMatch = macfiltersSelfClosing.find(out)
        if (selfMatch != null && block) {
            val tag = selfMatch.groupValues[1]
            val newBlock = "<$tag><macfilter><value>${escapeXml(normalizedMac)}</value><hostname>${escapeXml(cleanHostName)}</hostname></macfilter></$tag>"
            return out.replaceRange(selfMatch.range, newBlock)
        }

        return out
    }

    private fun patchMatchingHostSlot(
        fragment: String,
        slotNum: String,
        hostName: String,
        clear: Boolean
    ): String {
        val hostRegex = Regex(
            """<\s*(wifihostname${Regex.escape(slotNum)})\s*(?:>([\s\S]*?)<\s*/\s*\1\s*>|/>)""",
            RegexOption.IGNORE_CASE
        )
        val match = hostRegex.find(fragment) ?: return fragment
        val tag = match.groupValues[1]
        val existing = match.groupValues[2].trim()
        return if (clear) {
            fragment.replaceRange(match.range, "<$tag></$tag>")
        } else if (existing.isEmpty()) {
            fragment.replaceRange(match.range, "<$tag>${escapeXml(hostName)}</$tag>")
        } else {
            fragment
        }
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
        if (DANGEROUS_XML_REGEX.containsMatchIn(xml)) return null
        return try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
                runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#validation", false) }
            }
            factory.newPullParser().apply {
                runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
                runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#validation", false) }
                setInput(StringReader(xml))
            }
        } catch (_: Exception) {
            null
        }
    }
}
