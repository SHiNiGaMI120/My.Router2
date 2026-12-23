package com.example.data.network

import com.example.data.model.DashboardSnapshot
import com.example.data.model.DiagnosticsInfo
import com.example.data.model.GuestWifiState
import com.example.data.model.RouterSms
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

    private fun isMacPresentInAnySsid(state: MacFilterState, cleanMac: String): Boolean {
        return state.ssidFilters.any { ssid ->
            ssid.entries.any { it.macAddress.equals(cleanMac, ignoreCase = true) }
        }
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
            val isNowBlocked = isMacPresentInAnySsid(verifiedState, cleanMac)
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

            // Stage 2: Build and send only the flat legacy E payload for all SSIDs.
            // POST uses a fresh SesTokInfo token; the result is verified by re-reading the -ex endpoint.
            val initialExFilter = if (currentFilter.endpointUsed == MAC_FILTER_EX_ENDPOINT &&
                HiLinkXmlParser.isExMacFilterXml(currentFilter.rawXml)
            ) {
                currentFilter
            } else null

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
            if (exFilter == null || exRaw.isBlank() || !HiLinkXmlParser.isExMacFilterXml(exRaw)) {
                throw RouterException(
                    type = RouterErrorType.INVALID_RESPONSE,
                    message = buildMacStageError(
                        stage = "بناء الطلب",
                        endpoint = MAC_FILTER_LEGACY_ENDPOINT,
                        httpCode = lastHttpCode,
                        errorCode = lastErrCode,
                        detail = "صيغة -ex الأصلية غير متاحة، أُلغي الإرسال لحماية إعدادات الراوتر.",
                        ssidIndex = selectedSsidIndex
                    )
                )
            }

            // Target SSID0 explicitly on block (or first SSID if Index 0 is absent).
            // On unblock, prefer any SSID containing the target MAC.
            val targetSsidIndex = if (block) {
                exFilter.ssidFilters.firstOrNull { it.index == "0" }?.index
                    ?: exFilter.ssidFilters.first().index
            } else {
                exFilter.ssidFilters.firstOrNull { ssid ->
                    ssid.entries.any { it.macAddress.equals(cleanMac, ignoreCase = true) }
                }?.index
                    ?: exFilter.ssidFilters.firstOrNull { it.index == "0" }?.index
                    ?: exFilter.ssidFilters.first().index
            }
            selectedSsidIndex = targetSsidIndex
            appliedSsidCount = exFilter.ssidFilters.size
            endpoint = MAC_FILTER_LEGACY_ENDPOINT

            val attempts = HiLinkXmlParser.buildMacFilterAttemptPayloads(
                rawExXml = exRaw,
                ssidFilters = exFilter.ssidFilters,
                targetSsidIndex = targetSsidIndex,
                targetMac = cleanMac,
                targetHostName = hostName,
                block = block
            )
            if (attempts.isEmpty()) {
                throw RouterException(
                    type = RouterErrorType.INVALID_RESPONSE,
                    message = buildMacStageError(
                        stage = "بناء الطلب",
                        endpoint = endpoint,
                        httpCode = null,
                        errorCode = null,
                        detail = "تعذّر توليد أي جسم طلب صالح لقائمة الحظر.",
                        ssidCount = appliedSsidCount,
                        ssidIndex = selectedSsidIndex
                    )
                )
            }

            val rawBytes: Int = exRaw.toByteArray(Charsets.UTF_8).size
            val origin = baseUrl(creds.host)
            val macHeaders = mapOf(
                "Referer" to "$origin/",
                "Origin" to origin,
                "Connection" to "close"
            )

            var sendSucceeded = false
            var winningAttemptName: String? = null
            var lastSendException: RouterException? = null
            val attemptResults = mutableListOf<String>()
            val dropNotes = mutableListOf<String>()
            var triggerReloginRetry = false

            for ((attemptName, payload) in attempts) {
                payloadBytes = payload.toByteArray(Charsets.UTF_8).size
                payloadSizeNote = "حجم جسم طلب الحظر ($endpoint | $attemptName | SSID=$targetSsidIndex): $payloadBytes بايت (الأصلي: $rawBytes بايت)"
                onBeforeSendPayload?.invoke(targetSsidIndex, payloadBytes, rawBytes)

                val token = try {
                    fetchFreshSesTokToken(creds.host)
                } catch (e: RouterException) {
                    val isAuthErr = e.type == RouterErrorType.SESSION_EXPIRED ||
                        e.type == RouterErrorType.TOKEN_ERROR ||
                        e.type == RouterErrorType.UNAUTHORIZED
                    if (isAuthErr && !didReloginRetry) {
                        triggerReloginRetry = true
                        break
                    }
                    lastSendException = e
                    lastErrCode = e.errorCode
                    attemptResults.add("$attemptName (فشل التوكن${e.errorCode?.let { ", كود=$it" } ?: ""}: ${formatExceptionDetail(e)})")
                    if (isAuthErr) break
                    continue
                }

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
                        dropNotes.add("أُعيد إرسال [$attemptName] بعد Broken pipe ونجح الاتصال بعد تفريغ مجمع الاتصالات.")
                        retryRes
                    }
                } catch (e: RouterException) {
                    lastSendException = e
                    // If connection dropped after sending, router may have applied it while bouncing Wi-Fi.
                    // Re-login and re-read the blacklist BEFORE declaring this attempt a failure.
                    if (e.type == RouterErrorType.ROUTER_UNREACHABLE || e.type == RouterErrorType.NOT_ON_WIFI) {
                        val (confirmed, verifyErr) = attemptReloginAndReadMacFilter(
                            creds = creds,
                            cleanMac = cleanMac,
                            expectedBlocked = block
                        )
                        if (confirmed == true) {
                            sendSucceeded = true
                            winningAttemptName = attemptName
                            dropNotes.add("انقطع الاتصال أثناء إرسال [$attemptName] ثم تأكد التغيير بعد إعادة الدخول والقراءة.")
                            break
                        } else if (confirmed == false) {
                            attemptResults.add("$attemptName (HTTP=—, كود=انقطع الاتصال ولم يتأكد التغيير)")
                            continue
                        } else {
                            attemptResults.add("$attemptName (HTTP=—, كود=انقطع الاتصال وتعذّر التحقق: ${verifyErr ?: "غير معروف"})")
                            continue
                        }
                    }
                    attemptResults.add("$attemptName (HTTP=—, كود=${e.errorCode ?: "—"} | ${formatExceptionDetail(e)})")
                    continue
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
                    lastSendException = mapHiLinkError(errCode)
                    attemptResults.add("$attemptName (HTTP=$code, كود=$errCode)")
                    break
                }

                if (errCode == null && code in 200..299 && HiLinkXmlParser.isOkResponse(body)) {
                    // Wait 2 seconds after OK, then re-read list to verify the change persisted.
                    delay(2_000L)
                    val verifiedResult: Boolean? = try {
                        val readState = fetchMacFilterStateInternal(creds.host, throwOnReadFailure = true)
                        isMacPresentInAnySsid(readState, cleanMac) == block
                    } catch (verifyErr: RouterException) {
                        val (confirmed, retryErr) = attemptReloginAndReadMacFilter(
                            creds = creds,
                            cleanMac = cleanMac,
                            expectedBlocked = block
                        )
                        if (confirmed == null) {
                            dropNotes.add("تعذّرت إعادة القراءة بعد [$attemptName]: ${formatExceptionDetail(verifyErr)} | ${retryErr ?: "غير معروف"}")
                        }
                        confirmed
                    }

                    if (verifiedResult == true) {
                        sendSucceeded = true
                        winningAttemptName = attemptName
                        break
                    } else {
                        attemptResults.add("$attemptName (HTTP=$code, OK لكن لم يتأكد التغيير)")
                        continue
                    }
                }

                attemptResults.add("$attemptName (HTTP=$code, كود=${errCode ?: "—"})")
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
                val actionLabel = if (block) "الحظر" else "فك الحظر"
                val summary = attemptResults.joinToString("؛ ")
                throw RouterException(
                    type = lastSendException?.type ?: RouterErrorType.API_ERROR,
                    message = buildMacStageError(
                        stage = "فشل جميع صيغ $actionLabel",
                        endpoint = endpoint,
                        httpCode = lastHttpCode,
                        errorCode = lastErrCode,
                        detail = if (summary.isNotBlank()) "نتائج المحاولات: $summary" else "لم تنجح أي صيغة",
                        ssidCount = appliedSsidCount,
                        ssidIndex = selectedSsidIndex,
                        payloadBytes = payloadBytes
                    ),
                    errorCode = lastErrCode,
                    cause = lastSendException
                )
            }

            if (dropNotes.isNotEmpty()) {
                verifiedAfterDropNote = dropNotes.joinToString(" | ")
            }

            val attemptDiagnosticNotes = buildList {
                val actionLabel = if (block) "الحظر" else "فك الحظر"
                if (!winningAttemptName.isNullOrBlank()) {
                    add("نجح $actionLabel بصيغة [$winningAttemptName] على $endpoint (SSID=$targetSsidIndex)")
                }
                if (attemptResults.isNotEmpty()) {
                    add("صيغ فشلت قبل النجاح: ${attemptResults.joinToString("؛ ")}")
                }
                if (!payloadSizeNote.isNullOrBlank()) add(payloadSizeNote!!)
                if (!verifiedAfterDropNote.isNullOrBlank()) add(verifiedAfterDropNote!!)
            }

            val snapshot = fetchDashboardSnapshotInternal(creds)
            val updatedNotes = if (attemptDiagnosticNotes.isNotEmpty()) {
                attemptDiagnosticNotes + snapshot.diagnostics.notes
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
        fun attempt(): MonitoringFetchResult {
            return try {
                // Monitoring endpoints on this firmware require their own fresh token.
                val freshToken = fetchFreshSesTokToken(host)
                val (code, body) = getRequest(host, endpoint, token = freshToken)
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

        val first = attempt()
        if (first.body != null) return first

        // The Flybox may leave a stale keep-alive connection after monitoring calls.
        // Evict the pool, wait briefly, then retry once with a newly fetched token.
        client.connectionPool.evictAll()
        try {
            Thread.sleep(700L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return first
        }
        val retry = attempt()
        return if (retry.body != null) retry else MonitoringFetchResult(
            failureReason = "${first.failureReason}; إعادة المحاولة: ${retry.failureReason}"
        )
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


    /** Read-only SMS inbox of the router SIM (standard HiLink endpoint). */
    suspend fun fetchSmsInbox(): List<RouterSms> = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                val freshToken = fetchFreshSesTokToken(creds.host)
                val payload = "<request><PageIndex>1</PageIndex><ReadCount>20</ReadCount>" +
                    "<BoxType>1</BoxType><SortType>0</SortType><Ascending>0</Ascending>" +
                    "<UnreadPreferred>0</UnreadPreferred></request>"
                val (code, body) = postXmlRequest(
                    host = creds.host,
                    path = "/api/sms/sms-list",
                    xmlBody = payload,
                    token = freshToken
                )
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                if (errCode != null && isAuthOrSessionError(errCode)) {
                    // 100003/12500x: let executeWithAutoRelogin re-login once
                    // and retry with a fresh SesTokInfo token.
                    throw mapHiLinkError(errCode)
                }
                if (errCode != null || code !in 200..299) {
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "تعذّر قراءة رسائل SMS من الشريحة (HTTP $code" +
                            (errCode?.let { "، كود $it" } ?: "") + ").",
                        errorCode = errCode
                    )
                }
                parseSmsList(body)
            }
        }
    }

    private fun parseSmsList(body: String): List<RouterSms> {
        fun tag(block: String, name: String): String =
            Regex("<$name>(.*?)</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(block)?.groupValues?.get(1)?.trim()
                ?.replace("&lt;", "<")?.replace("&gt;", ">")
                ?.replace("&quot;", "\"")?.replace("&amp;", "&")
                ?: ""
        return Regex("<Message>(.*?)</Message>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(body)
            .map { match ->
                val block = match.groupValues[1]
                RouterSms(
                    phone = tag(block, "Phone"),
                    content = tag(block, "Content"),
                    date = tag(block, "Date")
                )
            }
            .filter { it.content.isNotBlank() || it.phone.isNotBlank() }
            .toList()
    }

    /**
     * Guest Wi-Fi: read /api/wlan/multi-basic-settings and look for an SSID whose
     * name marks it as guest. If none exists, report unsupported honestly.
     */
    suspend fun fetchGuestWifiState(): GuestWifiState = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                val (code, body) = getRequest(creds.host, "/api/wlan/multi-basic-settings")
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                if (errCode != null && isAuthOrSessionError(errCode)) {
                    throw mapHiLinkError(errCode)
                }
                if (errCode != null || code !in 200..299 || body.isBlank()) {
                    GuestWifiState(
                        supported = false,
                        message = "الراوتر مش بيطلع إعدادات شبكة الضيوف (HTTP $code" +
                            (errCode?.let { "، كود $it" } ?: "") + ")."
                    )
                } else {
                    val guest = findGuestSsid(body)
                    if (guest == null) {
                        GuestWifiState(
                            supported = false,
                            message = "مفيش شبكة ضيوف ظاهرة في إعدادات الراوتر، فالتحكم فيها غير متاح من التطبيق."
                        )
                    } else {
                        GuestWifiState(
                            supported = true,
                            enabled = guest.second,
                            ssidName = guest.first
                        )
                    }
                }
            }
        }
    }

    suspend fun setGuestWifiEnabled(enabled: Boolean): GuestWifiState = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                val (code, body) = getRequest(creds.host, "/api/wlan/multi-basic-settings")
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                if (errCode != null || code !in 200..299 || body.isBlank()) {
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "تعذّر قراءة إعدادات الواي فاي من الراوتر (HTTP $code).",
                        errorCode = errCode
                    )
                }
                val guest = findGuestSsid(body) ?: throw RouterException(
                    type = RouterErrorType.API_ERROR,
                    message = "مفيش شبكة ضيوف ظاهرة في إعدادات الراوتر."
                )
                val requestXml = buildGuestToggleXml(body, guest.first, enabled)
                    ?: throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "بنية إعدادات الواي فاي غير مفهومة، فما اتبعتش أي تعديل."
                    )
                val freshToken = fetchFreshSesTokToken(creds.host)
                val (postCode, postBody) = postXmlRequest(
                    host = creds.host,
                    path = "/api/wlan/multi-basic-settings",
                    xmlBody = requestXml,
                    token = freshToken
                )
                val postErr = HiLinkXmlParser.parseErrorCode(postBody)
                if (postErr != null || postCode !in 200..299 || !HiLinkXmlParser.isOkResponse(postBody)) {
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "رفض الراوتر تعديل شبكة الضيوف (HTTP $postCode" +
                            (postErr?.let { "، كود $it" } ?: "") + ").",
                        errorCode = postErr
                    )
                }
                GuestWifiState(supported = true, enabled = enabled, ssidName = guest.first)
            }
        }
    }

    /** Returns guest SSID name to enabled flag, or null when no guest SSID exists. */
    private fun findGuestSsid(body: String): Pair<String, Boolean>? {
        val ssidBlocks = Regex("<Ssid>(.*?)</Ssid>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(body).map { it.groupValues[1] }.toList()
        for (block in ssidBlocks) {
            val name = Regex("<WifiSsid>(.*?)</WifiSsid>", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.get(1)?.trim()
                ?: Regex("<SsidName>(.*?)</SsidName>", RegexOption.IGNORE_CASE)
                    .find(block)?.groupValues?.get(1)?.trim()
                ?: continue
            val lower = name.lowercase()
            val isGuest = lower.contains("guest") || name.contains("ضيوف") ||
                Regex("<WifiIsGuest>(1)</WifiIsGuest>", RegexOption.IGNORE_CASE).containsMatchIn(block) ||
                Regex("<IsGuestSsid>(1)</IsGuestSsid>", RegexOption.IGNORE_CASE).containsMatchIn(block)
            if (isGuest) {
                val enable = Regex("<WifiEnable>(.*?)</WifiEnable>", RegexOption.IGNORE_CASE)
                    .find(block)?.groupValues?.get(1)?.trim()
                return name to (enable == "1")
            }
        }
        return null
    }

    private fun buildGuestToggleXml(body: String, guestName: String, enabled: Boolean): String? {
        val ssidRegex = Regex("<Ssid>.*?</Ssid>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        var replaced = false
        val updated = ssidRegex.replace(body) { match ->
            val block = match.value
            if (!replaced && block.contains(guestName) &&
                Regex("<WifiEnable>.*?</WifiEnable>", RegexOption.IGNORE_CASE).containsMatchIn(block)
            ) {
                replaced = true
                Regex("<WifiEnable>.*?</WifiEnable>", RegexOption.IGNORE_CASE)
                    .replace(block, "<WifiEnable>${if (enabled) 1 else 0}</WifiEnable>")
            } else {
                block
            }
        }
        if (!replaced) return null
        return updated
            .replace(Regex("<response>", RegexOption.IGNORE_CASE), "<request>")
            .replace(Regex("</response>", RegexOption.IGNORE_CASE), "</request>")
    }

    /**
     * Generic authenticated GET for advanced settings pages.
     * Throws RouterException with the router error code when refused;
     * session errors trigger one silent re-login via executeWithAutoRelogin.
     */
    suspend fun advancedGet(path: String): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                val (code, body) = getRequest(creds.host, path)
                val errCode = HiLinkXmlParser.parseErrorCode(body)
                if (errCode != null) throw mapHiLinkError(errCode)
                if (code !in 200..299 || body.isBlank()) {
                    throw RouterException(
                        type = RouterErrorType.API_ERROR,
                        message = "رفض الراوتر قراءة $path (HTTP $code)."
                    )
                }
                body
            }
        }
    }

    /**
     * Generic authenticated POST with a fresh SesTokInfo token.
     * When requireOk is true the router must answer OK, otherwise the
     * exact HTTP/error code is surfaced to the user (never fake success).
     */
    suspend fun advancedPost(path: String, xmlBody: String, requireOk: Boolean = true): String =
        withContext(Dispatchers.IO) {
            operationMutex.withLock {
                executeWithAutoRelogin { creds ->
                    val freshToken = fetchFreshSesTokToken(creds.host)
                    val (code, body) = postXmlRequest(
                        host = creds.host,
                        path = path,
                        xmlBody = xmlBody,
                        token = freshToken
                    )
                    val errCode = HiLinkXmlParser.parseErrorCode(body)
                    if (errCode != null) throw mapHiLinkError(errCode)
                    if (code !in 200..299) {
                        throw RouterException(
                            type = RouterErrorType.API_ERROR,
                            message = "رفض الراوتر تنفيذ $path (HTTP $code)."
                        )
                    }
                    if (requireOk && !HiLinkXmlParser.isOkResponse(body)) {
                        throw RouterException(
                            type = RouterErrorType.API_ERROR,
                            message = "الراوتر ما أكدش تنفيذ $path، فاعتبرناه ما اتنفذش."
                        )
                    }
                    body
                }
            }
        }

    /**
     * Read-only endpoint discovery: GET each candidate path and report
     * HTTP status, router error code, size and tag names only.
     * Never includes values, passwords or tokens, so it is safe to copy.
     */
    suspend fun advancedProbe(paths: List<String>): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            executeWithAutoRelogin { creds ->
                buildString {
                    appendLine("تقرير فحص مسارات الراوتر (قراءة فقط، من غير قيم أو باسورد أو توكن)")
                    for (path in paths) {
                        try {
                            val (code, body) = getRequest(creds.host, path)
                            val errCode = HiLinkXmlParser.parseErrorCode(body)
                            val tags = extractSafeTagNames(body)
                            appendLine(
                                "$path -> HTTP $code" +
                                    (errCode?.let { "، كود $it" } ?: "، OK") +
                                    "، ${body.toByteArray(Charsets.UTF_8).size} بايت، وسوم: $tags"
                            )
                        } catch (e: RouterException) {
                            if (e.type == RouterErrorType.SESSION_EXPIRED ||
                                e.type == RouterErrorType.UNAUTHORIZED ||
                                e.type == RouterErrorType.TOKEN_ERROR
                            ) throw e
                            appendLine("$path -> فشل: ${e.message}")
                        } catch (e: Exception) {
                            appendLine("$path -> فشل: ${e.javaClass.simpleName}")
                        }
                    }
                }.trim()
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
