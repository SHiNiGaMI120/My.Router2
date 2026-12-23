package com.example.data.network

import com.example.data.model.RouterErrorType
import com.example.data.model.RouterException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Advanced HiLink settings layer.
 *
 * Honesty rules:
 * - Known endpoints (documented in huawei-lte-api / public HiLink references)
 *   are tried first; reasonable candidates after them.
 * - Writes use read-modify-write on the router's own XML whenever possible,
 *   preserving unknown fields instead of inventing a schema.
 * - Every failure surfaces the tried endpoints and the router error code.
 *   Nothing here reports success unless the router answered OK.
 */
class AdvancedRouterApi(private val client: HiLinkClient) {

    // ---------- XML helpers ----------

    fun esc(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun unesc(value: String): String = value
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    fun tag(xml: String, name: String): String? =
        Regex("<$name>(.*?)</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)?.groupValues?.get(1)?.trim()?.let { unesc(it) }

    fun firstTag(xml: String, names: List<String>): String? =
        names.firstNotNullOfOrNull { tag(xml, it) }

    /** Replace first occurrence of <name>..</name>; returns null if tag absent. */
    fun setTag(xml: String, name: String, value: String): String? {
        val regex = Regex("<$name>.*?</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        if (!regex.containsMatchIn(xml)) return null
        return regex.replaceFirst(xml, "<$name>${esc(value)}</$name>")
    }

    fun setFirstTag(xml: String, names: List<String>, value: String): String? {
        for (name in names) setTag(xml, name, value)?.let { return it }
        return null
    }

    fun blocks(xml: String, name: String): List<String> =
        Regex("<$name>.*?</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(xml).map { it.value }.toList()

    fun toRequest(xml: String): String = xml
        .replace(Regex("<response>", RegexOption.IGNORE_CASE), "<request>")
        .replace(Regex("</response>", RegexOption.IGNORE_CASE), "</request>")

    /** Human summary of flat tags, hiding secret-looking values. */
    fun summarize(xml: String, hideSecrets: Boolean = true): String {
        val pairs = Regex("<([A-Za-z0-9_]+)>([^<]{0,120})</\\1>")
            .findAll(xml)
            .map { it.groupValues[1] to unesc(it.groupValues[2].trim()) }
            .filter { it.second.isNotBlank() }
            .distinct()
            .take(40)
            .map { (k, v) ->
                val secret = hideSecrets && listOf("pass", "psk", "key", "pin", "token", "imei", "serial", "imsi", "iccid")
                    .any { k.lowercase().contains(it) }
                "$k: ${if (secret) "••••" else v}"
            }
        val pairList = pairs.toList()
        return if (pairList.isEmpty()) "الراوتر رد من غير قيم قابلة للعرض." else pairList.joinToString("\n")
    }

    // ---------- transport with candidates ----------

    suspend fun tryGet(paths: List<String>, label: String): Pair<String, String> {
        val failures = mutableListOf<String>()
        for (path in paths) {
            try {
                return path to client.advancedGet(path)
            } catch (e: RouterException) {
                if (e.type == RouterErrorType.SESSION_EXPIRED && e.reloginFailed) throw e
                failures.add("$path (${e.errorCode ?: e.message})")
            }
        }
        throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "$label غير متاح من مسارات معروفة على جهازك. اتجرب: ${failures.joinToString("؛ ")}. شغّل الفحص التشخيصي وابعت التقرير."
        )
    }

    /** Read-modify-write preserving the router's own schema. */
    suspend fun readModify(
        paths: List<String>,
        label: String,
        transform: (String) -> String?
    ): String {
        val (path, xml) = tryGet(paths, label)
        val updated = transform(xml) ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "$label: بنية رد الراوتر ($path) مفيهاش الحقول المتوقعة، فما اتبعتش أي تعديل. شغّل الفحص التشخيصي."
        )
        client.advancedPost(path, toRequest(updated))
        return "تم تنفيذ $label وتأكد من رد الراوتر ($path)."
    }

    suspend fun toggle(
        paths: List<String>,
        label: String,
        tagNames: List<String>,
        enabled: Boolean
    ): String = readModify(paths, label) { xml ->
        setFirstTag(xml, tagNames, if (enabled) "1" else "0")
    }

    suspend fun readSummary(paths: List<String>, label: String): String {
        val (path, xml) = tryGet(paths, label)
        return "$label ($path):\n${summarize(xml)}"
    }

    // ---------- 1) Parental / family control ----------

    val parentalPaths = listOf(
        "/api/security/children-protect",
        "/api/security/child-protection",
        "/api/security/parental-control",
        "/api/security/childrenprotect",
        "/api/security/child-protect",
        "/api/tools/children-protect",
        "/api/lan/children-protect",
        "/api/security/time-control"
    )

    private val ruleBlockNames = listOf(
        "ChildrenProtect", "ChildProtect", "ParentalControl", "Rule", "Item",
        "TimeControl", "Protect", "Device", "Host"
    )

    private fun findRuleBlocks(xml: String): Pair<String, List<String>>? {
        for (name in ruleBlockNames) {
            val found = blocks(xml, name).filter {
                it.contains("mac", ignoreCase = true) || it.contains("time", ignoreCase = true)
            }
            if (found.isNotEmpty()) return name to found
        }
        return null
    }

    data class ParentalRule(
        val index: Int,
        val deviceName: String,
        val mac: String,
        val start: String,
        val end: String,
        val days: String,
        val enabled: Boolean
    )

    /** Structured parental rules for the UI (auto-loaded, no manual input). */
    suspend fun fetchParentalRules(): List<ParentalRule> {
        val (path, xml) = tryGet(parentalPaths, "التحكم الأسري")
        val rules = findRuleBlocks(xml) ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "التحكم الأسري: الراوتر رد من $path بس من غير قواعد مفهومة. شغّل الفحص التشخيصي من آخر الشاشة (قسم صيانة) وابعت التقرير."
        )
        return rules.second.mapIndexed { i, block ->
            ParentalRule(
                index = i,
                deviceName = firstTag(block, listOf("HostName", "DeviceName", "Name", "hostname")) ?: "جهاز ${i + 1}",
                mac = firstTag(block, listOf("MacAddress", "MACAddress", "Mac", "macaddress", "mac")) ?: "",
                start = firstTag(block, listOf("StartTime", "BeginTime", "starttime")) ?: "",
                end = firstTag(block, listOf("EndTime", "endtime")) ?: "",
                days = firstTag(block, listOf("Repeat", "Days", "Week", "repeat")) ?: "",
                enabled = firstTag(block, listOf("Enable", "Status", "enable", "status")) == "1"
            )
        }
    }

    suspend fun fetchParental(): String {
        val (path, xml) = tryGet(parentalPaths, "التحكم الأسري")
        val rules = findRuleBlocks(xml)
        val header = "التحكم الأسري ($path)"
        if (rules == null) return "$header:\n${summarize(xml)}"
        val lines = rules.second.mapIndexed { i, block ->
            val name = firstTag(block, listOf("HostName", "DeviceName", "Name", "hostname")) ?: "جهاز ${i + 1}"
            val time = listOf("StartTime", "BeginTime", "starttime").firstNotNullOfOrNull { tag(block, it) }
            val end = listOf("EndTime", "endtime").firstNotNullOfOrNull { tag(block, it) }
            val days = firstTag(block, listOf("Repeat", "Days", "Week", "repeat"))
            val on = firstTag(block, listOf("Enable", "Status", "enable", "status"))
            "${i + 1}. $name" +
                (if (time != null || end != null) " — ${time ?: "?"} إلى ${end ?: "?"}" else "") +
                (days?.let { " — أيام: $it" } ?: "") +
                (on?.let { " — ${if (it == "1") "مفعلة" else "موقوفة"}" } ?: "")
        }
        return "$header — ${rules.second.size} قاعدة:\n" + lines.joinToString("\n")
    }

    /**
     * Add/edit a parental rule by cloning the router's own rule template
     * (an existing rule block) and replacing device/time/day/enable fields.
     * If the router exposes no template, we refuse instead of guessing.
     */
    suspend fun saveParentalRule(
        index: Int?, // null = add
        mac: String,
        hostName: String,
        start: String,
        end: String,
        days: String,
        enabled: Boolean,
        websites: String
    ): String {
        val (path, xml) = tryGet(parentalPaths, "التحكم الأسري")
        val (blockName, existing) = findRuleBlocks(xml) ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "التحكم الأسري: الراوتر رد من $path بس من غير قواعد/قالب مفهوم، فما اتبعتش تعديل. شغّل الفحص التشخيصي وابعت التقرير."
        )
        var rule = if (index != null && index in existing.indices) existing[index] else existing.first()
        rule = setFirstTag(rule, listOf("MacAddress", "MACAddress", "Mac", "macaddress", "mac"), mac) ?: rule
        rule = setFirstTag(rule, listOf("HostName", "DeviceName", "Name", "hostname"), hostName) ?: rule
        rule = setFirstTag(rule, listOf("StartTime", "BeginTime", "starttime"), start) ?: rule
        rule = setFirstTag(rule, listOf("EndTime", "endtime"), end) ?: rule
        rule = setFirstTag(rule, listOf("Repeat", "Days", "Week", "repeat"), days) ?: rule
        rule = setFirstTag(rule, listOf("Enable", "Status", "enable", "status"), if (enabled) "1" else "0") ?: rule
        if (websites.isNotBlank()) {
            rule = setFirstTag(rule, listOf("Url", "URL", "Website", "Domain", "url"), websites) ?: rule
        }
        val updated = when {
            index != null && index in existing.indices ->
                xml.replace(existing[index], rule)
            else -> {
                val close = "</response>"
                val pos = xml.lastIndexOf(close, ignoreCase = true)
                if (pos < 0) throw RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = "التحكم الأسري: تعذّر إدراج قاعدة جديدة في بنية الرد."
                )
                xml.substring(0, pos) + rule + xml.substring(pos)
            }
        }
        client.advancedPost(path, toRequest(updated))
        return if (index == null) "اتضافت قاعدة التحكم الأسري وتأكدت من رد الراوتر."
        else "اتعدلت قاعدة التحكم الأسري وتأكدت من رد الراوتر."
    }

    suspend fun deleteParentalRule(index: Int): String {
        val (path, xml) = tryGet(parentalPaths, "التحكم الأسري")
        val (_, existing) = findRuleBlocks(xml) ?: throw RouterException(
            type = RouterErrorType.API_ERROR, message = "مفيش قواعد تحكم أسري مفهومة للحذف."
        )
        if (index !in existing.indices) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "رقم القاعدة غير موجود (عندك ${existing.size})."
        )
        client.advancedPost(path, toRequest(xml.replace(existing[index], "")))
        return "اتحذفت القاعدة ${index + 1} وتأكد الحذف من رد الراوتر."
    }

    suspend fun toggleParentalRule(index: Int, enabled: Boolean): String {
        val (path, xml) = tryGet(parentalPaths, "التحكم الأسري")
        val (_, existing) = findRuleBlocks(xml) ?: throw RouterException(
            type = RouterErrorType.API_ERROR, message = "مفيش قواعد تحكم أسري مفهومة."
        )
        if (index !in existing.indices) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "رقم القاعدة غير موجود (عندك ${existing.size})."
        )
        val rule = setFirstTag(
            existing[index],
            listOf("Enable", "Status", "enable", "status"),
            if (enabled) "1" else "0"
        ) ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "القاعدة مفيهاش حقل تفعيل مفهوم، فما اتبعتش تعديل."
        )
        client.advancedPost(path, toRequest(xml.replace(existing[index], rule)))
        return if (enabled) "اتفعّلت القاعدة ${index + 1}." else "اتوقفت القاعدة ${index + 1}."
    }

    // ---------- 2) Statistics ----------

    suspend fun fetchStatistics(): String {
        val parts = mutableListOf<String>()
        runCatching { readSummary(listOf("/api/monitoring/traffic-statistics"), "إحصائيات الجلسة والإجمالي") }
            .onSuccess { parts.add(it) }.onFailure { parts.add("الجلسة: ${it.message}") }
        runCatching {
            readSummary(
                listOf("/api/monitoring/month-statistics", "/api/monitoring/month_statistics"),
                "الإحصائيات الشهرية"
            )
        }.onSuccess { parts.add(it) }.onFailure { parts.add("شهري: ${it.message}") }
        runCatching {
            readSummary(listOf("/api/monitoring/start_date", "/api/monitoring/start-date"), "تاريخ بداية الدورة")
        }.onSuccess { parts.add(it) }
        return parts.joinToString("\n\n")
    }

    suspend fun clearStatistics(): String {
        client.advancedPost(
            "/api/monitoring/clear-traffic",
            "<request><ClearTraffic>1</ClearTraffic></request>"
        )
        return "اتصفّرت إحصائيات الراوتر وتأكد من رده."
    }

    // ---------- 3) SMS ----------

    data class SmsItem(val index: String, val phone: String, val content: String, val date: String)

    suspend fun fetchSms(): List<SmsItem> {
        val payload = "<request><PageIndex>1</PageIndex><ReadCount>50</ReadCount>" +
            "<BoxType>1</BoxType><SortType>0</SortType><Ascending>0</Ascending>" +
            "<UnreadPreferred>0</UnreadPreferred></request>"
        val body = client.advancedPost("/api/sms/sms-list", payload, requireOk = false)
        return blocks(body, "Message").map { block ->
            SmsItem(
                index = tag(block, "Index") ?: "",
                phone = tag(block, "Phone") ?: "",
                content = tag(block, "Content") ?: "",
                date = tag(block, "Date") ?: ""
            )
        }.filter { it.content.isNotBlank() || it.phone.isNotBlank() }
    }

    suspend fun sendSms(phone: String, content: String): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val payload = "<request><Index>-1</Index><Phones><Phone>${esc(phone)}</Phone></Phones>" +
            "<Sca></Sca><Content>${esc(content)}</Content><Length>${content.length}</Length>" +
            "<Reserved>1</Reserved><Date>$date</Date></request>"
        client.advancedPost("/api/sms/send-sms", payload)
        return "اتبعتت الرسالة وتأكد الإرسال من رد الراوتر."
    }

    suspend fun deleteSms(index: String): String {
        if (index.isBlank()) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "الرسالة مفيهاش رقم تعريف للحذف."
        )
        client.advancedPost("/api/sms/delete-sms", "<request><Index>${esc(index)}</Index></request>")
        return "اتحذفت الرسالة وتأكد الحذف من رد الراوتر."
    }

    suspend fun smsSettingsSummary(): String =
        readSummary(listOf("/api/sms/config", "/api/sms/sms-count"), "إعدادات وعدد الرسائل")

    // ---------- 4) Devices rename/delete ----------

    suspend fun renameDevice(mac: String, newName: String): String {
        val attempts = listOf(
            "/api/lan/host-info" to "<request><MacAddress>${esc(mac)}</MacAddress><HostName>${esc(newName)}</HostName></request>",
            "/api/system/host-info" to "<request><MacAddress>${esc(mac)}</MacAddress><HostName>${esc(newName)}</HostName></request>",
            "/api/lan/HostInfo" to "<request><MacAddress>${esc(mac)}</MacAddress><HostName>${esc(newName)}</HostName></request>"
        )
        val failures = mutableListOf<String>()
        for ((path, payload) in attempts) {
            try {
                client.advancedPost(path, payload)
                return "اتغير اسم الجهاز وتأكد من رد الراوتر ($path)."
            } catch (e: RouterException) {
                failures.add("$path (${e.errorCode ?: "رفض"})")
            }
        }
        throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "إعادة التسمية غير متاحة بمسار معروف على جهازك. اتجرب: ${failures.joinToString("؛ ")}."
        )
    }

    suspend fun deleteDevice(mac: String): String {
        val attempts = listOf(
            "/api/lan/host-info" to "<request><MacAddress>${esc(mac)}</MacAddress><Delete>1</Delete></request>",
            "/api/system/host-info" to "<request><MacAddress>${esc(mac)}</MacAddress><Delete>1</Delete></request>"
        )
        val failures = mutableListOf<String>()
        for ((path, payload) in attempts) {
            try {
                client.advancedPost(path, payload)
                return "اتحذف الجهاز من القائمة وتأكد من رد الراوتر ($path)."
            } catch (e: RouterException) {
                failures.add("$path (${e.errorCode ?: "رفض"})")
            }
        }
        throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "حذف الجهاز من القائمة غير متاح بمسار معروف على جهازك. اتجرب: ${failures.joinToString("؛ ")}."
        )
    }

    // ---------- 5) Wi-Fi ----------

    suspend fun wifiSummary(): String {
        val parts = mutableListOf<String>()
        runCatching {
            readSummary(
                listOf("/api/wlan/multi-basic-settings", "/api/wlan/basic-settings"),
                "شبكات الواي فاي"
            )
        }.onSuccess { parts.add(it) }.onFailure { parts.add(it.message ?: "غير متاح") }
        runCatching {
            readSummary(
                listOf("/api/wlan/multi-advanced-settings", "/api/wlan/advanced-settings"),
                "إعدادات الواي فاي المتقدمة"
            )
        }.onSuccess { parts.add(it) }
        return parts.joinToString("\n\n")
    }

    /** Change SSID/password of the Nth SSID block (0-based) preserving schema. */
    suspend fun setWifiSsid(index: Int, newSsid: String?, newPassword: String?): String {
        var message = ""
        if (!newSsid.isNullOrBlank()) {
            message += readModify(
                listOf("/api/wlan/multi-basic-settings", "/api/wlan/basic-settings"),
                "تغيير اسم الشبكة"
            ) { xml ->
                val ssids = blocks(xml, "Ssid")
                if (ssids.isNotEmpty()) {
                    if (index !in ssids.indices) return@readModify null
                    val updated = setFirstTag(ssids[index], listOf("WifiSsid", "SsidName", "SSID"), newSsid)
                        ?: return@readModify null
                    xml.replace(ssids[index], updated)
                } else {
                    setFirstTag(xml, listOf("WifiSsid", "SsidName", "SSID"), newSsid)
                }
            } + "\n"
        }
        if (!newPassword.isNullOrBlank()) {
            if (newPassword.length < 8) throw RouterException(
                type = RouterErrorType.API_ERROR, message = "باسورد الواي فاي لازم 8 حروف على الأقل."
            )
            message += readModify(
                listOf("/api/wlan/multi-security-settings", "/api/wlan/security-settings"),
                "تغيير باسورد الواي فاي"
            ) { xml ->
                val ssids = blocks(xml, "Ssid")
                if (ssids.isNotEmpty()) {
                    if (index !in ssids.indices) return@readModify null
                    val updated = setFirstTag(
                        ssids[index],
                        listOf("WifiWpapsk", "WifiWpaPsk", "WpaPsk", "WifiPassword"),
                        newPassword
                    ) ?: return@readModify null
                    xml.replace(ssids[index], updated)
                } else {
                    setFirstTag(xml, listOf("WifiWpapsk", "WifiWpaPsk", "WpaPsk"), newPassword)
                }
            }
        }
        if (message.isBlank()) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "اكتب اسم شبكة أو باسورد جديد الأول."
        )
        return message.trim() + "\nملحوظة: الأجهزة هتفصل وتحتاج تتصل بالبيانات الجديدة."
    }

    suspend fun setWifiEnabled(enabled: Boolean): String = toggle(
        listOf("/api/wlan/wifi-dataswitch", "/api/wlan/multi-switch-settings"),
        if (enabled) "تشغيل الواي فاي" else "إيقاف الواي فاي",
        listOf("WifiDataSwitch", "wifidataswitch", "WifiEnable", "Enable"),
        enabled
    )

    suspend fun startWpsPbc(): String {
        val attempts = listOf(
            "/api/wlan/wps" to "<request><WpsMode>1</WpsMode></request>",
            "/api/wlan/multi-security-settings" to null
        )
        try {
            client.advancedPost(attempts[0].first, attempts[0].second!!)
            return "بدأ اتصال WPS (PBC) وتأكد من رد الراوتر. دوس زر WPS في الجهاز التاني خلال دقيقتين."
        } catch (e: RouterException) {
            throw RouterException(
                type = RouterErrorType.API_ERROR,
                message = "WPS غير متاح بمسار معروف على جهازك (${e.errorCode ?: e.message}). فعّله من صفحة الراوتر."
            )
        }
    }

    /** Channel / bandwidth / mode / night / PMF via read-modify on advanced settings. */
    suspend fun setWifiAdvanced(
        channel: String?, bandwidth: String?, mode: String?,
        night: Boolean?, pmf: Boolean?
    ): String = readModify(
        listOf("/api/wlan/multi-advanced-settings", "/api/wlan/advanced-settings", "/api/wlan/basic-settings"),
        "إعدادات الواي فاي المتقدمة"
    ) { xml ->
        var out: String? = xml
        var changed = false
        fun apply(names: List<String>, value: String?) {
            if (value.isNullOrBlank() || out == null) return
            setFirstTag(out!!, names, value)?.let { out = it; changed = true }
        }
        apply(listOf("WifiChannel", "Channel"), channel)
        apply(listOf("WifiBandwidth", "Bandwidth", "WifiBandWidth"), bandwidth)
        apply(listOf("WifiMode", "Mode80211", "Wifi80211Mode"), mode)
        apply(listOf("WifiNightMode", "NightMode", "WifiSleepMode"), night?.let { if (it) "1" else "0" })
        apply(listOf("WifiPmf", "PMF", "Wifi80211w", "PmfEnable"), pmf?.let { if (it) "1" else "0" })
        if (changed) out else null
    }

    // ---------- 6) Network ----------

    suspend fun setMobileData(enabled: Boolean): String = toggle(
        listOf("/api/dialup/mobile-dataswitch"),
        if (enabled) "تشغيل بيانات الجوال" else "إيقاف بيانات الجوال",
        listOf("dataswitch", "DataSwitch", "MobileDataSwitch"),
        enabled
    )

    suspend fun networkSummary(): String {
        val parts = mutableListOf<String>()
        runCatching { readSummary(listOf("/api/net/net-mode"), "وضع الشبكة") }
            .onSuccess { parts.add(it) }.onFailure { parts.add(it.message ?: "") }
        runCatching { readSummary(listOf("/api/dialup/mobile-dataswitch"), "بيانات الجوال") }
            .onSuccess { parts.add(it) }
        runCatching {
            readSummary(
                listOf("/api/ethernet/settings", "/api/cradle/basic-info", "/api/cradle/status-info"),
                "حالة الإيثرنت"
            )
        }.onSuccess { parts.add(it) }.onFailure { parts.add("الإيثرنت: ${it.message}") }
        runCatching { readSummary(listOf("/api/dialup/profiles"), "ملفات APN") }
            .onSuccess { parts.add(it) }
        return parts.filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /** Preferred network mode preserving band fields from the router's own reply. */
    suspend fun setNetworkMode(modeCode: String): String = readModify(
        listOf("/api/net/net-mode"),
        "وضع الشبكة المفضل"
    ) { xml -> setFirstTag(xml, listOf("NetworkMode", "networkmode"), modeCode) }

    // ---------- 7) Security ----------

    suspend fun securitySummary(): String {
        val parts = mutableListOf<String>()
        val items = listOf(
            listOf("/api/security/firewall-switch") to "جدار الحماية",
            listOf("/api/security/dmz") to "DMZ",
            listOf("/api/security/upnp") to "UPnP",
            listOf("/api/security/nat") to "NAT",
            listOf("/api/security/sip") to "SIP ALG",
            listOf("/api/security/lan-ip-filter", "/api/security/ip-filter") to "تصفية IP",
            listOf("/api/security/url-filter", "/api/security/urlfilter") to "تصفية النطاقات",
            listOf("/api/security/virtual-servers") to "الخادم الافتراضي",
            listOf("/api/security/special-applications") to "التطبيقات الخاصة"
        )
        for ((paths, label) in items) {
            runCatching { readSummary(paths, label) }
                .onSuccess { parts.add(it) }
                .onFailure { parts.add("$label: غير متاح بمسار معروف") }
        }
        return parts.joinToString("\n\n")
    }

    suspend fun setFirewall(enabled: Boolean): String = readModify(
        listOf("/api/security/firewall-switch"), "جدار الحماية"
    ) { xml ->
        var out = setFirstTag(
            xml,
            listOf("FirewallMainSwitch", "firewallmainswitch", "FirewallSwitch", "Enable"),
            if (enabled) "1" else "0"
        )
        out
    }

    suspend fun setDmz(enabled: Boolean, ip: String?): String = readModify(
        listOf("/api/security/dmz"), "DMZ"
    ) { xml ->
        var out = setFirstTag(xml, listOf("DmzStatus", "dmzstatus"), if (enabled) "1" else "0")
            ?: return@readModify null
        if (!ip.isNullOrBlank()) {
            out = setFirstTag(out, listOf("DmzIPAddress", "DmzIpAddress", "dmzipaddress"), ip) ?: out
        }
        out
    }

    suspend fun setUpnp(enabled: Boolean): String = toggle(
        listOf("/api/security/upnp"), "UPnP",
        listOf("UpnpStatus", "upnpstatus"), enabled
    )

    suspend fun setNat(enabled: Boolean): String = readModify(
        listOf("/api/security/nat"), "NAT"
    ) { xml ->
        // NATType semantics vary (0/1 cone/symmetric on some firmware):
        // only flip when current value is plainly 0/1.
        val current = firstTag(xml, listOf("NATType", "NatType", "nattype"))
        if (current != "0" && current != "1") return@readModify null
        setFirstTag(xml, listOf("NATType", "NatType", "nattype"), if (enabled) "1" else "0")
    }

    suspend fun setSipAlg(enabled: Boolean, port: String?): String = readModify(
        listOf("/api/security/sip"), "SIP ALG"
    ) { xml ->
        var out = setFirstTag(xml, listOf("SipStatus", "sipstatus"), if (enabled) "1" else "0")
            ?: return@readModify null
        if (!port.isNullOrBlank()) {
            out = setFirstTag(out, listOf("SipPort", "sipport"), port) ?: out
        }
        out
    }

    /** Generic list filter (IP / URL): view + add + delete by cloning existing entries. */
    suspend fun filterSummary(kind: String): String = when (kind) {
        "ip" -> readSummary(listOf("/api/security/lan-ip-filter", "/api/security/ip-filter"), "تصفية IP")
        else -> readSummary(listOf("/api/security/url-filter", "/api/security/urlfilter"), "تصفية النطاقات")
    }

    suspend fun addFilterEntry(kind: String, value: String): String {
        val paths = if (kind == "ip")
            listOf("/api/security/lan-ip-filter", "/api/security/ip-filter")
        else listOf("/api/security/url-filter", "/api/security/urlfilter")
        val label = if (kind == "ip") "تصفية IP" else "تصفية النطاقات"
        val (path, xml) = tryGet(paths, label)
        val entryNames = listOf("Filter", "Item", "Rule", "UrlFilter", "IpFilter", "Entry")
        var template: String? = null
        for (name in entryNames) {
            val found = blocks(xml, name)
            if (found.isNotEmpty()) { template = found.first(); break }
        }
        val tpl = template ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "$label: مفيش مدخلات حالية ناخد منها قالب، فما اتبعتش تعديل تخميني. ضيف أول مدخل من صفحة الراوتر وبعدين كمّل من التطبيق."
        )
        var entry = setFirstTag(
            tpl,
            listOf("Url", "URL", "Domain", "LanIP", "IPAddress", "IpAddress", "Value", "url", "ip"),
            value
        ) ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "$label: قالب المدخل مفيهوش حقل قيمة مفهوم."
        )
        entry = setFirstTag(entry, listOf("Status", "Enable", "status"), "1") ?: entry
        val pos = xml.lastIndexOf("</response>", ignoreCase = true)
        if (pos < 0) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "$label: بنية الرد غير مفهومة."
        )
        client.advancedPost(path, toRequest(xml.substring(0, pos) + entry + xml.substring(pos)))
        return "اتضاف مدخل $label وتأكد من رد الراوتر."
    }

    suspend fun setFilterMode(kind: String, blacklist: Boolean): String {
        val paths = if (kind == "ip")
            listOf("/api/security/lan-ip-filter", "/api/security/ip-filter")
        else listOf("/api/security/url-filter", "/api/security/urlfilter")
        val label = if (kind == "ip") "وضع تصفية IP" else "وضع تصفية النطاقات"
        return readModify(paths, label) { xml ->
            // Common convention: 0=off/whitelist variants differ; only flip
            // when a plainly named mode tag exists.
            setFirstTag(
                xml,
                listOf("FilterMode", "filtermode", "UrlFilterMode", "IPFilterMode"),
                if (blacklist) "1" else "0"
            )
        }
    }

    // ---------- 8) System ----------

    suspend fun systemSummary(): String {
        val parts = mutableListOf<String>()
        runCatching { readSummary(listOf("/api/device/information"), "معلومات الجهاز") }
            .onSuccess { parts.add(it) }.onFailure { parts.add("معلومات الجهاز: ${it.message}") }
        runCatching { readSummary(listOf("/api/device/signal"), "الإشارة") }
            .onSuccess { parts.add(it) }
        runCatching {
            readSummary(listOf("/api/sntp/sntpswitch", "/api/system/time", "/api/device/time"), "الوقت وSNTP")
        }.onSuccess { parts.add(it) }.onFailure { parts.add("الوقت: غير متاح بمسار معروف") }
        runCatching { readSummary(listOf("/api/pin/status"), "حالة PIN") }
            .onSuccess { parts.add(it) }
        runCatching {
            readSummary(
                listOf("/api/online-update/configuration", "/api/online-update/autoupdate-config"),
                "إعدادات التحديث"
            )
        }.onSuccess { parts.add(it) }
        return parts.joinToString("\n\n")
    }

    suspend fun setSntp(enabled: Boolean): String = toggle(
        listOf("/api/sntp/sntpswitch"), "مزامنة الوقت SNTP",
        listOf("SntpSwitch", "sntpswitch", "Enable"), enabled
    )

    suspend fun pingDiagnosis(target: String): String {
        val attempts = listOf(
            "/api/device/diagnosis" to "<request><Host>${esc(target)}</Host></request>",
            "/api/system/diagnosis" to "<request><Host>${esc(target)}</Host></request>",
            "/api/diagnosis/ping" to "<request><Host>${esc(target)}</Host></request>"
        )
        val failures = mutableListOf<String>()
        for ((path, payload) in attempts) {
            try {
                val body = client.advancedPost(path, payload, requireOk = false)
                return "تشخيص ping لـ $target ($path):\n${summarize(body)}"
            } catch (e: RouterException) {
                failures.add("$path (${e.errorCode ?: "رفض"})")
            }
        }
        throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "التشخيص غير متاح بمسار معروف على جهازك. اتجرب: ${failures.joinToString("؛ ")}."
        )
    }

    suspend fun checkUpdate(): String =
        readSummary(
            listOf("/api/online-update/check-new-version", "/api/online-update/status"),
            "فحص التحديثات"
        )

    suspend fun setAutoUpdate(enabled: Boolean): String = readModify(
        listOf("/api/online-update/configuration", "/api/online-update/autoupdate-config"),
        "التحديث التلقائي"
    ) { xml ->
        setFirstTag(
            xml,
            listOf("auto_update_enable", "auto_update", "AutoUpdateEnable", "server_force_enable"),
            if (enabled) "1" else "0"
        )
    }

    suspend fun scheduledRebootSummary(): String = readSummary(
        listOf(
            "/api/device/auto-reboot", "/api/system/auto-reboot",
            "/api/device/scheduled-reboot", "/api/system/settings"
        ),
        "إعادة التشغيل المجدولة من الراوتر"
    )

    suspend fun setScheduledReboot(enabled: Boolean, time: String): String = readModify(
        listOf("/api/device/auto-reboot", "/api/system/auto-reboot", "/api/device/scheduled-reboot"),
        "إعادة التشغيل المجدولة من الراوتر"
    ) { xml ->
        var out = setFirstTag(
            xml,
            listOf("Enable", "enable", "AutoRebootEnable", "RebootEnable"),
            if (enabled) "1" else "0"
        ) ?: return@readModify null
        if (time.isNotBlank()) {
            out = setFirstTag(out, listOf("Time", "RebootTime", "time"), time) ?: out
        }
        out
    }

    suspend fun changeAdminPassword(username: String, current: String, new: String): String {
        if (new.length < 8) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "الباسورد الجديد لازم 8 حروف على الأقل."
        )
        val attempts = listOf(
            "/api/user/password_scram" to "<request><username>${esc(username)}</username>" +
                "<currentpassword>${esc(current)}</currentpassword>" +
                "<newpassword>${esc(new)}</newpassword></request>",
            "/api/user/password" to "<request><Username>${esc(username)}</Username>" +
                "<CurrentPassword>${esc(current)}</CurrentPassword>" +
                "<NewPassword>${esc(new)}</NewPassword></request>"
        )
        val failures = mutableListOf<String>()
        for ((path, payload) in attempts) {
            try {
                client.advancedPost(path, payload)
                return "اتغير باسورد الأدمن وتأكد من رد الراوتر ($path). سجّل دخول بالجديد."
            } catch (e: RouterException) {
                failures.add("$path (${e.errorCode ?: "رفض"})")
            }
        }
        throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "تغيير الباسورد اترفض. اتجرب: ${failures.joinToString("؛ ")}. اتأكد من الباسورد الحالي."
        )
    }

    suspend fun pinOperate(operateType: String, pin: String, newPin: String): String {
        val payload = "<request><OperateType>${esc(operateType)}</OperateType>" +
            "<CurrentPin>${esc(pin)}</CurrentPin><NewPin>${esc(newPin)}</NewPin>" +
            "<PukCode></PukCode></request>"
        client.advancedPost("/api/pin/operate", payload)
        return "اتنفذت عملية PIN وتأكدت من رد الراوتر."
    }

    // ---------- 9) DHCP ----------

    suspend fun dhcpSummary(): String =
        readSummary(listOf("/api/dhcp/settings"), "إعدادات DHCP")

    suspend fun setDhcpRange(startIp: String, endIp: String, lease: String?): String = readModify(
        listOf("/api/dhcp/settings"), "نطاق DHCP"
    ) { xml ->
        var out = setFirstTag(xml, listOf("DhcpStartIPAddress", "StartIPAddress", "dhcpstartipaddress"), startIp)
            ?: return@readModify null
        out = setFirstTag(out, listOf("DhcpEndIPAddress", "EndIPAddress", "dhcpendipaddress"), endIp)
            ?: return@readModify null
        if (!lease.isNullOrBlank()) {
            out = setFirstTag(out, listOf("DhcpLeaseTime", "LeaseTime", "dhcpleasetime"), lease) ?: out
        }
        out
    }

    suspend fun addDhcpReservation(mac: String, ip: String, name: String): String {
        val paths = listOf("/api/dhcp/settings", "/api/dhcp/static-ip", "/api/dhcp/reservation")
        val (path, xml) = tryGet(paths, "حجز IP ثابت")
        var template: String? = null
        for (blockName in listOf("StaticIP", "Reservation", "Item", "Host", "DhcpStatic")) {
            val found = blocks(xml, blockName)
            if (found.isNotEmpty()) { template = found.first(); break }
        }
        val tpl = template ?: throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "حجز IP: مفيش حجوزات حالية ناخد منها قالب، فما اتبعتش تعديل تخميني. ضيف أول حجز من صفحة الراوتر وبعدين كمّل من التطبيق."
        )
        var entry = setFirstTag(tpl, listOf("MacAddress", "MACAddress", "Mac", "macaddress"), mac)
            ?: throw RouterException(type = RouterErrorType.API_ERROR, message = "قالب الحجز مفيهوش حقل MAC مفهوم.")
        entry = setFirstTag(entry, listOf("IPAddress", "IpAddress", "IP", "ipaddress"), ip) ?: entry
        if (name.isNotBlank()) {
            entry = setFirstTag(entry, listOf("HostName", "Name", "hostname"), name) ?: entry
        }
        val pos = xml.lastIndexOf("</response>", ignoreCase = true)
        if (pos < 0) throw RouterException(
            type = RouterErrorType.API_ERROR, message = "حجز IP: بنية الرد غير مفهومة."
        )
        client.advancedPost(path, toRequest(xml.substring(0, pos) + entry + xml.substring(pos)))
        return "اتضاف حجز IP الثابت وتأكد من رد الراوتر."
    }

    // ---------- 10) Probe ----------

    val probePaths: List<String> = (
        parentalPaths + listOf(
            "/api/monitoring/traffic-statistics",
            "/api/monitoring/month-statistics",
            "/api/monitoring/month_statistics",
            "/api/monitoring/start_date",
            "/api/sms/config", "/api/sms/sms-count",
            "/api/lan/HostInfo", "/api/wlan/host-list",
            "/api/wlan/multi-basic-settings", "/api/wlan/multi-security-settings",
            "/api/wlan/multi-advanced-settings", "/api/wlan/advanced-settings",
            "/api/wlan/basic-settings", "/api/wlan/security-settings",
            "/api/wlan/wifi-dataswitch", "/api/wlan/wps",
            "/api/dialup/mobile-dataswitch", "/api/dialup/profiles",
            "/api/net/net-mode", "/api/net/current-plmn",
            "/api/ethernet/settings", "/api/cradle/basic-info",
            "/api/security/firewall-switch", "/api/security/dmz",
            "/api/security/upnp", "/api/security/nat", "/api/security/sip",
            "/api/security/lan-ip-filter", "/api/security/url-filter",
            "/api/security/virtual-servers", "/api/security/special-applications",
            "/api/security/mac-filter",
            "/api/device/information", "/api/device/signal",
            "/api/sntp/sntpswitch", "/api/pin/status",
            "/api/online-update/check-new-version",
            "/api/online-update/configuration",
            "/api/device/auto-reboot", "/api/system/settings",
            "/api/dhcp/settings"
        )
        ).distinct()

    suspend fun probe(): String = client.advancedProbe(probePaths)
}
