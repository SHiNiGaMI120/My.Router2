package com.example.data.network

import com.example.data.model.DashboardSnapshot
import com.example.data.model.DiagnosticsInfo
import com.example.data.model.MacFilterState
import com.example.data.model.NetworkStatus
import com.example.data.model.RouterCredentials
import com.example.data.model.RouterErrorType
import com.example.data.model.RouterException
import com.example.data.model.TrafficStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class HiLinkClient(
    private val localNetworkHelper: LocalNetworkHelper
) {
    private val xmlMediaType = "application/xml; charset=utf-8".toMediaType()
    private val authMutex = Mutex()

    private val sessionCookies = LinkedHashMap<String, String>()
    private val tokenLock = Any()
    private val tokenQueue = ArrayDeque<String>()

    @Volatile
    private var currentCredentials: RouterCredentials? = null

    @Volatile
    private var loginModeLabel: String = "SCRAM-SHA-256"

    @Volatile
    private var lastStatePasswordType: String = "غير متاح"

    @Volatile
    private var lastChallengeDiagnostic: String? = null

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(sessionCookies) {
                for (cookie in cookies) {
                    if (cookie.value.isNotBlank()) {
                        sessionCookies[cookie.name] = cookie.value
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            return synchronized(sessionCookies) {
                sessionCookies.map { (name, value) ->
                    Cookie.Builder()
                        .name(name)
                        .value(value)
                        .domain(url.host)
                        .path("/")
                        .build()
                }
            }
        }
    }

    private val localOnlyInterceptor = Interceptor { chain ->
        val req = chain.request()
        if (!LocalNetworkHelper.isAllowedLocalHost(req.url.host)) {
            throw RouterException(
                type = RouterErrorType.INVALID_LOCAL_HOST,
                message = "يُسمح فقط بالاتصال بعنوان شبكة محلية خاص (مثل 192.168.1.1)."
            )
        }
        chain.proceed(req)
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .addInterceptor(localOnlyInterceptor)
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private fun baseUrl(host: String): String = "http://${LocalNetworkHelper.normalizeHost(host)}"

    fun clearSession() {
        synchronized(sessionCookies) { sessionCookies.clear() }
        synchronized(tokenLock) {
            tokenQueue.clear()
        }
    }

    private fun enqueueToken(value: String?) {
        val clean = value?.trim().orEmpty()
        if (clean.isEmpty()) return
        synchronized(tokenLock) {
            if (!tokenQueue.contains(clean)) {
                tokenQueue.addLast(clean)
            }
        }
    }

    private fun peekTokenOrNull(): String? {
        return synchronized(tokenLock) {
            tokenQueue.firstOrNull()
        }
    }

    private fun nextTokenOrNull(): String? {
        return synchronized(tokenLock) {
            tokenQueue.removeFirstOrNull()
        }
    }

    private fun saveCookiePair(name: String, value: String) {
        val cleanName = name.trim()
        val cleanValue = value.trim()
        if (cleanName.isNotEmpty() && cleanValue.isNotEmpty()) {
            synchronized(sessionCookies) {
                sessionCookies[cleanName] = cleanValue
            }
        }
    }

    private fun captureResponseMeta(response: Response) {
        val headerOne = response.header("__RequestVerificationTokenone")?.trim()
        val headerTwo = response.header("__RequestVerificationTokentwo")?.trim()
        val headerSingle = response.header("__RequestVerificationToken")?.trim()

        if (!headerOne.isNullOrBlank() || !headerTwo.isNullOrBlank()) {
            enqueueToken(headerOne)
            enqueueToken(headerTwo)
        } else if (!headerSingle.isNullOrBlank()) {
            headerSingle.split("#", ",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { enqueueToken(it) }
        }
    }

    private fun extractSafeTagNames(body: String): String {
        val keys = HiLinkXmlParser.parseFlatMap(body).keys
        return if (keys.isEmpty()) "لا توجد وسوم" else keys.joinToString(", ")
    }

    private fun ensureLocalWifiReady(host: String) {
        if (!LocalNetworkHelper.isAllowedLocalHost(host)) {
            throw RouterException(
                type = RouterErrorType.INVALID_LOCAL_HOST,
                message = "عنوان الراوتر غير صالح. أدخل عنوان IP محلي مثل 192.168.1.1."
            )
        }
        if (!localNetworkHelper.isConnectedToWifiOrLan()) {
            throw RouterException(
                type = RouterErrorType.NOT_ON_WIFI,
                message = "لست متصلًا بواي فاي الراوتر. اتصل بشبكة Flybox وحاول مجددًا."
            )
        }
    }

    private fun executeRaw(request: Request): Pair<Int, String> {
        return try {
            client.newCall(request).execute().use { response ->
                captureResponseMeta(response)
                val body = response.body?.string().orEmpty()
                response.code to body
            }
        } catch (e: RouterException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw RouterException(
                type = RouterErrorType.ROUTER_UNREACHABLE,
                message = "الراوتر لا يرد حاليًا. تأكد من اتصالك بشبكة Flybox وأن العنوان صحيح.",
                cause = e
            )
        } catch (e: ConnectException) {
            throw RouterException(
                type = RouterErrorType.ROUTER_UNREACHABLE,
                message = "تعذّر الوصول إلى الراوتر. تحقق من عنوان IP المحلي واتصال الواي فاي.",
                cause = e
            )
        } catch (e: NoRouteToHostException) {
            throw RouterException(
                type = RouterErrorType.NOT_ON_WIFI,
                message = "لست متصلًا بشبكة الراوتر المحلية. فعّل الواي فاي واتصل بـ Flybox.",
                cause = e
            )
        } catch (e: UnknownHostException) {
            throw RouterException(
                type = RouterErrorType.ROUTER_UNREACHABLE,
                message = "تعذّر العثور على عنوان الراوتر. تحقق من كتابة العنوان بشكل صحيح.",
                cause = e
            )
        } catch (e: IOException) {
            throw RouterException(
                type = RouterErrorType.ROUTER_UNREACHABLE,
                message = "فشل الاتصال بالراوتر عبر الشبكة المحلية. حاول مجددًا.",
                cause = e
            )
        }
    }

    private fun getRequest(host: String, path: String, token: String? = nextTokenOrNull()): Pair<Int, String> {
        val builder = Request.Builder()
            .url("${baseUrl(host)}$path")
            .get()
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "*/*")
        if (!token.isNullOrBlank()) {
            builder.header("__RequestVerificationToken", token)
        }
        return executeRaw(builder.build())
    }

    private fun postXmlRequest(
        host: String,
        path: String,
        xmlBody: String,
        token: String? = nextTokenOrNull()
    ): Pair<Int, String> {
        val builder = Request.Builder()
            .url("${baseUrl(host)}$path")
            .post(xmlBody.toRequestBody(xmlMediaType))
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Content-Type", "application/xml; charset=UTF-8")
            .header("Accept", "*/*")
        if (!token.isNullOrBlank()) {
            builder.header("__RequestVerificationToken", token)
        }
        return executeRaw(builder.build())
    }

    /**
     * Fetches a fresh session and CSRF verification token:
     * 1) GET / to establish cookies in the shared CookieJar (and read meta csrf_token fallback).
     * 2) GET /api/webserver/SesTokInfo to obtain the active SesInfo/TokInfo pair.
     */
    private fun refreshSessionAndToken(host: String): String {
        var scrapedTokens: List<String> = emptyList()

        // Step 1: GET / to initialize session cookie inside the single CookieJar
        val homeResult = runCatching { getRequest(host, "/", token = null) }.getOrNull()
        if (homeResult != null && homeResult.first in 200..299) {
            scrapedTokens = HiLinkXmlParser.parseCsrfTokensFromHtml(homeResult.second)
            scrapedTokens.forEach { enqueueToken(it) }
        }

        // Step 2: GET /api/webserver/SesTokInfo using the same CookieJar
        val (code, body) = getRequest(host, "/api/webserver/SesTokInfo", token = null)
        if (code in 200..299) {
            val info = HiLinkXmlParser.parseSesTokInfo(body)
            if (info != null) {
                if (info.sesInfo.isNotBlank()) {
                    val parts = info.sesInfo.split("=", limit = 2)
                    if (parts.size == 2) {
                        saveCookiePair(parts[0], parts[1])
                    } else {
                        saveCookiePair("SessionID", info.sesInfo)
                    }
                }
                if (info.tokInfo.isNotBlank()) {
                    enqueueToken(info.tokInfo)
                }
            }
        }

        // Peek without consuming so the next request consumes tokenOne first
        peekTokenOrNull()?.let { return it }

        throw RouterException(
            type = RouterErrorType.TOKEN_ERROR,
            message = "تعذّر الحصول على رمز الجلسة (SesTokInfo) من الراوتر. تحقق من توافق عنوان الإدارة."
        )
    }

    suspend fun login(credentials: RouterCredentials): Unit = withContext(Dispatchers.IO) {
        authMutex.withLock {
            loginInternal(credentials)
        }
    }

    private fun loginInternal(credentials: RouterCredentials) {
        val normalizedHost = LocalNetworkHelper.normalizeHost(credentials.host)
        val cleanCreds = credentials.copy(
            host = normalizedHost,
            username = credentials.username.trim(),
            password = credentials.password.trim()
        )
        ensureLocalWifiReady(cleanCreds.host)

        try {
            performLoginAttempt(cleanCreds)
        } catch (e: RouterException) {
            // On token/session error (125002 or 125003), refresh GET / + SesTokInfo and retry once
            if (e.errorCode == "125002" || e.errorCode == "125003") {
                performLoginAttempt(cleanCreds)
            } else {
                throw e
            }
        }
    }

    private fun performLoginAttempt(cleanCreds: RouterCredentials) {
        clearSession()
        lastChallengeDiagnostic = null
        refreshSessionAndToken(cleanCreds.host)

        // Probe login state & password type for diagnostics only (never gate SCRAM on password_type)
        val stateLogin = runCatching {
            val (code, body) = getRequest(cleanCreds.host, "/api/user/state-login")
            if (code in 200..299 && HiLinkXmlParser.parseErrorCode(body) == null) {
                HiLinkXmlParser.parseStateLogin(body)
            } else null
        }.getOrNull()

        lastStatePasswordType = stateLogin?.passwordType?.toString() ?: "غير متاح"

        // Always attempt SCRAM first; fallback to legacy if challenge_login returned 404/405
        // OR once with a fresh session/token when authentication_login returns 108006.
        val scramSupported = try {
            attemptScramLogin(cleanCreds)
        } catch (scramError: RouterException) {
            val isAuthLogin108006 = scramError.errorCode == "108006" &&
                scramError.message.startsWith("[authentication_login]")
            if (!isAuthLogin108006) throw scramError

            try {
                clearSession()
                refreshSessionAndToken(cleanCreds.host)
                attemptLegacyLogin(cleanCreds)
                currentCredentials = cleanCreds
                loginModeLabel = "SHA-256 / Base64 (احتياطي بعد 108006) • password_type=$lastStatePasswordType"
                lastChallengeDiagnostic = listOfNotNull(
                    lastChallengeDiagnostic,
                    "تم الدخول بالطريقة الاحتياطية (legacy) بعد فشل authentication_login بكود 108006."
                ).joinToString(" | ")
                return
            } catch (legacyError: RouterException) {
                throw RouterException(
                    type = legacyError.type,
                    message = "${scramError.message}\n${legacyError.message}",
                    errorCode = legacyError.errorCode ?: scramError.errorCode,
                    cause = legacyError
                )
            }
        }
        if (scramSupported) {
            currentCredentials = cleanCreds
            loginModeLabel = "SCRAM-SHA-256 (حديث) • password_type=$lastStatePasswordType"
            return
        }

        // Legacy SHA-256 + Base64 login runs strictly when challenge_login returned 404/405
        attemptLegacyLogin(cleanCreds)
        currentCredentials = cleanCreds
        loginModeLabel = "SHA-256 / Base64 (احتياطي) • password_type=$lastStatePasswordType"
    }

    /**
     * Returns true on success; throws stage-labeled error on any failure; returns false ONLY on HTTP 404/405.
     */
    private fun attemptScramLogin(credentials: RouterCredentials): Boolean {
        val firstNonce = ScramSha256.generateClientNonce()
        val challengeXml = HiLinkXmlParser.buildChallengeLoginXml(credentials.username, firstNonce)
        val (challengeCode, challengeBody) = postXmlRequest(
            credentials.host,
            "/api/user/challenge_login",
            challengeXml
        )

        if (challengeCode == 404 || challengeCode == 405) return false

        val safeTags = extractSafeTagNames(challengeBody)
        val challengeErr = HiLinkXmlParser.parseErrorCode(challengeBody)
        if (challengeErr != null) {
            val base = mapHiLinkError(challengeErr)
            throw RouterException(
                type = base.type,
                message = "[challenge_login] ${base.message} | password_type=$lastStatePasswordType | وسوم الرد: $safeTags",
                errorCode = challengeErr,
                cause = base
            )
        }
        if (challengeCode !in 200..299) {
            throw RouterException(
                type = RouterErrorType.INVALID_RESPONSE,
                message = "[challenge_login] استجاب الراوتر بحالة HTTP $challengeCode | password_type=$lastStatePasswordType | وسوم الرد: $safeTags"
            )
        }

        return finishScramAuth(credentials, firstNonce, challengeBody, safeTags)
    }

    private fun finishScramAuth(
        credentials: RouterCredentials,
        firstNonce: String,
        challengeBody: String,
        safeChallengeTags: String
    ): Boolean {
        val challenge = HiLinkXmlParser.parseChallengeResponse(challengeBody)
            ?: throw RouterException(
                type = RouterErrorType.INVALID_RESPONSE,
                message = "[challenge_login] تعذّر تحليل رد التحدي (parseChallengeResponse=null) | password_type=$lastStatePasswordType | وسوم الرد: $safeChallengeTags"
            )

        val startsWithFirstNonce = challenge.serverNonce.startsWith(firstNonce)
        lastChallengeDiagnostic =
            "challenge_login: iterations=${challenge.iterations}, saltLen=${challenge.salt.length}, " +
                "serverNonceLen=${challenge.serverNonce.length}, startsWithFirstNonce=$startsWithFirstNonce, " +
                "password_type=$lastStatePasswordType"

        val scram = try {
            ScramSha256.computeClientProof(
                password = credentials.password,
                saltHex = challenge.salt,
                iterations = challenge.iterations,
                firstNonce = firstNonce,
                serverNonce = challenge.serverNonce
            )
        } catch (e: Exception) {
            throw RouterException(
                type = RouterErrorType.INVALID_RESPONSE,
                message = "[challenge_login] تعذّر حساب SCRAM من بيانات التحدي | password_type=$lastStatePasswordType | وسوم الرد: $safeChallengeTags",
                cause = e
            )
        }

        val authXml = HiLinkXmlParser.buildAuthLoginXml(
            username = credentials.username,
            clientProofHex = scram.clientProofHex,
            finalNonce = challenge.serverNonce
        )
        val (authCode, authBody) = postXmlRequest(
            credentials.host,
            "/api/user/authentication_login",
            authXml
        )

        val authErr = HiLinkXmlParser.parseErrorCode(authBody)
        if (authErr != null) {
            val base = mapHiLinkError(authErr)
            throw RouterException(
                type = base.type,
                message = "[authentication_login] ${base.message} | password_type=$lastStatePasswordType | $lastChallengeDiagnostic",
                errorCode = authErr,
                cause = base
            )
        }
        if (authCode !in 200..299) {
            throw RouterException(
                type = RouterErrorType.INVALID_RESPONSE,
                message = "[authentication_login] استجاب الراوتر بحالة HTTP $authCode | password_type=$lastStatePasswordType"
            )
        }

        val authMap = HiLinkXmlParser.parseFlatMap(authBody)
        val serverSig = authMap["serversignature"]
        if (!serverSig.isNullOrBlank() && !serverSig.equals(scram.expectedServerSignatureHex, ignoreCase = true)) {
            throw RouterException(
                type = RouterErrorType.INVALID_CREDENTIALS,
                message = "[authentication_login] تعذّر التحقق من توقيع الخادم الأمني (SCRAM) | password_type=$lastStatePasswordType"
            )
        }
        return true
    }

    private fun attemptLegacyLogin(credentials: RouterCredentials) {
        val token = nextTokenOrNull() ?: refreshSessionAndToken(credentials.host).let { nextTokenOrNull() ?: it }
        val encodedPass = ScramSha256.legacyEncodedPassword(
            username = credentials.username,
            password = credentials.password,
            verificationToken = token
        )
        val bodyXml = HiLinkXmlParser.buildLegacyLoginXml(credentials.username, encodedPass)
        val (code, body) = postXmlRequest(credentials.host, "/api/user/login", bodyXml, token)
        val err = HiLinkXmlParser.parseErrorCode(body)
        if (err != null) {
            val base = mapHiLinkError(err)
            throw RouterException(
                type = base.type,
                message = "[legacy_login] ${base.message} | password_type=$lastStatePasswordType",
                errorCode = err,
                cause = base
            )
        }
        if (code !in 200..299 || !HiLinkXmlParser.isOkResponse(body)) {
            throw RouterException(
                type = RouterErrorType.INVALID_CREDENTIALS,
                message = "[legacy_login] بيانات الدخول غير صحيحة أو طريقة المصادقة غير مدعومة | password_type=$lastStatePasswordType"
            )
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        val creds = currentCredentials
        if (creds != null) {
            runCatching {
                postXmlRequest(creds.host, "/api/user/logout", HiLinkXmlParser.buildLogoutXml())
            }
        }
        currentCredentials = null
        clearSession()
    }

    suspend fun rebootRouter() = withContext(Dispatchers.IO) {
        executeWithAutoRelogin { creds ->
            val xmlPayload = HiLinkXmlParser.buildRebootXml()
            val (code, body) = postXmlRequest(creds.host, "/api/device/control", xmlPayload)
            val errCode = HiLinkXmlParser.parseErrorCode(body)
            if (errCode != null) {
                throw mapHiLinkError(errCode)
            }
            if (code !in 200..299 || !HiLinkXmlParser.isOkResponse(body)) {
                throw RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = "رفض الراوتر أمر إعادة التشغيل (HTTP $code)."
                )
            }
            // Clear session tokens/cookies as the router will restart and invalidate them
            clearSession()
        }
    }

    suspend fun fetchDashboardSnapshot(): DashboardSnapshot = withContext(Dispatchers.IO) {
        executeWithAutoRelogin { creds ->
            val notes = mutableListOf<String>()
            val localIp = localNetworkHelper.getLocalIpv4Address()

            // 1. Network status + signal + operator
            val statusResult = fetchFirstWorkingGet(
                host = creds.host,
                endpoints = listOf(
                    "/api/monitoring/status",
                    "/api/monitoring/converged-status"
                )
            )
            val signalBody = runCatching {
                val (c, b) = getRequest(creds.host, "/api/device/signal")
                if (c in 200..299 && HiLinkXmlParser.parseErrorCode(b) == null) b else null
            }.getOrNull()
            val plmnBody = runCatching {
                val (c, b) = getRequest(creds.host, "/api/net/current-plmn")
                if (c in 200..299 && HiLinkXmlParser.parseErrorCode(b) == null) b else null
            }.getOrNull()

            val networkStatus: NetworkStatus = if (statusResult != null) {
                if (statusResult.usedFallback) {
                    notes.add("استُخدم المسار البديل للحالة: ${statusResult.endpoint}")
                }
                HiLinkXmlParser.parseNetworkStatus(statusResult.body, signalBody, plmnBody)
            } else {
                notes.add("تعذّر قراءة حالة الشبكة من الراوتر.")
                NetworkStatus()
            }

            // 2. Traffic statistics: prefer monthly stats, fall back to cumulative traffic-statistics
            val (traffic, trafficEndpoint) = fetchTrafficStats(creds.host, notes)

            // 3. MAC filter blacklist state
            val macFilterState = fetchMacFilterStateInternal(creds.host)
            if (macFilterState.usedFallbackEndpoint) {
                notes.add("استُخدم المسار البديل لفلترة MAC: ${macFilterState.endpointUsed}")
            }
            val blockedDevices = macFilterState.allBlockedDevices()
            val blockedMacSet = blockedDevices.map { it.macAddress }.toSet()

            // 4. Connected devices list with fallbacks
            val hostsResult = fetchFirstWorkingGet(
                host = creds.host,
                endpoints = listOf(
                    "/api/lan/HostInfo",
                    "/api/system/HostInfo",
                    "/api/dhcp/dhcp_host_info"
                ),
                throwOnAuthError = true
            )
            if (hostsResult?.usedFallback == true) {
                notes.add("استُخدم المسار البديل للأجهزة: ${hostsResult.endpoint}")
            }
            val connectedDevices = if (hostsResult != null) {
                HiLinkXmlParser.parseConnectedDevices(
                    body = hostsResult.body,
                    localDeviceIp = localIp,
                    blockedMacs = blockedMacSet
                )
            } else {
                notes.add("تعذّر قراءة قائمة الأجهزة المتصلة.")
                emptyList()
            }

            lastChallengeDiagnostic?.let { notes.add(0, it) }

            DashboardSnapshot(
                status = networkStatus,
                traffic = traffic,
                connectedDevices = connectedDevices,
                blockedDevices = blockedDevices,
                diagnostics = DiagnosticsInfo(
                    loginMode = loginModeLabel,
                    hostInfoEndpoint = hostsResult?.endpoint ?: "غير متاح",
                    macFilterEndpoint = macFilterState.endpointUsed,
                    statusEndpoint = statusResult?.endpoint ?: "غير متاح",
                    trafficEndpoint = trafficEndpoint,
                    localDeviceIp = localIp,
                    lastUpdatedEpochMs = System.currentTimeMillis(),
                    notes = notes
                )
            )
        }
    }

    suspend fun setDeviceBlocked(
        macAddress: String,
        hostName: String,
        block: Boolean
    ): DashboardSnapshot = withContext(Dispatchers.IO) {
        executeWithAutoRelogin { creds ->
            val cleanMac = macAddress.trim().uppercase()
            if (cleanMac.isBlank()) {
                throw RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = "عنوان MAC للجهاز غير صالح."
                )
            }

            val currentFilter = fetchMacFilterStateInternal(creds.host)
            val appliedSsidCount = if (currentFilter.ssidFilters.isNotEmpty()) {
                currentFilter.ssidFilters.size
            } else {
                1
            }
            val endpointsToTry = listOf(
                currentFilter.endpointUsed,
                if (currentFilter.endpointUsed.endsWith("-ex")) {
                    "/api/wlan/multi-macfilter-settings"
                } else {
                    "/api/wlan/multi-macfilter-settings-ex"
                }
            ).distinct()

            var lastError: RouterException? = null
            var succeeded = false
            var succeededEndpoint = ""

            for (endpoint in endpointsToTry) {
                val useNestedFormat = endpoint.endsWith("-ex") &&
                    currentFilter.ssidFilters.any { it.macSlotFormat == com.example.data.model.MacSlotFormat.INDEXED_LIST_EX }
                val payload = HiLinkXmlParser.buildUpdatedMacFilterXml(
                    currentState = currentFilter,
                    targetMac = cleanMac,
                    targetHostName = hostName,
                    block = block,
                    useExNestedFormat = useNestedFormat
                )

                val (code, body) = postXmlRequest(creds.host, endpoint, payload)
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                if (errCode == "125002" || errCode == "125003" || errCode == "100003") {
                    throw mapHiLinkError(errCode)
                }

                if (errCode == null && code in 200..299 && HiLinkXmlParser.isOkResponse(body)) {
                    // Re-read the blacklist from the router to confirm the change actually persisted
                    val verifiedState = fetchMacFilterStateInternal(creds.host)
                    val isNowBlocked = verifiedState.allBlockedDevices().any {
                        it.macAddress.equals(cleanMac, ignoreCase = true)
                    }
                    if (isNowBlocked == block) {
                        succeeded = true
                        succeededEndpoint = endpoint
                        break
                    } else {
                        val actionWord = if (block) "إضافة الجهاز إلى" else "إزالة الجهاز من"
                        lastError = RouterException(
                            type = RouterErrorType.API_ERROR,
                            message = "أرجع الراوتر OK لكن تعذّر تأكيد $actionWord قائمة الحظر بعد إعادة القراءة | endpoint=$endpoint | HTTP=$code | عدد SSID=$appliedSsidCount"
                        )
                    }
                } else if (errCode != null) {
                    val base = mapHiLinkError(errCode)
                    lastError = RouterException(
                        type = base.type,
                        message = "${base.message} | endpoint=$endpoint | كود=$errCode | HTTP=$code | عدد SSID=$appliedSsidCount",
                        errorCode = errCode,
                        cause = base
                    )
                } else {
                    lastError = RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "رفض الراوتر تعديل قائمة الحظر | endpoint=$endpoint | HTTP=$code | عدد SSID=$appliedSsidCount"
                    )
                }
            }

            if (!succeeded) {
                throw lastError ?: RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = "تعذّر تحديث قائمة الحظر | endpoints=${endpointsToTry.joinToString(", ")} | عدد SSID=$appliedSsidCount"
                )
            }

            fetchDashboardSnapshotInternal(creds).let { snapshot ->
                snapshot.copy(
                    diagnostics = snapshot.diagnostics.copy(
                        macFilterEndpoint = succeededEndpoint.ifBlank { snapshot.diagnostics.macFilterEndpoint }
                    )
                )
            }
        }
    }

    private fun fetchTrafficStats(host: String, notes: MutableList<String>): Pair<TrafficStats, String> {
        val monthBody = runCatching {
            val (c, b) = getRequest(host, "/api/monitoring/month-statistics")
            if (c in 200..299 && HiLinkXmlParser.parseErrorCode(b) == null) b else null
        }.getOrNull()
        if (monthBody != null) {
            val monthly = HiLinkXmlParser.parseMonthStatistics(monthBody)
            if (monthly.isAvailable) {
                return monthly to "/api/monitoring/month-statistics"
            }
        }

        val cumulativeBody = runCatching {
            val (c, b) = getRequest(host, "/api/monitoring/traffic-statistics")
            if (c in 200..299 && HiLinkXmlParser.parseErrorCode(b) == null) b else null
        }.getOrNull()
        if (cumulativeBody != null) {
            val cumulative = HiLinkXmlParser.parseTrafficStats(cumulativeBody)
            if (cumulative.isAvailable) {
                notes.add("إحصائيات الشهر غير متاحة، يُعرض الإجمالي المتراكم من /api/monitoring/traffic-statistics.")
                return cumulative to "/api/monitoring/traffic-statistics"
            }
        }

        notes.add("إحصائيات الاستهلاك غير متاحة في هذا الفيرموير.")
        return TrafficStats(isAvailable = false) to "غير متاح"
    }

    private fun fetchDashboardSnapshotInternal(creds: RouterCredentials): DashboardSnapshot {
        val localIp = localNetworkHelper.getLocalIpv4Address()
        val notes = mutableListOf<String>()

        val statusResult = fetchFirstWorkingGet(
            host = creds.host,
            endpoints = listOf("/api/monitoring/status", "/api/monitoring/converged-status")
        )
        val signalBody = runCatching {
            val (c, b) = getRequest(creds.host, "/api/device/signal")
            if (c in 200..299 && HiLinkXmlParser.parseErrorCode(b) == null) b else null
        }.getOrNull()
        val plmnBody = runCatching {
            val (c, b) = getRequest(creds.host, "/api/net/current-plmn")
            if (c in 200..299 && HiLinkXmlParser.parseErrorCode(b) == null) b else null
        }.getOrNull()
        val networkStatus = if (statusResult != null) {
            HiLinkXmlParser.parseNetworkStatus(statusResult.body, signalBody, plmnBody)
        } else NetworkStatus()

        val (traffic, trafficEndpoint) = fetchTrafficStats(creds.host, notes)

        val macFilterState = fetchMacFilterStateInternal(creds.host)
        val blockedDevices = macFilterState.allBlockedDevices()
        val blockedMacSet = blockedDevices.map { it.macAddress }.toSet()

        val hostsResult = fetchFirstWorkingGet(
            host = creds.host,
            endpoints = listOf("/api/lan/HostInfo", "/api/system/HostInfo", "/api/dhcp/dhcp_host_info"),
            throwOnAuthError = true
        )
        val connectedDevices = if (hostsResult != null) {
            HiLinkXmlParser.parseConnectedDevices(hostsResult.body, localIp, blockedMacSet)
        } else emptyList()

        lastChallengeDiagnostic?.let { notes.add(0, it) }

        return DashboardSnapshot(
            status = networkStatus,
            traffic = traffic,
            connectedDevices = connectedDevices,
            blockedDevices = blockedDevices,
            diagnostics = DiagnosticsInfo(
                loginMode = loginModeLabel,
                hostInfoEndpoint = hostsResult?.endpoint ?: "غير متاح",
                macFilterEndpoint = macFilterState.endpointUsed,
                statusEndpoint = statusResult?.endpoint ?: "غير متاح",
                trafficEndpoint = trafficEndpoint,
                localDeviceIp = localIp,
                lastUpdatedEpochMs = System.currentTimeMillis(),
                notes = notes
            )
        )
    }

    private fun fetchMacFilterStateInternal(host: String): MacFilterState {
        val result = fetchFirstWorkingGet(
            host = host,
            endpoints = listOf(
                "/api/wlan/multi-macfilter-settings-ex",
                "/api/wlan/multi-macfilter-settings"
            ),
            throwOnAuthError = true
        )
        return if (result != null) {
            HiLinkXmlParser.parseMacFilterState(
                xml = result.body,
                endpointUsed = result.endpoint,
                usedFallback = result.usedFallback
            )
        } else {
            MacFilterState(
                endpointUsed = "/api/wlan/multi-macfilter-settings",
                ssidFilters = emptyList(),
                usedFallbackEndpoint = true
            )
        }
    }

    private data class EndpointResponse(
        val endpoint: String,
        val body: String,
        val usedFallback: Boolean
    )

    private fun fetchFirstWorkingGet(
        host: String,
        endpoints: List<String>,
        throwOnAuthError: Boolean = false
    ): EndpointResponse? {
        endpoints.forEachIndexed { index, endpoint ->
            val (code, body) = getRequest(host, endpoint)
            val errCode = HiLinkXmlParser.parseErrorCode(body)
            if (errCode != null) {
                if (throwOnAuthError && isAuthOrSessionError(errCode)) {
                    throw mapHiLinkError(errCode)
                }
                return@forEachIndexed
            }
            if (code in 200..299 && body.isNotBlank()) {
                return EndpointResponse(endpoint, body, usedFallback = index > 0)
            }
        }
        return null
    }

    private fun isAuthOrSessionError(code: String): Boolean {
        return code == "100003" || code == "125001" || code == "125002" || code == "125003"
    }

    /**
     * Retries once after silent re-login if the router returns a session/token/auth expiry error.
     */
    private suspend fun <T> executeWithAutoRelogin(
        block: (RouterCredentials) -> T
    ): T {
        val creds = currentCredentials ?: throw RouterException(
            type = RouterErrorType.SESSION_EXPIRED,
            message = "انتهت الجلسة. يرجى تسجيل الدخول مجددًا."
        )
        ensureLocalWifiReady(creds.host)

        return try {
            block(creds)
        } catch (e: RouterException) {
            val shouldRelogin = e.type == RouterErrorType.SESSION_EXPIRED ||
                e.type == RouterErrorType.TOKEN_ERROR ||
                e.type == RouterErrorType.UNAUTHORIZED
            if (!shouldRelogin) throw e

            authMutex.withLock {
                loginInternal(creds)
            }
            // Retry exactly once after fresh login
            block(creds)
        }
    }

    private fun mapHiLinkError(code: String): RouterException {
        return when (code) {
            "100003" -> RouterException(
                type = RouterErrorType.UNAUTHORIZED,
                message = "غير مصرح بتنفيذ الطلب (100003). انتهت الجلسة أو ليس لديك صلاحية.",
                errorCode = code
            )
            "108002" -> RouterException(
                type = RouterErrorType.INVALID_CREDENTIALS,
                message = "اسم المستخدم أو كلمة المرور غير صحيحة (108002).",
                errorCode = code
            )
            "108003" -> RouterException(
                type = RouterErrorType.INVALID_CREDENTIALS,
                message = "كلمة المرور غير صحيحة (108003).",
                errorCode = code
            )
            "108006" -> RouterException(
                type = RouterErrorType.INVALID_CREDENTIALS,
                message = "اسم المستخدم أو كلمة المرور غير صحيحة (108006).",
                errorCode = code
            )
            "108007" -> RouterException(
                type = RouterErrorType.TOO_MANY_ATTEMPTS,
                message = "تم تجاوز عدد محاولات الدخول المسموح (108007). انتظر قليلًا ثم أعد المحاولة.",
                errorCode = code
            )
            "125001", "125002", "125003" -> RouterException(
                type = RouterErrorType.SESSION_EXPIRED,
                message = "انتهت صلاحية الجلسة أو رمز التحقق ($code).",
                errorCode = code
            )
            else -> RouterException(
                type = RouterErrorType.API_ERROR,
                message = "أرجع الراوتر رمز خطأ ($code).",
                errorCode = code
            )
        }
    }
}
