package com.example.data.network

import com.example.data.model.DhcpSettingsState
import com.example.data.model.DiagnosticProbeResult
import com.example.data.model.NetworkSettingsState
import com.example.data.model.ParentalControlRule
import com.example.data.model.ParentalControlState
import com.example.data.model.RouterErrorType
import com.example.data.model.RouterException
import com.example.data.model.SecuritySettingsState
import com.example.data.model.SmsMessage
import com.example.data.model.SmsState
import com.example.data.model.SystemInfoState
import com.example.data.model.WifiSettingsState
import com.example.data.model.WifiSsidConfig
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Extended HiLink WebUI API client covering all router settings pages plus
 * the read-only 45-endpoint diagnostic scanner.
 *
 * Every mutation uses read-modify-write where applicable, fresh SesTokInfo tokens,
 * single auto-relogin on session error codes (100003/125001/125002/125003), and
 * honest, copyable error messages containing feature name, tried paths, HTTP status,
 * and router error code — never passwords, tokens, or cookies.
 */
class HiLinkExtendedApi(private val hiLinkClient: HiLinkClient) {

    private data class ProbeOutcome(
        val endpoint: String,
        val httpCode: Int?,
        val errorCode: String?,
        val body: String
    )

    private fun featureError(
        featureName: String,
        outcomes: List<ProbeOutcome>,
        extra: String? = null
    ): RouterException {
        val details = outcomes.joinToString(" | ") { o ->
            buildString {
                append(o.endpoint)
                append(" (HTTP=").append(o.httpCode ?: "—")
                if (!o.errorCode.isNullOrBlank()) append(", كود=").append(o.errorCode)
                append(")")
            }
        }
        val msg = buildString {
            append("فشلت ميزة [").append(featureName).append("]")
            if (details.isNotBlank()) append(" — المسارات: ").append(details)
            if (!extra.isNullOrBlank()) append(" — ").append(extra)
            val allSession = outcomes.isNotEmpty() && outcomes.all { hiLinkClient.isSessionErrorCode(it.errorCode) }
            if (allSession) {
                append(" — الفيرموير يرفض هذه الميزة عبر الـAPI بعد إعادة الدخول.")
            }
        }
        return RouterException(
            type = RouterErrorType.API_ERROR,
            message = msg,
            errorCode = outcomes.lastOrNull { it.errorCode != null }?.errorCode
        )
    }

    private suspend fun getFirstWorking(
        host: String,
        endpoints: List<String>
    ): Pair<ProbeOutcome?, List<ProbeOutcome>> {
        val outcomes = mutableListOf<ProbeOutcome>()
        for (ep in endpoints) {
            try {
                val (code, body) = hiLinkClient.authenticatedGet(host, ep, freshToken = true)
                val err = HiLinkXmlParser.parseErrorCode(body)
                val outcome = ProbeOutcome(ep, code, err, body)
                outcomes.add(outcome)
                if (err == null && code in 200..299 && body.isNotBlank()) {
                    return outcome to outcomes
                }
            } catch (e: RouterException) {
                outcomes.add(ProbeOutcome(ep, null, e.errorCode, ""))
            }
        }
        return null to outcomes
    }

    private suspend fun postOrThrow(
        host: String,
        featureName: String,
        endpoints: List<String>,
        xmlBody: String
    ): String {
        val outcomes = mutableListOf<ProbeOutcome>()
        for (ep in endpoints) {
            try {
                val (code, body) = hiLinkClient.authenticatedPostXml(host, ep, xmlBody)
                val err = HiLinkXmlParser.parseErrorCode(body)
                outcomes.add(ProbeOutcome(ep, code, err, body))
                if (err == null && code in 200..299 && (HiLinkXmlParser.isOkResponse(body) || !body.contains("<error", ignoreCase = true))) {
                    return ep
                }
            } catch (e: RouterException) {
                outcomes.add(ProbeOutcome(ep, null, e.errorCode, ""))
            }
        }
        throw featureError(featureName, outcomes)
    }

    // ------------------------------------------------------------------
    // 1. Parental Controls (childrenprotect) — candidate endpoints
    // ------------------------------------------------------------------

    suspend fun fetchParentalControls(): ParentalControlState = hiLinkClient.withOperationLock { host ->
        val (hit, outcomes) = getFirstWorking(host, PARENTAL_ENDPOINTS)
        val urlHit = getFirstWorking(host, listOf("/api/security/url-filter")).first
        val urlItems = urlHit?.body?.let { parseSimpleTagValues(it, setOf("url", "Url", "value")) }.orEmpty()
        val urlEnabled = urlHit?.body?.let { parseBoolTag(it, "enable", "UrlFilterEnable") }

        if (hit == null) {
            throw featureError(
                "التحكم الأسري",
                outcomes,
                "لم يستجب أي مسار مرشّح. افتح «صيانة > الفحص التشخيصي» لمعرفة المسارات المدعومة في جهازك."
            )
        }
        val rules = parseParentalRules(hit.body)
        ParentalControlState(
            rules = rules,
            endpointUsed = hit.endpoint,
            rawXml = hit.body,
            urlFilterEnabled = urlEnabled,
            urlFilterItems = urlItems
        )
    }

    suspend fun saveParentalRule(
        current: ParentalControlState,
        newRule: ParentalControlRule
    ): ParentalControlState = hiLinkClient.withOperationLock { host ->
        val updatedRules = current.rules.filterNot { it.id == newRule.id } + newRule
        val xml = buildParentalRulesXml(updatedRules)
        val targetEndpoints = if (current.endpointUsed.isNotBlank()) {
            listOf(current.endpointUsed) + PARENTAL_ENDPOINTS.filterNot { it == current.endpointUsed }
        } else {
            PARENTAL_ENDPOINTS
        }
        val used = postOrThrow(host, "حفظ قاعدة التحكم الأسري", targetEndpoints, xml)
        val (reRead, _) = getFirstWorking(host, listOf(used))
        ParentalControlState(
            rules = reRead?.body?.let { parseParentalRules(it) } ?: updatedRules,
            endpointUsed = used,
            rawXml = reRead?.body.orEmpty(),
            urlFilterEnabled = current.urlFilterEnabled,
            urlFilterItems = current.urlFilterItems
        )
    }

    suspend fun deleteParentalRule(
        current: ParentalControlState,
        ruleId: String
    ): ParentalControlState = hiLinkClient.withOperationLock { host ->
        val updatedRules = current.rules.filterNot { it.id == ruleId }
        val xml = buildParentalRulesXml(updatedRules)
        val targetEndpoints = if (current.endpointUsed.isNotBlank()) listOf(current.endpointUsed) else PARENTAL_ENDPOINTS
        val used = postOrThrow(host, "حذف قاعدة التحكم الأسري", targetEndpoints, xml)
        val (reRead, _) = getFirstWorking(host, listOf(used))
        ParentalControlState(
            rules = reRead?.body?.let { parseParentalRules(it) } ?: updatedRules,
            endpointUsed = used,
            rawXml = reRead?.body.orEmpty(),
            urlFilterEnabled = current.urlFilterEnabled,
            urlFilterItems = current.urlFilterItems
        )
    }

    private fun buildParentalRulesXml(rules: List<ParentalControlRule>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><request><enable>1</enable><rules>""")
        rules.forEachIndexed { idx, r ->
            val weekDays = (0..6).joinToString("") { day -> if (r.activeDays.contains(day)) "1" else "0" }
            sb.append("<rule>")
            sb.append("<index>${escape(r.id.ifBlank { idx.toString() })}</index>")
            sb.append("<enable>${if (r.enabled) 1 else 0}</enable>")
            sb.append("<hostname>${escape(r.deviceName)}</hostname>")
            sb.append("<mac>${escape(r.macAddress.uppercase(Locale.US))}</mac>")
            sb.append("<starttime>${escape(r.startTime)}</starttime>")
            sb.append("<endtime>${escape(r.endTime)}</endtime>")
            sb.append("<weekdays>$weekDays</weekdays>")
            sb.append("</rule>")
        }
        sb.append("</rules></request>")
        return sb.toString()
    }

    private fun parseParentalRules(xml: String): List<ParentalControlRule> {
        val ruleRegex = Regex("""<\s*(?:rule|TimeRule|Item)\b[^>]*>([\s\S]*?)<\s*/\s*(?:rule|TimeRule|Item)\s*>""", RegexOption.IGNORE_CASE)
        return ruleRegex.findAll(xml).mapIndexedNotNull { idx, m ->
            val block = m.groupValues[1]
            val mac = extractTag(block, "mac", "Mac", "macaddr", "MacAddress").orEmpty()
            val name = extractTag(block, "hostname", "HostName", "name", "Name", "DeviceName").orEmpty()
            if (mac.isBlank() && name.isBlank()) return@mapIndexedNotNull null
            val enabled = extractTag(block, "enable", "Enable")?.let { it == "1" || it.equals("true", true) } ?: true
            val start = extractTag(block, "starttime", "StartTime", "start") ?: "08:00"
            val end = extractTag(block, "endtime", "EndTime", "end") ?: "22:00"
            val weekStr = extractTag(block, "weekdays", "WeekDays", "days").orEmpty()
            val days = if (weekStr.length == 7 && weekStr.all { it == '0' || it == '1' }) {
                weekStr.mapIndexedNotNull { i, ch -> if (ch == '1') i else null }.toSet()
            } else {
                (0..6).toSet()
            }
            ParentalControlRule(
                id = extractTag(block, "index", "Index", "id") ?: idx.toString(),
                deviceName = name.ifBlank { mac },
                macAddress = mac.uppercase(Locale.US),
                enabled = enabled,
                startTime = start,
                endTime = end,
                activeDays = days
            )
        }.toList()
    }

    // ------------------------------------------------------------------
    // 2. Traffic stats reset
    // ------------------------------------------------------------------

    suspend fun clearTrafficStats(): Unit = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host = host,
            featureName = "تصفير إحصائيات الاستهلاك",
            endpoints = listOf("/api/monitoring/clear-traffic"),
            xmlBody = """<?xml version="1.0" encoding="UTF-8"?><request><ClearTraffic>1</ClearTraffic></request>"""
        )
    }

    // ------------------------------------------------------------------
    // 3. SMS (read, send, delete, counts)
    // ------------------------------------------------------------------

    suspend fun fetchSmsState(): SmsState = hiLinkClient.withOperationLock { host ->
        val countHit = getFirstWorking(host, listOf("/api/sms/sms-count")).first
        val countMap = countHit?.body?.let { HiLinkXmlParser.parseFlatMap(it) }.orEmpty()
        val inboxCount = countMap["localinbox"]?.toIntOrNull() ?: 0
        val outboxCount = countMap["localoutbox"]?.toIntOrNull() ?: 0
        val unreadCount = countMap["localunread"]?.toIntOrNull() ?: 0

        val inboxReq = """<?xml version="1.0" encoding="UTF-8"?><request><PageIndex>1</PageIndex><ReadCount>20</ReadCount><BoxType>1</BoxType><SortType>0</SortType><Ascending>0</Ascending><UnreadPreferred>0</UnreadPreferred></request>"""
        val (code, body) = hiLinkClient.authenticatedPostXml(host, "/api/sms/sms-list", inboxReq)
        val err = HiLinkXmlParser.parseErrorCode(body)
        if (err != null || code !in 200..299) {
            throw featureError(
                "قراءة الرسائل SMS",
                listOf(ProbeOutcome("/api/sms/sms-list", code, err, body))
            )
        }
        val messages = parseSmsMessages(body, isSent = false)
        SmsState(
            messages = messages,
            unreadCount = unreadCount,
            inboxCount = inboxCount.coerceAtLeast(messages.size),
            outboxCount = outboxCount,
            endpointUsed = "/api/sms/sms-list"
        )
    }

    suspend fun sendSms(phone: String, content: String): Unit = hiLinkClient.withOperationLock { host ->
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><Index>-1</Index><Phones><Phone>${escape(phone.trim())}</Phone></Phones><Sca></Sca><Content>${escape(content)}</Content><Length>${content.length}</Length><Reserved>1</Reserved><Date>$dateStr</Date></request>"""
        postOrThrow(host, "إرسال رسالة SMS", listOf("/api/sms/send-sms"), xml)
    }

    suspend fun deleteSms(index: String): Unit = hiLinkClient.withOperationLock { host ->
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><Index>${escape(index)}</Index></request>"""
        postOrThrow(host, "حذف رسالة SMS", listOf("/api/sms/delete-sms"), xml)
    }

    private fun parseSmsMessages(xml: String, isSent: Boolean): List<SmsMessage> {
        val msgRegex = Regex("""<\s*Message\b[^>]*>([\s\S]*?)<\s*/\s*Message\s*>""", RegexOption.IGNORE_CASE)
        return msgRegex.findAll(xml).mapNotNull { m ->
            val block = m.groupValues[1]
            val index = extractTag(block, "Index") ?: return@mapNotNull null
            val smstat = extractTag(block, "Smstat") ?: "1"
            SmsMessage(
                index = index,
                phone = extractTag(block, "Phone").orEmpty(),
                content = extractTag(block, "Content").orEmpty(),
                date = extractTag(block, "Date").orEmpty(),
                isUnread = smstat == "0",
                isSent = isSent
            )
        }.toList()
    }

    // ------------------------------------------------------------------
    // 4. Device rename / delete (candidate endpoints)
    // ------------------------------------------------------------------

    suspend fun renameDevice(mac: String, newName: String): Unit = hiLinkClient.withOperationLock { host ->
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><MacAddress>${escape(mac.uppercase(Locale.US))}</MacAddress><HostName>${escape(newName.trim().take(32))}</HostName></request>"""
        postOrThrow(
            host,
            "إعادة تسمية الجهاز",
            listOf("/api/lan/HostInfo", "/api/system/HostInfo", "/api/dhcp/host-name"),
            xml
        )
    }

    suspend fun deleteOfflineDevice(mac: String): Unit = hiLinkClient.withOperationLock { host ->
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><MacAddress>${escape(mac.uppercase(Locale.US))}</MacAddress></request>"""
        postOrThrow(
            host,
            "حذف الجهاز من القائمة",
            listOf("/api/lan/delete-host", "/api/system/delete-host"),
            xml
        )
    }

    // ------------------------------------------------------------------
    // 5. Wi-Fi (basic, 4 SSIDs, guest, WPS, advanced)
    // ------------------------------------------------------------------

    suspend fun fetchWifiSettings(): WifiSettingsState = hiLinkClient.withOperationLock { host ->
        val (multiHit, multiOutcomes) = getFirstWorking(host, listOf("/api/wlan/multi-basic-settings"))
        val basicHit = getFirstWorking(host, listOf("/api/wlan/basic-settings")).first
        val secHit = getFirstWorking(host, listOf("/api/wlan/security-settings", "/api/wlan/multi-security-settings")).first
        val advHit = getFirstWorking(host, listOf("/api/wlan/multi-security-settings-ex", "/api/wlan/basic-settings")).first

        val rawMulti = multiHit?.body.orEmpty()
        val ssids = if (rawMulti.isNotBlank()) {
            parseWifiSsids(rawMulti)
        } else if (basicHit != null) {
            listOf(
                WifiSsidConfig(
                    index = "0",
                    ssid = extractTag(basicHit.body, "WifiSsid").orEmpty(),
                    password = extractTag(secHit?.body.orEmpty(), "WifiWpapsk").orEmpty(),
                    enabled = extractTag(basicHit.body, "WifiEnable") == "1",
                    securityMode = extractTag(secHit?.body.orEmpty(), "WifiAuthmode") ?: "WPA2-PSK",
                    isGuest = false,
                    rawBlock = basicHit.body
                )
            )
        } else {
            emptyList()
        }

        if (ssids.isEmpty() && basicHit == null) {
            throw featureError("إعدادات الواي فاي", multiOutcomes)
        }

        val wifiEnabled = ssids.firstOrNull()?.enabled ?: parseBoolTag(basicHit?.body.orEmpty(), "WifiEnable")
        val guestEnabled = ssids.firstOrNull { it.isGuest }?.enabled
        WifiSettingsState(
            ssids = ssids,
            wifiEnabled = wifiEnabled,
            guestEnabled = guestEnabled,
            channel = extractTag(basicHit?.body.orEmpty(), "WifiChannel"),
            bandwidth = extractTag(basicHit?.body.orEmpty(), "WifiBandWidth", "WifiBandwidth"),
            wifiMode = extractTag(basicHit?.body.orEmpty(), "WifiMode"),
            pmfEnabled = parseBoolTag(advHit?.body.orEmpty(), "pmf", "WifiPmf", "PmfEnable"),
            nightModeEnabled = parseBoolTag(basicHit?.body.orEmpty(), "NightMode", "WifiNightMode"),
            rawBasicXml = rawMulti.ifBlank { basicHit?.body.orEmpty() },
            rawSecurityXml = secHit?.body.orEmpty(),
            endpointUsed = multiHit?.endpoint ?: basicHit?.endpoint.orEmpty()
        )
    }

    suspend fun toggleWifiEnabled(enabled: Boolean): Unit = hiLinkClient.withOperationLock { host ->
        val (hit, outcomes) = getFirstWorking(host, listOf("/api/wlan/basic-settings"))
        val xml = if (hit != null) {
            replaceTagValue(normalizeToRequest(hit.body), "WifiEnable", if (enabled) "1" else "0")
        } else {
            """<?xml version="1.0" encoding="UTF-8"?><request><WifiEnable>${if (enabled) 1 else 0}</WifiEnable></request>"""
        }
        val postOutcomes = outcomes.toMutableList()
        val (code, body) = hiLinkClient.authenticatedPostXml(host, "/api/wlan/basic-settings", xml)
        val err = HiLinkXmlParser.parseErrorCode(body)
        if (err != null || code !in 200..299) {
            postOutcomes.add(ProbeOutcome("/api/wlan/basic-settings", code, err, body))
            throw featureError("تشغيل/إيقاف الواي فاي", postOutcomes)
        }
    }

    suspend fun updateSsidCredentials(
        current: WifiSettingsState,
        ssidIndex: String,
        newSsid: String,
        newPassword: String,
        enabled: Boolean
    ): Unit = hiLinkClient.withOperationLock { host ->
        val targetXml = if (current.rawBasicXml.contains("<Ssid", ignoreCase = true)) {
            patchSsidBlock(
                xml = normalizeToRequest(current.rawBasicXml),
                ssidIndex = ssidIndex,
                updates = buildMap {
                    if (newSsid.isNotBlank()) put("WifiSsid", newSsid.trim())
                    if (newPassword.length >= 8) put("WifiWpapsk", newPassword)
                    put("WifiEnable", if (enabled) "1" else "0")
                }
            )
        } else {
            replaceTagValue(
                replaceTagValue(normalizeToRequest(current.rawBasicXml), "WifiSsid", newSsid.trim()),
                "WifiEnable",
                if (enabled) "1" else "0"
            )
        }
        val ep = if (current.rawBasicXml.contains("<Ssids", ignoreCase = true)) {
            "/api/wlan/multi-basic-settings"
        } else {
            "/api/wlan/basic-settings"
        }
        postOrThrow(host, "تعديل شبكة الواي فاي", listOf(ep), targetXml)
    }

    suspend fun toggleGuestWifi(current: WifiSettingsState, enabled: Boolean): Unit =
        hiLinkClient.withOperationLock { host ->
            val guest = current.ssids.firstOrNull { it.isGuest }
                ?: current.ssids.firstOrNull { it.index == "1" || it.index == "2" }
                ?: throw RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = "لم يتم العثور على شبكة ضيف في إعدادات الراوتر."
                )
            val xml = patchSsidBlock(
                xml = normalizeToRequest(current.rawBasicXml),
                ssidIndex = guest.index,
                updates = mapOf("WifiEnable" to if (enabled) "1" else "0")
            )
            postOrThrow(
                host,
                "تشغيل/إيقاف شبكة الضيف",
                listOf("/api/wlan/multi-basic-settings", "/api/wlan/handover-setting"),
                xml
            )
        }

    suspend fun triggerWpsPbc(): Unit = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host,
            "WPS PBC",
            listOf("/api/wlan/wps-pbc", "/api/wlan/wps"),
            """<?xml version="1.0" encoding="UTF-8"?><request><WPSMode>0</WPSMode></request>"""
        )
    }

    suspend fun updateWifiAdvanced(channel: String, bandwidth: String, mode: String): Unit =
        hiLinkClient.withOperationLock { host ->
            val hit = getFirstWorking(host, listOf("/api/wlan/basic-settings")).first
            var xml = hit?.body?.let { normalizeToRequest(it) }
                ?: """<?xml version="1.0" encoding="UTF-8"?><request><WifiChannel></WifiChannel><WifiBandWidth></WifiBandWidth><WifiMode></WifiMode></request>"""
            xml = replaceTagValue(xml, "WifiChannel", channel)
            xml = replaceTagValue(xml, "WifiBandWidth", bandwidth)
            xml = replaceTagValue(xml, "WifiMode", mode)
            postOrThrow(host, "إعدادات الواي فاي المتقدمة", listOf("/api/wlan/basic-settings"), xml)
        }

    private fun parseWifiSsids(xml: String): List<WifiSsidConfig> {
        val ssidRegex = Regex("""<\s*Ssid\b[^>]*>([\s\S]*?)<\s*/\s*Ssid\s*>""", RegexOption.IGNORE_CASE)
        return ssidRegex.findAll(xml).mapIndexed { i, m ->
            val b = m.groupValues[1]
            val idx = extractTag(b, "Index") ?: i.toString()
            val ssid = extractTag(b, "WifiSsid").orEmpty()
            val isGuest = ssid.contains("guest", ignoreCase = true) ||
                extractTag(b, "WifiGuest", "IsGuest") == "1" ||
                idx == "2" || idx == "3"
            WifiSsidConfig(
                index = idx,
                ssid = ssid,
                password = extractTag(b, "WifiWpapsk").orEmpty(),
                enabled = extractTag(b, "WifiEnable") == "1",
                securityMode = extractTag(b, "WifiAuthmode") ?: "WPA2-PSK",
                isGuest = isGuest,
                hideBroadcast = extractTag(b, "WifiBroadcast") == "1",
                rawBlock = b
            )
        }.toList()
    }

    // ------------------------------------------------------------------
    // 6. Network (mobileconnect, mobilesearch, ethernetsettings)
    // ------------------------------------------------------------------

    suspend fun fetchNetworkSettings(): NetworkSettingsState = hiLinkClient.withOperationLock { host ->
        val dataHit = getFirstWorking(host, listOf("/api/dialup/mobile-dataswitch")).first
        val modeHit = getFirstWorking(host, listOf("/api/net/net-mode")).first
        val apnHit = getFirstWorking(host, listOf("/api/dialup/profiles", "/api/dialup/connection")).first
        val ethHit = getFirstWorking(host, listOf("/api/cradle/status-info", "/api/ethernet/status")).first

        val modeXml = modeHit?.body.orEmpty()
        NetworkSettingsState(
            mobileDataEnabled = parseBoolTag(dataHit?.body.orEmpty(), "dataswitch"),
            networkMode = extractTag(modeXml, "NetworkMode") ?: "00",
            networkBandRaw = extractTag(modeXml, "NetworkBand") ?: "3FFFFFFF",
            lteBandRaw = extractTag(modeXml, "LTEBand") ?: "7FFFFFFFFFFFFFFF",
            apnName = extractTag(apnHit?.body.orEmpty(), "ApnName", "Name"),
            ethernetStatus = extractTag(ethHit?.body.orEmpty(), "connectstatus", "Status"),
            rawMobileXml = dataHit?.body.orEmpty(),
            rawNetModeXml = modeXml
        )
    }

    suspend fun setMobileDataEnabled(enabled: Boolean): Unit = hiLinkClient.withOperationLock { host ->
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><dataswitch>${if (enabled) 1 else 0}</dataswitch></request>"""
        postOrThrow(host, "بيانات الجوال", listOf("/api/dialup/mobile-dataswitch"), xml)
    }

    suspend fun setNetworkMode(current: NetworkSettingsState, modeCode: String): Unit =
        hiLinkClient.withOperationLock { host ->
            val xml = if (current.rawNetModeXml.isNotBlank()) {
                replaceTagValue(normalizeToRequest(current.rawNetModeXml), "NetworkMode", modeCode)
            } else {
                """<?xml version="1.0" encoding="UTF-8"?><request><NetworkMode>$modeCode</NetworkMode><NetworkBand>${current.networkBandRaw}</NetworkBand><LTEBand>${current.lteBandRaw}</LTEBand></request>"""
            }
            postOrThrow(host, "وضع الشبكة المفضل", listOf("/api/net/net-mode"), xml)
        }

    // ------------------------------------------------------------------
    // 7. Security (firewall, upnp, nat, sip, dmz, filters, vpn, bridge)
    // ------------------------------------------------------------------

    suspend fun fetchSecuritySettings(): SecuritySettingsState = hiLinkClient.withOperationLock { host ->
        val fw = getFirstWorking(host, listOf("/api/security/firewall-switch")).first
        val upnp = getFirstWorking(host, listOf("/api/security/upnp")).first
        val nat = getFirstWorking(host, listOf("/api/security/nat")).first
        val sip = getFirstWorking(host, listOf("/api/security/sip")).first
        val dmz = getFirstWorking(host, listOf("/api/security/dmz")).first
        val ipf = getFirstWorking(host, listOf("/api/security/lan-ip-filter")).first
        val urlf = getFirstWorking(host, listOf("/api/security/url-filter")).first
        val vs = getFirstWorking(host, listOf("/api/security/virtual-servers")).first
        val sa = getFirstWorking(host, listOf("/api/security/special-applications")).first
        val vpn = getFirstWorking(host, listOf("/api/vpn/settings", "/api/vpn/status")).first
        val br = getFirstWorking(host, listOf("/api/security/bridgemode", "/api/cradle/basic-info")).first

        SecuritySettingsState(
            firewallEnabled = parseBoolTag(fw?.body.orEmpty(), "FirewallMainSwitch"),
            upnpEnabled = parseBoolTag(upnp?.body.orEmpty(), "UpnpStatus"),
            natType = extractTag(nat?.body.orEmpty(), "NATType"),
            sipAlgEnabled = parseBoolTag(sip?.body.orEmpty(), "SipStatus"),
            dmzEnabled = parseBoolTag(dmz?.body.orEmpty(), "DmzStatus"),
            dmzIp = extractTag(dmz?.body.orEmpty(), "DmzIPAddress").orEmpty(),
            vpnSummary = vpn?.body?.let { extractTag(it, "VpnStatus", "Enable", "Server") } ?: "غير متاح",
            bridgeModeEnabled = parseBoolTag(br?.body.orEmpty(), "bridgemode", "BridgeMode"),
            lanIpFilters = ipf?.body?.let { parseSimpleTagValues(it, setOf("LanIPFilterLanStartAddress", "SrcIP")) }.orEmpty(),
            urlFilters = urlf?.body?.let { parseSimpleTagValues(it, setOf("url", "Url", "value")) }.orEmpty(),
            virtualServers = vs?.body?.let { parseSimpleTagValues(it, setOf("VirtualServerIPName", "Name")) }.orEmpty(),
            specialApps = sa?.body?.let { parseSimpleTagValues(it, setOf("SpecialApplicationName", "Name")) }.orEmpty(),
            rawFirewallXml = fw?.body.orEmpty(),
            rawDmzXml = dmz?.body.orEmpty(),
            rawSipXml = sip?.body.orEmpty(),
            rawUpnpXml = upnp?.body.orEmpty(),
            rawNatXml = nat?.body.orEmpty()
        )
    }

    suspend fun toggleFirewall(current: SecuritySettingsState, enabled: Boolean) =
        hiLinkClient.withOperationLock { host ->
            val xml = if (current.rawFirewallXml.isNotBlank()) {
                replaceTagValue(normalizeToRequest(current.rawFirewallXml), "FirewallMainSwitch", if (enabled) "1" else "0")
            } else {
                """<?xml version="1.0" encoding="UTF-8"?><request><FirewallMainSwitch>${if (enabled) 1 else 0}</FirewallMainSwitch></request>"""
            }
            postOrThrow(host, "جدار الحماية", listOf("/api/security/firewall-switch"), xml)
        }

    suspend fun toggleUpnp(enabled: Boolean) = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host,
            "UPnP",
            listOf("/api/security/upnp"),
            """<?xml version="1.0" encoding="UTF-8"?><request><UpnpStatus>${if (enabled) 1 else 0}</UpnpStatus></request>"""
        )
    }

    suspend fun toggleSipAlg(enabled: Boolean) = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host,
            "SIP ALG",
            listOf("/api/security/sip"),
            """<?xml version="1.0" encoding="UTF-8"?><request><SipStatus>${if (enabled) 1 else 0}</SipStatus></request>"""
        )
    }

    suspend fun setDmz(enabled: Boolean, ip: String) = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host,
            "DMZ",
            listOf("/api/security/dmz"),
            """<?xml version="1.0" encoding="UTF-8"?><request><DmzStatus>${if (enabled) 1 else 0}</DmzStatus><DmzIPAddress>${escape(ip.trim())}</DmzIPAddress></request>"""
        )
    }

    suspend fun addUrlFilter(url: String) = hiLinkClient.withOperationLock { host ->
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><UrlFilterStatus>1</UrlFilterStatus><UrlFilter><url>${escape(url.trim())}</url></UrlFilter></request>"""
        postOrThrow(host, "حظر موقع", listOf("/api/security/url-filter"), xml)
    }

    // ------------------------------------------------------------------
    // 8. DHCP & EasyMesh
    // ------------------------------------------------------------------

    suspend fun fetchDhcpAndMesh(): DhcpSettingsState = hiLinkClient.withOperationLock { host ->
        val dhcpHit = getFirstWorking(host, listOf("/api/dhcp/settings")).first
        val staticHit = getFirstWorking(host, listOf("/api/dhcp/static-addr-info")).first
        val meshHit = getFirstWorking(host, listOf("/api/wlan/mesh-settings", "/api/mesh/status", "/api/mesh/topology")).first

        val dhcpXml = dhcpHit?.body.orEmpty()
        val staticLeases = staticHit?.body?.let { body ->
            Regex("""<\s*Host\b[^>]*>([\s\S]*?)<\s*/\s*Host\s*>""", RegexOption.IGNORE_CASE)
                .findAll(body)
                .mapNotNull { m ->
                    val mac = extractTag(m.groupValues[1], "HostHw", "MacAddress") ?: return@mapNotNull null
                    val ip = extractTag(m.groupValues[1], "HostIp", "IpAddress") ?: return@mapNotNull null
                    mac.uppercase(Locale.US) to ip
                }.toList()
        }.orEmpty()

        val meshNodes = meshHit?.body?.let { parseSimpleTagValues(it, setOf("DeviceName", "hostname", "MacAddress")) }.orEmpty()
        DhcpSettingsState(
            dhcpEnabled = parseBoolTag(dhcpXml, "DhcpStatus"),
            ipAddress = extractTag(dhcpXml, "DhcpIPAddress").orEmpty(),
            startIp = extractTag(dhcpXml, "DhcpStartIPAddress").orEmpty(),
            endIp = extractTag(dhcpXml, "DhcpEndIPAddress").orEmpty(),
            leaseTimeSeconds = extractTag(dhcpXml, "DhcpLeaseTime") ?: "86400",
            staticLeases = staticLeases,
            meshEnabled = parseBoolTag(meshHit?.body.orEmpty(), "enable", "MeshEnable"),
            meshNodes = meshNodes,
            rawDhcpXml = dhcpXml
        )
    }

    suspend fun updateDhcpLease(current: DhcpSettingsState, leaseSeconds: String) =
        hiLinkClient.withOperationLock { host ->
            val xml = if (current.rawDhcpXml.isNotBlank()) {
                replaceTagValue(normalizeToRequest(current.rawDhcpXml), "DhcpLeaseTime", leaseSeconds)
            } else {
                """<?xml version="1.0" encoding="UTF-8"?><request><DhcpLeaseTime>$leaseSeconds</DhcpLeaseTime></request>"""
            }
            postOrThrow(host, "تعديل مدة إيجار DHCP", listOf("/api/dhcp/settings"), xml)
        }

    suspend fun pinStaticIp(mac: String, ip: String) = hiLinkClient.withOperationLock { host ->
        val xml = """<?xml version="1.0" encoding="UTF-8"?><request><Hosts><Host><HostHw>${escape(mac.uppercase(Locale.US))}</HostHw><HostIp>${escape(ip.trim())}</HostIp></Host></Hosts></request>"""
        postOrThrow(host, "تثبيت عنوان IP", listOf("/api/dhcp/static-addr-info"), xml)
    }

    // ------------------------------------------------------------------
    // 9. System (info masking secrets, SNTP, ping, update, reboot sched, password, PIN, restore)
    // ------------------------------------------------------------------

    suspend fun fetchSystemInfo(): SystemInfoState = hiLinkClient.withOperationLock { host ->
        val infoHit = getFirstWorking(host, listOf("/api/device/information")).first
        val sigHit = getFirstWorking(host, listOf("/api/device/signal")).first
        val sntpHit = getFirstWorking(host, listOf("/api/sntp/settings")).first
        val updHit = getFirstWorking(host, listOf("/api/online-update/configuration", "/api/online-update/status")).first
        val pinHit = getFirstWorking(host, listOf("/api/pin/status")).first
        val schedHit = getFirstWorking(host, listOf("/api/device/reboot-schedule", "/api/timer/reboot")).first

        val secretKeyRegex = Regex("""(password|pwd|token|secret|key|imei|imsi|iccid|serial|msisdn|pin|puk)""", RegexOption.IGNORE_CASE)
        val fields = mutableListOf<Pair<String, String>>()
        infoHit?.body?.let { body ->
            HiLinkXmlParser.parseFlatMap(body).forEach { (k, v) ->
                if (v.isNotBlank()) {
                    val safe = if (secretKeyRegex.containsMatchIn(k)) "••••••" else v
                    fields.add(k to safe)
                }
            }
        }
        sigHit?.body?.let { body ->
            HiLinkXmlParser.parseFlatMap(body).forEach { (k, v) ->
                if (v.isNotBlank() && listOf("rsrp", "rsrq", "sinr", "rssi", "band", "cell_id", "pci").any { k.equals(it, true) }) {
                    fields.add(k.uppercase(Locale.US) to v)
                }
            }
        }

        SystemInfoState(
            fields = fields,
            sntpEnabled = parseBoolTag(sntpHit?.body.orEmpty(), "enable", "SntpSwitch"),
            sntpServer = extractTag(sntpHit?.body.orEmpty(), "server", "SntpServer").orEmpty(),
            autoUpgradeEnabled = parseBoolTag(updHit?.body.orEmpty(), "auto_update_enable"),
            updateStatus = extractTag(updHit?.body.orEmpty(), "CurrentComponentStatus", "Status"),
            scheduledRebootSummary = schedHit?.body?.let { extractTag(it, "time", "RebootTime") } ?: "غير متاح",
            simPinStatus = extractTag(pinHit?.body.orEmpty(), "SimState", "PinOptState")
        )
    }

    suspend fun runPingDiagnostic(targetHost: String = "192.168.1.1"): String =
        hiLinkClient.withOperationLock { host ->
            val xml = """<?xml version="1.0" encoding="UTF-8"?><request><Host>${escape(targetHost.trim())}</Host><Count>2</Count></request>"""
            val ep = postOrThrow(
                host,
                "فحص Ping",
                listOf("/api/diagnosis/diagnose_ping", "/api/diagnosis/ping"),
                xml
            )
            val res = getFirstWorking(host, listOf(ep, "/api/diagnosis/diagnose_ping")).first
            res?.body?.let { extractTag(it, "PingResult", "Result", "status") } ?: "تم إرسال فحص Ping إلى $targetHost."
        }

    suspend fun checkRouterUpdate(): String = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host,
            "فحص تحديث الراوتر",
            listOf("/api/online-update/check-new-version"),
            """<?xml version="1.0" encoding="UTF-8"?><request><check>1</check></request>"""
        )
        val res = getFirstWorking(host, listOf("/api/online-update/status")).first
        res?.body?.let { extractTag(it, "CurrentComponentStatus", "Status") } ?: "تم بدء فحص التحديث."
    }

    suspend fun changeAdminPassword(oldPass: String, newPass: String): Unit =
        hiLinkClient.withOperationLock { host ->
            val xml = """<?xml version="1.0" encoding="UTF-8"?><request><Username>admin</Username><CurrentPassword>${escape(oldPass)}</CurrentPassword><NewPassword>${escape(newPass)}</NewPassword></request>"""
            postOrThrow(host, "تغيير كلمة مرور الأدمن", listOf("/api/user/password", "/api/user/modify-password"), xml)
        }

    suspend fun changeSimPin(currentPin: String, newPin: String): Unit =
        hiLinkClient.withOperationLock { host ->
            val xml = """<?xml version="1.0" encoding="UTF-8"?><request><OperateType>3</OperateType><CurrentPin>${escape(currentPin)}</CurrentPin><NewPin>${escape(newPin)}</NewPin><PukCode></PukCode></request>"""
            postOrThrow(host, "تغيير PIN الشريحة", listOf("/api/pin/operate"), xml)
        }

    suspend fun restoreFactoryDefaults(): Unit = hiLinkClient.withOperationLock { host ->
        postOrThrow(
            host,
            "استعادة ضبط المصنع",
            listOf("/api/device/control"),
            """<?xml version="1.0" encoding="UTF-8"?><request><Control>2</Control></request>"""
        )
    }

    suspend fun setRouterScheduledReboot(hour: Int, minute: Int, enabled: Boolean): Unit =
        hiLinkClient.withOperationLock { host ->
            val time = String.format(Locale.US, "%02d:%02d", hour, minute)
            val xml = """<?xml version="1.0" encoding="UTF-8"?><request><enable>${if (enabled) 1 else 0}</enable><time>$time</time></request>"""
            postOrThrow(
                host,
                "إعادة التشغيل المجدولة من الراوتر",
                listOf("/api/device/reboot-schedule", "/api/timer/reboot"),
                xml
            )
        }

    // ------------------------------------------------------------------
    // 10. 45-Endpoint Read-Only Diagnostic Scanner (tag names only, zero values!)
    // ------------------------------------------------------------------

    suspend fun runDiagnosticScan(): List<DiagnosticProbeResult> = hiLinkClient.withOperationLock { host ->
        DIAGNOSTIC_ENDPOINTS.map { ep ->
            try {
                val (code, body) = hiLinkClient.rawGetWithFreshToken(host, ep)
                val err = HiLinkXmlParser.parseErrorCode(body)
                val tags = extractTagNamesOnly(body)
                DiagnosticProbeResult(
                    endpoint = ep,
                    httpCode = code,
                    errorCode = err,
                    byteSize = body.toByteArray(Charsets.UTF_8).size,
                    tagNames = tags
                )
            } catch (e: RouterException) {
                DiagnosticProbeResult(
                    endpoint = ep,
                    httpCode = null,
                    errorCode = e.errorCode,
                    byteSize = 0,
                    tagNames = emptyList(),
                    note = e.javaClass.simpleName
                )
            } catch (e: Exception) {
                DiagnosticProbeResult(
                    endpoint = ep,
                    httpCode = null,
                    errorCode = null,
                    byteSize = 0,
                    tagNames = emptyList(),
                    note = e.javaClass.simpleName
                )
            }
        }
    }

    private fun extractTagNamesOnly(xml: String): List<String> {
        if (xml.isBlank()) return emptyList()
        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
            val parser = factory.newPullParser().apply { setInput(StringReader(xml)) }
            val tags = LinkedHashSet<String>()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT && tags.size < 40) {
                if (event == XmlPullParser.START_TAG) {
                    val name = parser.name?.trim().orEmpty()
                    if (name.isNotEmpty() && !name.equals("response", true) && !name.equals("error", true)) {
                        tags.add(name)
                    }
                }
                event = parser.next()
            }
            tags.toList()
        }.getOrDefault(emptyList())
    }

    // ------------------------------------------------------------------
    // XML Helpers
    // ------------------------------------------------------------------

    private fun normalizeToRequest(xml: String): String {
        val stripped = xml.replace(Regex("""^\s*<\?xml[^>]*\?>\s*""", RegexOption.IGNORE_CASE), "").trim()
        val open = Regex("""<\s*response(\b[^>]*)>""", RegexOption.IGNORE_CASE).find(stripped)?.let { m ->
            stripped.replaceRange(m.range, "<request${m.groupValues[1]}>")
        } ?: stripped
        return Regex("""<\s*/\s*response\s*>""", RegexOption.IGNORE_CASE).findAll(open).lastOrNull()?.let { m ->
            open.replaceRange(m.range, "</request>")
        } ?: open
    }

    private fun replaceTagValue(xml: String, tag: String, value: String): String {
        val paired = Regex("""(<\s*${Regex.escape(tag)}\s*>)([\s\S]*?)(<\s*/\s*${Regex.escape(tag)}\s*>)""", RegexOption.IGNORE_CASE)
        paired.find(xml)?.let { m ->
            return xml.replaceRange(m.range, "${m.groupValues[1]}${escape(value)}${m.groupValues[3]}")
        }
        val self = Regex("""<\s*${Regex.escape(tag)}\s*/>""", RegexOption.IGNORE_CASE)
        self.find(xml)?.let { m ->
            return xml.replaceRange(m.range, "<$tag>${escape(value)}</$tag>")
        }
        val closeReq = Regex("""<\s*/\s*request\s*>""", RegexOption.IGNORE_CASE).findAll(xml).lastOrNull()
        return if (closeReq != null) {
            xml.replaceRange(closeReq.range, "<$tag>${escape(value)}</$tag></request>")
        } else {
            xml
        }
    }

    private fun patchSsidBlock(xml: String, ssidIndex: String, updates: Map<String, String>): String {
        val ssidRegex = Regex("""(<\s*Ssid\b[^>]*>)([\s\S]*?)(<\s*/\s*Ssid\s*>)""", RegexOption.IGNORE_CASE)
        val idxRegex = Regex("""<\s*Index\s*>([\s\S]*?)<\s*/\s*Index\s*>""", RegexOption.IGNORE_CASE)
        val sb = StringBuilder(xml.length + 128)
        var cursor = 0
        var matched = false
        for (m in ssidRegex.findAll(xml)) {
            sb.append(xml, cursor, m.range.first)
            val idx = idxRegex.find(m.groupValues[2])?.groupValues?.get(1)?.trim()
            if (!matched && idx == ssidIndex) {
                matched = true
                var inner = m.groupValues[2]
                updates.forEach { (k, v) ->
                    inner = replaceTagValue(inner, k, v)
                }
                sb.append(m.groupValues[1]).append(inner).append(m.groupValues[3])
            } else {
                sb.append(m.value)
            }
            cursor = m.range.last + 1
        }
        sb.append(xml, cursor, xml.length)
        return sb.toString()
    }

    private fun extractTag(xml: String, vararg names: String): String? {
        for (n in names) {
            val m = Regex("""<\s*${Regex.escape(n)}\s*>([\s\S]*?)<\s*/\s*${Regex.escape(n)}\s*>""", RegexOption.IGNORE_CASE).find(xml)
            if (m != null) return m.groupValues[1].trim()
        }
        return null
    }

    private fun parseBoolTag(xml: String, vararg names: String): Boolean? {
        val v = extractTag(xml, *names) ?: return null
        return v == "1" || v.equals("true", true)
    }

    private fun parseSimpleTagValues(xml: String, targetNames: Set<String>): List<String> {
        val out = mutableListOf<String>()
        runCatching {
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }.newPullParser()
            parser.setInput(StringReader(xml))
            var currentTag = ""
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> currentTag = parser.name.orEmpty()
                    XmlPullParser.TEXT -> {
                        if (targetNames.any { it.equals(currentTag, true) }) {
                            val txt = parser.text?.trim().orEmpty()
                            if (txt.isNotEmpty()) out.add(txt)
                        }
                    }
                    XmlPullParser.END_TAG -> currentTag = ""
                }
                event = parser.next()
            }
        }
        return out.distinct()
    }

    private fun escape(value: String): String = HiLinkXmlParser.escapeXml(value)

    companion object {
        val PARENTAL_ENDPOINTS = listOf(
            "/api/wlan/children-protect",
            "/api/security/children-protect",
            "/api/security/parental-control",
            "/api/wlan/parental-control",
            "/api/security/time-rule",
            "/api/wlan/time-rule"
        )

        val DIAGNOSTIC_ENDPOINTS = listOf(
            "/api/monitoring/status",
            "/api/monitoring/converged-status",
            "/api/monitoring/traffic-statistics",
            "/api/monitoring/month-statistics",
            "/api/monitoring/check-notifications",
            "/api/device/information",
            "/api/device/basic_information",
            "/api/device/signal",
            "/api/device/reboot-schedule",
            "/api/timer/reboot",
            "/api/net/current-plmn",
            "/api/net/net-mode",
            "/api/net/net-mode-list",
            "/api/dialup/mobile-dataswitch",
            "/api/dialup/connection",
            "/api/dialup/profiles",
            "/api/lan/HostInfo",
            "/api/system/HostInfo",
            "/api/dhcp/dhcp_host_info",
            "/api/dhcp/settings",
            "/api/dhcp/static-addr-info",
            "/api/wlan/basic-settings",
            "/api/wlan/multi-basic-settings",
            "/api/wlan/security-settings",
            "/api/wlan/multi-security-settings",
            "/api/wlan/multi-security-settings-ex",
            "/api/wlan/multi-macfilter-settings",
            "/api/wlan/multi-macfilter-settings-ex",
            "/api/wlan/handover-setting",
            "/api/wlan/wps",
            "/api/wlan/wps-pbc",
            "/api/wlan/children-protect",
            "/api/security/children-protect",
            "/api/security/parental-control",
            "/api/security/firewall-switch",
            "/api/security/dmz",
            "/api/security/upnp",
            "/api/security/nat",
            "/api/security/sip",
            "/api/security/lan-ip-filter",
            "/api/security/url-filter",
            "/api/security/virtual-servers",
            "/api/security/special-applications",
            "/api/security/bridgemode",
            "/api/sms/sms-count",
            "/api/sntp/settings",
            "/api/pin/status",
            "/api/online-update/status",
            "/api/vpn/settings",
            "/api/cradle/status-info",
            "/api/wlan/mesh-settings"
        )
    }
}
