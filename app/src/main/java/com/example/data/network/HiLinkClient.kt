package com.example.data.network

import com.example.data.model.DashboardSnapshot
import com.example.data.model.DiagnosticsInfo
import com.example.data.model.MacFilterState
import com.example.data.model.NetworkStatus
import com.example.data.model.RouterCredentials
import com.example.data.model.RouterErrorType
import com.example.data.model.RouterException
import com.example.data.model.SsidMacFilter
import com.example.data.model.TrafficStats
import com.example.data.model.WifiBand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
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
    private val operationMutex = Mutex()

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
        .protocols(listOf(Protocol.HTTP_1_1))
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

    private fun getRequest(host: String, path: String, token: String? = peekTokenOrNull()): Pair<Int, String> {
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
        token: String? = nextTokenOrNull(),
        extraHeaders: Map<String, String> = emptyMap()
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
        extraHeaders.forEach { (key, value) ->
            builder.header(key, value)
        }
        return executeRaw(builder.build())
    }

    private fun isBrokenPipe(e: Throwable): Boolean {
        var current: Throwable? = e
        while (current != null) {
            val msg = current.message
            if (msg != null && msg.contains("broken pipe", ignoreCase = true)) {
                return true
            }
            current = current.cause
        }
        return false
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

    /**
     * Fetches a fresh verification token from /api/webserver/SesTokInfo
     * while preserving the active CookieJar session cookies.
     */
    private fun fetchFreshSesTokToken(host: String): String {
        val (code, body) = getRequest(host, "/api/webserver/SesTokInfo", token = null)
        val errCode = HiLinkXmlParser.parseErrorCode(body)
        if (errCode != null && isAuthOrSessionError(errCode)) {
            throw mapHiLinkError(errCode)
        }
        if (code in 200..299 && errCode == null) {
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
                    return info.tokInfo
                }
            }
        }
        peekTokenOrNull()?.let { return it }
        throw RouterException(
            type = RouterErrorType.TOKEN_ERROR,
            message = "تعذّر الحصول على رمز تحقق جديد من SesTokInfo (HTTP $code)."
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
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                val freshToken = fetchFreshSesTokToken(creds.host)
                val xmlPayload = HiLinkXmlParser.buildRebootXml()
                val (code, body) = postXmlRequest(
                    host = creds.host,
                    path = "/api/device/control",
                    xmlBody = xmlPayload,
                    token = freshToken
                )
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
    }

    suspend fun fetchDashboardSnapshot(): DashboardSnapshot = withContext(Dispatchers.IO) {
        operationMutex.withLock {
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
            val macFilterState = fetchMacFilterStateInternal(creds.host, notes = notes)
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
    }

    private fun formatExceptionDetail(e: Throwable): String {
        val root = e.cause ?: e
        val msg = root.message?.trim().takeUnless { it.isNullOrBlank() } ?: "بدون رسالة"
        return "${root.javaClass.simpleName}: $msg"
    }

    private fun buildMacStageError(
        stage: String,
        endpoint: String,
        httpCode: Int?,
        errorCode: String?,
        detail: String,
        ssidCount: Int? = null,
        ssidIndex: String? = null,
        payloadBytes: Int? = null
    ): String {
        val parts = mutableListOf(
            "فشل الحظر [$stage]",
            "endpoint=$endpoint"
        )
        if (httpCode != null) parts.add("HTTP=$httpCode")
        if (!errorCode.isNullOrBlank()) parts.add("كود=$errorCode")
        if (!ssidIndex.isNullOrBlank()) parts.add("SSID=$ssidIndex")
        if (payloadBytes != null) parts.add("حجم الطلب=${payloadBytes} بايت")
        if (ssidCount != null) parts.add("عدد SSID=$ssidCount")
        parts.add(detail)
        return parts.joinToString(" | ")
    }

    private fun formatMacFilterDiagnostic(state: MacFilterState, cleanMac: String): String {
        val ssidSummary = if (state.ssidFilters.isEmpty()) {
            "لا توجد شبكات SSID"
        } else {
            state.ssidFilters.joinToString("، ") { s ->
                "SSID${s.index}(status=${s.status}, مدخلات=${s.entries.size})"
            }
        }
        val matchingSsids = state.ssidFilters
            .filter { s -> s.entries.any { it.macAddress.equals(cleanMac, ignoreCase = true) } }
            .map { it.index }
        val macPresence = if (matchingSsids.isNotEmpty()) {
            "MAC موجود في: SSID ${matchingSsids.joinToString(",")}"
        } else {
            "MAC غير موجود في أي SSID"
        }
        return "الحالة المعاد قراءتها: [$ssidSummary] | $macPresence"
    }

    private fun selectSingleTargetSsid(
        filter: MacFilterState,
        cleanMac: String,
        block: Boolean,
        targetSsid: String?,
        targetBand: WifiBand?,
        targetSsidIndices: List<String>
    ): SsidMacFilter {
        val ssids = filter.ssidFilters
        val cleanTarget = targetSsid?.trim().orEmpty()

        // When unblocking, prefer an SSID that actually contains the target MAC
        if (!block) {
            val containing = ssids.filter { ssid ->
                ssid.entries.any { it.macAddress.equals(cleanMac, ignoreCase = true) }
            }
            if (containing.isNotEmpty()) {
                val exact = containing.firstOrNull { ssid ->
                    (cleanTarget.isNotEmpty() && (ssid.index == cleanTarget || ssid.ssidName?.equals(cleanTarget, ignoreCase = true) == true)) ||
                        targetSsidIndices.contains(ssid.index)
                }
                return exact ?: containing.first()
            }
        }

        // 1. Direct match by SSID index or SSID name if provided by HostInfo
        if (cleanTarget.isNotEmpty()) {
            ssids.firstOrNull { it.index == cleanTarget }?.let { return it }
            ssids.firstOrNull { it.ssidName?.equals(cleanTarget, ignoreCase = true) == true }?.let { return it }
        }
        if (targetSsidIndices.isNotEmpty()) {
            ssids.firstOrNull { targetSsidIndices.contains(it.index) }?.let { return it }
        }

        // 2. Match by device Wi-Fi band against SSID metadata (or typical 2.4=0 / 5G=1 indices)
        val ssidText: (SsidMacFilter) -> String = { s ->
            buildString {
                append(s.ssidName.orEmpty()).append(' ')
                s.extraFields.values.forEach { append(it).append(' ') }
            }.lowercase()
        }
        when (targetBand) {
            WifiBand.BAND_5_GHZ -> {
                ssids.firstOrNull { s ->
                    val txt = ssidText(s)
                    txt.contains("5ghz") || txt.contains("5.0") || txt.contains("5g")
                }?.let { return it }
                ssids.firstOrNull { it.index == "1" }?.let { return it }
                ssids.firstOrNull { it.index == "4" || it.index == "5" }?.let { return it }
            }
            WifiBand.BAND_24_GHZ -> {
                ssids.firstOrNull { s ->
                    val txt = ssidText(s)
                    txt.contains("2.4") || txt.contains("24g") || txt.contains("2g")
                }?.let { return it }
                ssids.firstOrNull { it.index == "0" }?.let { return it }
            }
            else -> Unit
        }

        // 3. Fallback: first SSID already in blacklist mode (status=2), else first available SSID
        return ssids.firstOrNull { it.status == 2 } ?: ssids.first()
    }

    private suspend fun attemptReloginAndReadMacFilter(
        creds: RouterCredentials,
        cleanMac: String,
        expectedBlocked: Boolean
    ): Pair<Boolean?, String?> {
        delay(2_000)
        return try {
            authMutex.withLock {
                loginInternal(creds)
            }
            val verifiedState = fetchMacFilterStateInternal(creds.host, throwOnReadFailure = true)
            val isNowBlocked = verifiedState.allBlockedDevices().any {
                it.macAddress.equals(cleanMac, ignoreCase = true)
            }
            (isNowBlocked == expectedBlocked) to null
        } catch (verifyErr: RouterException) {
            null to formatExceptionDetail(verifyErr)
        } catch (verifyErr: Exception) {
            null to formatExceptionDetail(verifyErr)
        }
    }

    suspend fun setDeviceBlocked(
        macAddress: String,
        hostName: String,
        block: Boolean,
        targetSsid: String? = null,
        targetBand: WifiBand? = null,
        targetSsidIndices: List<String> = emptyList(),
        onBeforeSendPayload: ((ssidIndex: String, payloadBytes: Int, rawBytes: Int) -> Unit)? = null
    ): DashboardSnapshot = withContext(Dispatchers.IO) {
        operationMutex.withLock {
        val creds = currentCredentials ?: throw RouterException(
            type = RouterErrorType.SESSION_EXPIRED,
            message = "انتهت الجلسة. يرجى تسجيل الدخول مجددًا.",
            reloginFailed = true
        )
        ensureLocalWifiReady(creds.host)

        val cleanMac = macAddress.trim().uppercase()
        if (cleanMac.isBlank()) {
            throw RouterException(
                type = RouterErrorType.API_ERROR,
                message = "عنوان MAC للجهاز غير صالح."
            )
        }

        // Allow one automatic relogin retry on session/token/auth errors
        var didReloginRetry = false
        while (true) {
            var endpoint = MAC_FILTER_EX_ENDPOINT
            var appliedSsidCount: Int? = null
            var selectedSsidIndex: String? = null
            var payloadBytes: Int? = null
            var lastHttpCode: Int? = null
            var lastErrCode: String? = null
            var verifiedAfterDropNote: String? = null
            var payloadSizeNote: String? = null

            // Stage 1: Read current MAC filter state
            var currentFilter: MacFilterState = try {
                fetchMacFilterStateInternal(creds.host, throwOnReadFailure = true)
            } catch (e: RouterException) {
                val shouldRelogin = !didReloginRetry && (
                    e.type == RouterErrorType.SESSION_EXPIRED ||
                        e.type == RouterErrorType.TOKEN_ERROR ||
                        e.type == RouterErrorType.UNAUTHORIZED
                    )
                if (shouldRelogin) {
                    didReloginRetry = true
                    try {
                        authMutex.withLock { loginInternal(creds) }
                    } catch (reloginErr: RouterException) {
                        throw RouterException(
                            type = reloginErr.type,
                            message = buildMacStageError(
                                stage = "القراءة (إعادة الدخول)",
                                endpoint = endpoint,
                                httpCode = null,
                                errorCode = reloginErr.errorCode,
                                detail = formatExceptionDetail(reloginErr)
                            ),
                            errorCode = reloginErr.errorCode,
                            cause = reloginErr,
                            reloginFailed = true
                        )
                    }
                    continue
                }
                throw RouterException(
                    type = e.type,
                    message = buildMacStageError(
                        stage = "القراءة",
                        endpoint = endpoint,
                        httpCode = null,
                        errorCode = e.errorCode,
                        detail = formatExceptionDetail(e)
                    ),
                    errorCode = e.errorCode,
                    cause = e
                )
            }

            endpoint = currentFilter.endpointUsed
            if (currentFilter.ssidFilters.isEmpty()) {
                throw RouterException(
                    type = RouterErrorType.INVALID_RESPONSE,
                    message = buildMacStageError(
                        stage = "القراءة",
                        endpoint = endpoint,
                        httpCode = null,
                        errorCode = null,
                        detail = currentFilter.parseError ?: "لم يتم العثور على شبكات SSID في رد قائمة الحظر"
                    )
                )
            }

            // Stage 2: Send MAC filter update for ONE target SSID only (POST)
            // Strictly match body format to endpoint:
            // - MAC_FILTER_LEGACY_ENDPOINT (/api/wlan/multi-macfilter-settings) ALWAYS receives legacy flat WifiMacFilterMac0..N / wifihostname0..N XML.
            // - MAC_FILTER_EX_ENDPOINT (/api/wlan/multi-macfilter-settings-ex) ALWAYS receives patched raw -ex XML.
            var sendSucceeded = false
            var verifyAlreadyDone = false
            var lastSendException: RouterException? = null
            var lastLegacySlotCount: Int? = null
            val initialExFilter = if (currentFilter.endpointUsed == MAC_FILTER_EX_ENDPOINT &&
                HiLinkXmlParser.isExMacFilterXml(currentFilter.rawXml)
            ) {
                currentFilter
            } else null

            // On block: use single-device endpoint /api/wlan/mac-filter strictly (no fallback to old endpoints on error).
            // On unblock: keep existing multi-macfilter endpoints.
            val endpointsToTry = if (block) {
                listOf(MAC_FILTER_SINGLE_ENDPOINT)
            } else {
                listOf(MAC_FILTER_LEGACY_ENDPOINT, MAC_FILTER_EX_ENDPOINT)
            }

            var triggerReloginRetry = false
            for ((idx, targetEndpoint) in endpointsToTry.withIndex()) {
                if (idx > 0 && lastHttpCode != 404 && lastHttpCode != 405) break

                endpoint = targetEndpoint
                val selectedBaseTarget = if (targetEndpoint == MAC_FILTER_SINGLE_ENDPOINT) {
                    null
                } else {
                    selectSingleTargetSsid(
                        filter = currentFilter,
                        cleanMac = cleanMac,
                        block = block,
                        targetSsid = targetSsid,
                        targetBand = targetBand,
                        targetSsidIndices = targetSsidIndices
                    )
                }
                selectedSsidIndex = selectedBaseTarget?.index
                appliedSsidCount = if (targetEndpoint == MAC_FILTER_SINGLE_ENDPOINT) null else 1

                val payload: String
                val rawBytes: Int

                if (targetEndpoint == MAC_FILTER_SINGLE_ENDPOINT) {
                    payload = HiLinkXmlParser.buildSingleMacFilterXml(
                        targetHostName = hostName,
                        targetMac = cleanMac
                    )
                    rawBytes = payload.toByteArray(Charsets.UTF_8).size
                } else if (targetEndpoint == MAC_FILTER_LEGACY_ENDPOINT) {
                    val baseSsid = selectedBaseTarget!!
                    // Read legacy endpoint first when Stage 1 came from -ex so we preserve exact slot count and existing entries
                    val legacyState: MacFilterState? = if (currentFilter.endpointUsed == MAC_FILTER_LEGACY_ENDPOINT) {
                        currentFilter
                    } else {
                        val (legCode, legBody) = runCatching {
                            getRequest(creds.host, MAC_FILTER_LEGACY_ENDPOINT)
                        }.getOrElse { 0 to "" }
                        val legErrCode = HiLinkXmlParser.parseErrorCode(legBody)
                        if (legErrCode != null && isAuthOrSessionError(legErrCode)) {
                            if (!didReloginRetry) {
                                triggerReloginRetry = true
                                break
                            }
                            throw mapHiLinkError(legErrCode)
                        }
                        if (legCode == 404 || legCode == 405) {
                            lastHttpCode = legCode
                            lastErrCode = legErrCode
                            continue
                        }
                        if (legErrCode == null && legCode in 200..299 && legBody.isNotBlank() &&
                            !HiLinkXmlParser.isExMacFilterXml(legBody)
                        ) {
                            HiLinkXmlParser.parseMacFilterState(
                                xml = legBody,
                                endpointUsed = MAC_FILTER_LEGACY_ENDPOINT,
                                usedFallback = false
                            )
                        } else null
                    }

                    val legacySsid = legacyState?.ssidFilters?.firstOrNull { it.index == baseSsid.index }
                    val mergedEntries = (
                        (legacySsid?.entries.orEmpty()) + baseSsid.entries
                        ).distinctBy { it.macAddress.uppercase() }
                    val targetForLegacy = (legacySsid ?: baseSsid).copy(
                        index = baseSsid.index,
                        entries = mergedEntries
                    )
                    lastLegacySlotCount = maxOf(legacySsid?.macSlotCount ?: 0, baseSsid.macSlotCount)
                        .takeIf { it > 0 }
                    payload = HiLinkXmlParser.buildLegacySingleSsidMacFilterXml(
                        ssid = targetForLegacy,
                        targetMac = cleanMac,
                        targetHostName = hostName,
                        block = block,
                        slotCountOverride = lastLegacySlotCount
                    )
                    rawBytes = legacyState?.rawXml?.toByteArray(Charsets.UTF_8)?.size
                        ?: currentFilter.rawXml.toByteArray(Charsets.UTF_8).size
                    // Hard guard: never send -ex <macfilters> body to legacy endpoint
                    if (HiLinkXmlParser.isExMacFilterXml(payload)) {
                        throw RouterException(
                            type = RouterErrorType.INVALID_RESPONSE,
                            message = buildMacStageError(
                                stage = "بناء الطلب",
                                endpoint = endpoint,
                                httpCode = lastHttpCode,
                                errorCode = lastErrCode,
                                detail = "أُلغي الإرسال لمنع إرسال صيغة -ex للمسار العادي.",
                                ssidIndex = selectedSsidIndex
                            )
                        )
                    }
                } else {
                    // MAC_FILTER_EX_ENDPOINT: strictly require raw -ex XML (never send legacy body to -ex)
                    val baseSsid = selectedBaseTarget!!
                    val exFilter = initialExFilter ?: run {
                        val exRead = runCatching {
                            fetchMacFilterSingleEndpoint(creds.host, MAC_FILTER_EX_ENDPOINT)
                        }.getOrNull()
                        if (exRead != null && HiLinkXmlParser.isExMacFilterXml(exRead.body)) {
                            HiLinkXmlParser.parseMacFilterState(
                                xml = exRead.body,
                                endpointUsed = MAC_FILTER_EX_ENDPOINT,
                                usedFallback = false
                            )
                        } else null
                    }
                    val exRaw = exFilter?.rawXml.orEmpty()
                    if (exRaw.isBlank() || !HiLinkXmlParser.isExMacFilterXml(exRaw)) {
                        throw RouterException(
                            type = RouterErrorType.INVALID_RESPONSE,
                            message = buildMacStageError(
                                stage = "بناء الطلب",
                                endpoint = endpoint,
                                httpCode = lastHttpCode,
                                errorCode = lastErrCode,
                                detail = "صيغة -ex الأصلية غير متاحة، أُلغي الإرسال لمنع إرسال صيغة خاطئة إلى مسار -ex.",
                                ssidIndex = selectedSsidIndex
                            )
                        )
                    }
                    payload = HiLinkXmlParser.patchRawMacFilterXml(
                        rawXml = exRaw,
                        targetSsidIndex = baseSsid.index,
                        targetMac = cleanMac,
                        targetHostName = hostName,
                        block = block
                    )
                    rawBytes = exRaw.toByteArray(Charsets.UTF_8).size
                }

                payloadBytes = payload.toByteArray(Charsets.UTF_8).size
                val targetLabel = selectedSsidIndex ?: "mac-filter"
                payloadSizeNote = "حجم جسم طلب الحظر ($endpoint | $targetLabel): $payloadBytes بايت (الأصلي: $rawBytes بايت)"
                onBeforeSendPayload?.invoke(targetLabel, payloadBytes, rawBytes)

                val token = try {
                    fetchFreshSesTokToken(creds.host)
                } catch (e: RouterException) {
                    val shouldRelogin = !didReloginRetry && (
                        e.type == RouterErrorType.SESSION_EXPIRED ||
                            e.type == RouterErrorType.TOKEN_ERROR ||
                            e.type == RouterErrorType.UNAUTHORIZED
                        )
                    if (shouldRelogin) {
                        triggerReloginRetry = true
                        break
                    }
                    throw RouterException(
                        type = e.type,
                        message = buildMacStageError(
                            stage = "الإرسال (جلب التوكن)",
                            endpoint = endpoint,
                            httpCode = null,
                            errorCode = e.errorCode,
                            detail = formatExceptionDetail(e),
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        ),
                        errorCode = e.errorCode,
                        cause = e
                    )
                }

                val origin = baseUrl(creds.host)
                val macHeaders = mapOf(
                    "Referer" to "$origin/",
                    "Origin" to origin,
                    "Connection" to "close"
                )

                val sendResult = try {
                    try {
                        postXmlRequest(creds.host, endpoint, payload, token = token, extraHeaders = macHeaders)
                    } catch (firstErr: RouterException) {
                        if (!isBrokenPipe(firstErr)) throw firstErr
                        client.connectionPool.evictAll()
                        delay(700L)
                        val freshRetryToken = fetchFreshSesTokToken(creds.host)
                        val retryRes = postXmlRequest(
                            host = creds.host,
                            path = endpoint,
                            xmlBody = payload,
                            token = freshRetryToken,
                            extraHeaders = macHeaders
                        )
                        verifiedAfterDropNote = "أُعيد إرسال طلب الحظر بعد Broken pipe ونجح بعد تفريغ مجمع الاتصالات."
                        retryRes
                    }
                } catch (e: RouterException) {
                    lastSendException = e
                    // If connection dropped after sending, router may have applied it while bouncing Wi-Fi.
                    // Re-login and re-read the blacklist BEFORE declaring failure.
                    if (e.type == RouterErrorType.ROUTER_UNREACHABLE || e.type == RouterErrorType.NOT_ON_WIFI) {
                        val (confirmed, verifyErr) = attemptReloginAndReadMacFilter(
                            creds = creds,
                            cleanMac = cleanMac,
                            expectedBlocked = block
                        )
                        if (confirmed == true) {
                            sendSucceeded = true
                            verifyAlreadyDone = true
                            verifiedAfterDropNote = "انقطع الاتصال أثناء تطبيق الحظر ثم تأكد التغيير بعد إعادة الدخول والقراءة."
                            break
                        } else if (confirmed == false) {
                            throw RouterException(
                                type = e.type,
                                message = buildMacStageError(
                                    stage = "الإرسال ثم إعادة القراءة للتأكد",
                                    endpoint = endpoint,
                                    httpCode = null,
                                    errorCode = e.errorCode,
                                    detail = "${formatExceptionDetail(e)} | بعد إعادة الدخول لم يتغير وجود الجهاز في قائمة الحظر",
                                    ssidCount = appliedSsidCount,
                                    ssidIndex = selectedSsidIndex,
                                    payloadBytes = payloadBytes
                                ),
                                errorCode = e.errorCode,
                                cause = e
                            )
                        } else {
                            throw RouterException(
                                type = e.type,
                                message = buildMacStageError(
                                    stage = "الإرسال ثم إعادة القراءة للتأكد",
                                    endpoint = endpoint,
                                    httpCode = null,
                                    errorCode = e.errorCode,
                                    detail = "خطأ الإرسال: ${formatExceptionDetail(e)} | خطأ التحقق: ${verifyErr ?: "غير معروف"}",
                                    ssidCount = appliedSsidCount,
                                    ssidIndex = selectedSsidIndex,
                                    payloadBytes = payloadBytes
                                ),
                                errorCode = e.errorCode,
                                cause = e
                            )
                        }
                    }
                    throw RouterException(
                        type = e.type,
                        message = buildMacStageError(
                            stage = "الإرسال",
                            endpoint = endpoint,
                            httpCode = null,
                            errorCode = e.errorCode,
                            detail = formatExceptionDetail(e),
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        ),
                        errorCode = e.errorCode,
                        cause = e
                    )
                }

                val code = sendResult.first
                val body = sendResult.second
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                lastHttpCode = code
                lastErrCode = errCode

                if (errCode == "125002" || errCode == "125003" || errCode == "100003") {
                    if (!didReloginRetry) {
                        triggerReloginRetry = true
                        break
                    }
                    val base = mapHiLinkError(errCode)
                    throw RouterException(
                        type = base.type,
                        message = buildMacStageError(
                            stage = "الإرسال",
                            endpoint = endpoint,
                            httpCode = code,
                            errorCode = errCode,
                            detail = base.message,
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        ),
                        errorCode = errCode,
                        cause = base
                    )
                }

                if (errCode == null && code in 200..299 && HiLinkXmlParser.isOkResponse(body)) {
                    sendSucceeded = true
                    break
                }

                if (endpoint == MAC_FILTER_EX_ENDPOINT && (code == 404 || code == 405)) {
                    continue
                }

                if (errCode != null) {
                    val base = mapHiLinkError(errCode)
                    throw RouterException(
                        type = base.type,
                        message = buildMacStageError(
                            stage = "الإرسال",
                            endpoint = endpoint,
                            httpCode = code,
                            errorCode = errCode,
                            detail = base.message,
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        ),
                        errorCode = errCode,
                        cause = base
                    )
                } else {
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = buildMacStageError(
                            stage = "الإرسال",
                            endpoint = endpoint,
                            httpCode = code,
                            errorCode = null,
                            detail = "رفض الراوتر تعديل قائمة الحظر",
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        )
                    )
                }
            }

            if (triggerReloginRetry) {
                didReloginRetry = true
                try {
                    authMutex.withLock { loginInternal(creds) }
                } catch (reloginErr: RouterException) {
                    throw RouterException(
                        type = reloginErr.type,
                        message = buildMacStageError(
                            stage = "الإرسال (إعادة الدخول)",
                            endpoint = endpoint,
                            httpCode = lastHttpCode,
                            errorCode = reloginErr.errorCode,
                            detail = formatExceptionDetail(reloginErr),
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        ),
                        errorCode = reloginErr.errorCode,
                        cause = reloginErr,
                        reloginFailed = true
                    )
                }
                continue
            }

            if (!sendSucceeded) {
                throw RouterException(
                    type = lastSendException?.type ?: RouterErrorType.API_ERROR,
                    message = buildMacStageError(
                        stage = "الإرسال",
                        endpoint = endpoint,
                        httpCode = lastHttpCode,
                        errorCode = lastErrCode,
                        detail = lastSendException?.let { formatExceptionDetail(it) } ?: "لم ينجح الإرسال",
                        ssidCount = appliedSsidCount,
                        ssidIndex = selectedSsidIndex,
                        payloadBytes = payloadBytes
                    ),
                    errorCode = lastErrCode,
                    cause = lastSendException
                )
            }

            // Stage 3: Wait 2 seconds after OK, then re-read blacklist from router to verify persistence
            var forceStatus2Note: String? = null
            if (!verifyAlreadyDone) {
                delay(2_000L)
                var verifiedState: MacFilterState? = null
                var isNowBlocked: Boolean = try {
                    val readState = if (endpoint == MAC_FILTER_SINGLE_ENDPOINT) {
                        val exResp = fetchMacFilterSingleEndpoint(creds.host, MAC_FILTER_EX_ENDPOINT)
                            ?: throw RouterException(
                                type = RouterErrorType.API_ERROR,
                                message = "تعذّر إعادة قراءة قائمة الحظر من $MAC_FILTER_EX_ENDPOINT"
                            )
                        HiLinkXmlParser.parseMacFilterState(
                            xml = exResp.body,
                            endpointUsed = MAC_FILTER_EX_ENDPOINT,
                            usedFallback = false
                        )
                    } else {
                        fetchMacFilterStateInternal(creds.host, throwOnReadFailure = true)
                    }
                    verifiedState = readState
                    readState.allBlockedDevices().any {
                        it.macAddress.equals(cleanMac, ignoreCase = true)
                    }
                } catch (verifyErr: RouterException) {
                    val (confirmed, retryErr) = attemptReloginAndReadMacFilter(
                        creds = creds,
                        cleanMac = cleanMac,
                        expectedBlocked = block
                    )
                    confirmed ?: throw RouterException(
                        type = verifyErr.type,
                        message = buildMacStageError(
                            stage = "إعادة القراءة للتأكد",
                            endpoint = endpoint,
                            httpCode = lastHttpCode,
                            errorCode = verifyErr.errorCode,
                            detail = "${formatExceptionDetail(verifyErr)} | بعد إعادة الدخول: ${retryErr ?: "غير معروف"}",
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        ),
                        errorCode = verifyErr.errorCode,
                        cause = verifyErr
                    )
                }

                // If target SSID's WifiMacFilterStatus is not 2 on block, retry once explicitly setting it to 2
                // using the EXACT XML format matching the endpoint (never fall back from mac-filter to old endpoints).
                val targetSsidAfterRead = verifiedState?.ssidFilters?.firstOrNull { it.index == selectedSsidIndex }
                var retryDetail: String? = null
                if (endpoint != MAC_FILTER_SINGLE_ENDPOINT &&
                    block && verifiedState != null && targetSsidAfterRead != null &&
                    targetSsidAfterRead.status != MacFilterState.BLACKLIST_STATUS &&
                    !selectedSsidIndex.isNullOrBlank()
                ) {
                    val patchedRetry: String? = if (endpoint == MAC_FILTER_LEGACY_ENDPOINT) {
                        val legacyRetrySsid = targetSsidAfterRead.copy(status = MacFilterState.BLACKLIST_STATUS)
                        HiLinkXmlParser.buildLegacySingleSsidMacFilterXml(
                            ssid = legacyRetrySsid,
                            targetMac = cleanMac,
                            targetHostName = hostName,
                            block = true,
                            slotCountOverride = lastLegacySlotCount
                        ).takeUnless { HiLinkXmlParser.isExMacFilterXml(it) }
                    } else {
                        val rawForRetry = verifiedState.rawXml.takeIf { HiLinkXmlParser.isExMacFilterXml(it) }
                            ?: currentFilter.rawXml.takeIf { HiLinkXmlParser.isExMacFilterXml(it) }
                        if (!rawForRetry.isNullOrBlank()) {
                            HiLinkXmlParser.patchRawMacFilterXml(
                                rawXml = rawForRetry,
                                targetSsidIndex = selectedSsidIndex,
                                targetMac = cleanMac,
                                targetHostName = hostName,
                                block = true
                            )
                        } else null
                    }
                    if (!patchedRetry.isNullOrBlank()) {
                        val origin = baseUrl(creds.host)
                        val macHeaders = mapOf(
                            "Referer" to "$origin/",
                            "Origin" to origin,
                            "Connection" to "close"
                        )
                        try {
                            val retryToken = fetchFreshSesTokToken(creds.host)
                            val (retryCode, retryBody) = try {
                                postXmlRequest(
                                    host = creds.host,
                                    path = endpoint,
                                    xmlBody = patchedRetry,
                                    token = retryToken,
                                    extraHeaders = macHeaders
                                )
                            } catch (bpErr: RouterException) {
                                if (!isBrokenPipe(bpErr)) throw bpErr
                                client.connectionPool.evictAll()
                                delay(700L)
                                val bpToken = fetchFreshSesTokToken(creds.host)
                                postXmlRequest(
                                    host = creds.host,
                                    path = endpoint,
                                    xmlBody = patchedRetry,
                                    token = bpToken,
                                    extraHeaders = macHeaders
                                )
                            }
                            val retryErrCode = HiLinkXmlParser.parseErrorCode(retryBody)
                            lastHttpCode = retryCode
                            lastErrCode = retryErrCode
                            retryDetail = "إعادة الإرسال بضبط status=2 صراحة (بدل ${targetSsidAfterRead.status}): HTTP=$retryCode${retryErrCode?.let { ", كود=$it" } ?: ""}"
                            delay(2_000L)
                            val reReadState = fetchMacFilterStateInternal(creds.host, throwOnReadFailure = true)
                            verifiedState = reReadState
                            isNowBlocked = reReadState.allBlockedDevices().any {
                                it.macAddress.equals(cleanMac, ignoreCase = true)
                            }
                            forceStatus2Note = retryDetail
                        } catch (retryEx: Exception) {
                            retryDetail = "فشلت إعادة الإرسال بضبط status=2 صراحة (بدل ${targetSsidAfterRead.status}): ${formatExceptionDetail(retryEx)}"
                        }
                    }
                }

                if (isNowBlocked != block) {
                    val actionWord = if (block) "إضافة الجهاز إلى" else "إزالة الجهاز من"
                    val diagSummary = verifiedState?.let { formatMacFilterDiagnostic(it, cleanMac) }
                        ?: "تعذّر تحليل الرد المعاد قراءته"
                    val fullDetail = buildString {
                        append("أرجع الراوتر OK لكن تعذّر تأكيد $actionWord قائمة الحظر")
                        if (!retryDetail.isNullOrBlank()) {
                            append(" | ").append(retryDetail)
                        }
                        append(" | ").append(diagSummary)
                    }
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = buildMacStageError(
                            stage = "إعادة القراءة للتأكد",
                            endpoint = endpoint,
                            httpCode = lastHttpCode,
                            errorCode = lastErrCode,
                            detail = fullDetail,
                            ssidCount = appliedSsidCount,
                            ssidIndex = selectedSsidIndex,
                            payloadBytes = payloadBytes
                        )
                    )
                }
            }

            val snapshot = fetchDashboardSnapshotInternal(creds)
            val preNotes = listOfNotNull(payloadSizeNote, verifiedAfterDropNote, forceStatus2Note)
            val updatedNotes = if (preNotes.isNotEmpty()) {
                preNotes + snapshot.diagnostics.notes
            } else {
                snapshot.diagnostics.notes
            }
            return@withLock snapshot.copy(
                diagnostics = snapshot.diagnostics.copy(
                    macFilterEndpoint = endpoint.ifBlank { snapshot.diagnostics.macFilterEndpoint },
                    notes = updatedNotes
                )
            )
        }
        throw RouterException(
            type = RouterErrorType.API_ERROR,
            message = "تعذّر إكمال عملية تحديث قائمة الحظر."
        )
        }
    }

    private fun fetchTrafficStats(host: String, notes: MutableList<String>): Pair<TrafficStats, String> {
        var monthlyStats: TrafficStats? = null
        var trafficStats: TrafficStats? = null
        val usedEndpoints = mutableListOf<String>()

        val monthResult = readMonitoringXmlWithReason(
            host = host,
            endpoint = "/api/monitoring/month-statistics",
            label = "month-statistics"
        )
        if (monthResult.body != null) {
            val parsed = HiLinkXmlParser.parseMonthStatistics(monthResult.body)
            if (parsed.hasMonthlyStats) {
                monthlyStats = parsed
                usedEndpoints.add("/api/monitoring/month-statistics")
            } else {
                val tags = extractSafeTagNames(monthResult.body)
                notes.add("month-statistics: بيانات الدورة غير متاحة أو فارغة [$tags]")
            }
        } else if (monthResult.failureReason != null) {
            notes.add(monthResult.failureReason)
        }

        val sessionResult = readMonitoringXmlWithReason(
            host = host,
            endpoint = "/api/monitoring/traffic-statistics",
            label = "traffic-statistics"
        )
        if (sessionResult.body != null) {
            val parsed = HiLinkXmlParser.parseTrafficStats(sessionResult.body)
            if (parsed.hasSessionStats || parsed.hasCumulativeStats) {
                trafficStats = parsed
                usedEndpoints.add("/api/monitoring/traffic-statistics")
            } else {
                val tags = extractSafeTagNames(sessionResult.body)
                notes.add("traffic-statistics: بيانات غير متاحة أو فارغة [$tags]")
            }
        } else if (sessionResult.failureReason != null) {
            notes.add(sessionResult.failureReason)
        }

        if (monthlyStats == null && trafficStats == null) {
            notes.add("فشل جلب الاستهلاك من month-statistics وtraffic-statistics معًا.")
            return TrafficStats(isAvailable = false) to "غير متاح"
        }

        val merged = TrafficStats(
            currentDownloadBytes = trafficStats?.currentDownloadBytes ?: 0L,
            currentUploadBytes = trafficStats?.currentUploadBytes ?: 0L,
            hasSessionStats = trafficStats?.hasSessionStats == true,
            totalDownloadBytes = trafficStats?.totalDownloadBytes ?: (monthlyStats?.monthDownloadBytes ?: 0L),
            totalUploadBytes = trafficStats?.totalUploadBytes ?: (monthlyStats?.monthUploadBytes ?: 0L),
            hasCumulativeStats = trafficStats?.hasCumulativeStats == true,
            monthDownloadBytes = monthlyStats?.monthDownloadBytes ?: 0L,
            monthUploadBytes = monthlyStats?.monthUploadBytes ?: 0L,
            monthDurationSeconds = monthlyStats?.monthDurationSeconds ?: 0L,
            monthStartDate = monthlyStats?.monthStartDate,
            hasMonthlyStats = monthlyStats?.hasMonthlyStats == true,
            currentConnectSeconds = trafficStats?.currentConnectSeconds ?: (monthlyStats?.monthDurationSeconds ?: 0L),
            downloadRateBps = trafficStats?.downloadRateBps ?: 0L,
            uploadRateBps = trafficStats?.uploadRateBps ?: 0L,
            isMonthly = monthlyStats?.hasMonthlyStats == true,
            isAvailable = true
        )
        return merged to usedEndpoints.joinToString(" + ")
    }

    private data class MonitoringFetchResult(
        val body: String? = null,
        val failureReason: String? = null
    )

    private fun readMonitoringXmlWithReason(
        host: String,
        endpoint: String,
        label: String
    ): MonitoringFetchResult {
        return try {
            val (code, body) = getRequest(host, endpoint)
            val errCode = HiLinkXmlParser.parseErrorCode(body)
            when {
                errCode != null -> MonitoringFetchResult(
                    failureReason = "$label: كود خطأ $errCode (HTTP $code)"
                )
                code !in 200..299 -> MonitoringFetchResult(
                    failureReason = "$label: HTTP $code"
                )
                body.isBlank() -> MonitoringFetchResult(
                    failureReason = "$label: رد فارغ (HTTP $code)"
                )
                else -> MonitoringFetchResult(body = body)
            }
        } catch (e: RouterException) {
            MonitoringFetchResult(
                failureReason = "$label: ${e.errorCode?.let { "كود $it - " } ?: ""}${e.message}"
            )
        } catch (e: Exception) {
            MonitoringFetchResult(
                failureReason = "$label: ${e.javaClass.simpleName}"
            )
        }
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

        val macFilterState = fetchMacFilterStateInternal(creds.host, notes = notes)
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

    private fun fetchMacFilterSingleEndpoint(host: String, endpoint: String): EndpointResponse? {
        val (code, body) = getRequest(host, endpoint)
        val errCode = HiLinkXmlParser.parseErrorCode(body)
        if (errCode != null) {
            if (isAuthOrSessionError(errCode)) {
                throw mapHiLinkError(errCode)
            }
            return null
        }
        return if (code in 200..299 && body.isNotBlank()) {
            EndpointResponse(endpoint = endpoint, body = body, usedFallback = true)
        } else {
            null
        }
    }

    private fun fetchMacFilterStateInternal(
        host: String,
        throwOnReadFailure: Boolean = false,
        notes: MutableList<String>? = null
    ): MacFilterState {
        val (exCode, exBody) = getRequest(host, MAC_FILTER_EX_ENDPOINT)
        val exErrCode = HiLinkXmlParser.parseErrorCode(exBody)
        if (exErrCode != null && isAuthOrSessionError(exErrCode)) {
            throw mapHiLinkError(exErrCode)
        }
        if (exErrCode == null && exCode in 200..299 && exBody.isNotBlank()) {
            return HiLinkXmlParser.parseMacFilterState(
                xml = exBody,
                endpointUsed = MAC_FILTER_EX_ENDPOINT,
                usedFallback = false
            )
        }

        // Fall back to legacy endpoint ONLY if -ex returned HTTP 404 or 405
        if (exCode == 404 || exCode == 405) {
            notes?.add("المسار $MAC_FILTER_EX_ENDPOINT أرجع HTTP $exCode، جارٍ تجربة $MAC_FILTER_LEGACY_ENDPOINT.")
            val (legCode, legBody) = getRequest(host, MAC_FILTER_LEGACY_ENDPOINT)
            val legErrCode = HiLinkXmlParser.parseErrorCode(legBody)
            if (legErrCode != null && isAuthOrSessionError(legErrCode)) {
                throw mapHiLinkError(legErrCode)
            }
            if (legErrCode == null && legCode in 200..299 && legBody.isNotBlank()) {
                return HiLinkXmlParser.parseMacFilterState(
                    xml = legBody,
                    endpointUsed = MAC_FILTER_LEGACY_ENDPOINT,
                    usedFallback = true
                )
            }
            val msg = "تعذّر قراءة قائمة الحظر من $MAC_FILTER_EX_ENDPOINT (HTTP $exCode) و$MAC_FILTER_LEGACY_ENDPOINT (HTTP $legCode${legErrCode?.let { " | كود=$it" } ?: ""})."
            if (throwOnReadFailure) {
                throw RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = msg,
                    errorCode = legErrCode
                )
            }
            notes?.add(msg)
            return MacFilterState(
                endpointUsed = MAC_FILTER_LEGACY_ENDPOINT,
                ssidFilters = emptyList(),
                usedFallbackEndpoint = true
            )
        }

        val exFailure = "تعذّر قراءة قائمة الحظر من $MAC_FILTER_EX_ENDPOINT | HTTP=$exCode${exErrCode?.let { " | كود=$it" } ?: ""}"
        if (throwOnReadFailure) {
            throw RouterException(
                type = if (exErrCode != null) mapHiLinkError(exErrCode).type else RouterErrorType.API_ERROR,
                message = exFailure,
                errorCode = exErrCode
            )
        }
        notes?.add(exFailure)
        return MacFilterState(
            endpointUsed = MAC_FILTER_EX_ENDPOINT,
            ssidFilters = emptyList(),
            usedFallbackEndpoint = false
        )
    }

    /**
     * Read-only diagnostic helper: fetches /api/wlan/multi-macfilter-settings-ex
     * and returns ONLY tag names, order, and Index/WifiMacFilterStatus values (no MACs or hostnames).
     */
    suspend fun fetchMacFilterExStructure(): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                val (code, body) = getRequest(creds.host, MAC_FILTER_EX_ENDPOINT)
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                if (errCode != null) {
                    if (isAuthOrSessionError(errCode)) throw mapHiLinkError(errCode)
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "أرجع $MAC_FILTER_EX_ENDPOINT كود خطأ $errCode (HTTP $code).",
                        errorCode = errCode
                    )
                }
                if (code !in 200..299 || body.isBlank()) {
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "تعذّر قراءة $MAC_FILTER_EX_ENDPOINT (HTTP $code)."
                    )
                }
                val structure = HiLinkXmlParser.extractSanitizedMacFilterStructure(body)
                "endpoint: $MAC_FILTER_EX_ENDPOINT (HTTP $code, ${body.toByteArray(Charsets.UTF_8).size} بايت)\n$structure"
            }
        }
    }

    companion object {
        private const val MAC_FILTER_SINGLE_ENDPOINT = "/api/wlan/mac-filter"
        private const val MAC_FILTER_EX_ENDPOINT = "/api/wlan/multi-macfilter-settings-ex"
        private const val MAC_FILTER_LEGACY_ENDPOINT = "/api/wlan/multi-macfilter-settings"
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
            message = "انتهت الجلسة. يرجى تسجيل الدخول مجددًا.",
            reloginFailed = true
        )
        ensureLocalWifiReady(creds.host)

        return try {
            block(creds)
        } catch (e: RouterException) {
            val shouldRelogin = e.type == RouterErrorType.SESSION_EXPIRED ||
                e.type == RouterErrorType.TOKEN_ERROR ||
                e.type == RouterErrorType.UNAUTHORIZED
            if (!shouldRelogin) throw e

            try {
                authMutex.withLock {
                    loginInternal(creds)
                }
            } catch (reloginError: RouterException) {
                throw RouterException(
                    type = reloginError.type,
                    message = reloginError.message,
                    errorCode = reloginError.errorCode,
                    cause = reloginError,
                    reloginFailed = true
                )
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
