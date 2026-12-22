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
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit

class HiLinkClient(
    private val localNetworkHelper: LocalNetworkHelper
) {
    private enum class AuthMethod {
        SCRAM,
        LEGACY
    }

    private val xmlMediaType = "application/xml; charset=utf-8".toMediaType()

    /** Single Mutex serializing ALL router operations so auto-refresh cannot race with login/block/reboot. */
    private val routerMutex = Mutex()

    /** Cookies isolated per normalized router host. */
    private val sessionCookiesByHost = LinkedHashMap<String, LinkedHashMap<String, String>>()

    /** Latest TokenOne/TokenTwo pair ONLY — replaced completely on every response (no accumulating queue). */
    private val tokenLock = Any()
    private var latestTokenOne: String? = null
    private var latestTokenTwo: String? = null

    @Volatile
    private var currentCredentials: RouterCredentials? = null

    @Volatile
    private var preferredAuthMethod: AuthMethod? = null

    @Volatile
    private var loginModeLabel: String = "SCRAM-SHA-256"

    @Volatile
    private var lastStatePasswordType: String = "غير متاح"

    @Volatile
    private var lastChallengeDiagnostic: String? = null

    private fun hostKey(host: String): String {
        return LocalNetworkHelper.normalizeHost(host).lowercase(Locale.US)
    }

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val key = hostKey(url.host)
            synchronized(sessionCookiesByHost) {
                val map = sessionCookiesByHost.getOrPut(key) { LinkedHashMap() }
                for (cookie in cookies) {
                    if (cookie.value.isNotBlank()) {
                        map[cookie.name] = cookie.value
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val key = hostKey(url.host)
            return synchronized(sessionCookiesByHost) {
                sessionCookiesByHost[key]?.map { (name, value) ->
                    Cookie.Builder()
                        .name(name)
                        .value(value)
                        .domain(url.host)
                        .path("/")
                        .build()
                }.orEmpty()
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

    fun clearSession(clearCredentials: Boolean = false) {
        synchronized(sessionCookiesByHost) {
            sessionCookiesByHost.clear()
        }
        synchronized(tokenLock) {
            latestTokenOne = null
            latestTokenTwo = null
        }
        if (clearCredentials) {
            currentCredentials = null
            preferredAuthMethod = null
        }
    }

    private fun clearTokens() {
        synchronized(tokenLock) {
            latestTokenOne = null
            latestTokenTwo = null
        }
    }

    private fun replaceTokenPair(tokenOne: String?, tokenTwo: String?) {
        val cleanOne = tokenOne?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTwo = tokenTwo?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(tokenLock) {
            latestTokenOne = cleanOne
            latestTokenTwo = cleanTwo
        }
    }

    private fun updateTokenPair(tokenOne: String?, tokenTwo: String?) {
        val cleanOne = tokenOne?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTwo = tokenTwo?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(tokenLock) {
            if (cleanOne != null) {
                latestTokenOne = cleanOne
            }
            if (cleanTwo != null) {
                latestTokenTwo = cleanTwo
            }
        }
    }

    private fun consumePostToken(): String? {
        return synchronized(tokenLock) {
            val token = latestTokenOne ?: latestTokenTwo
            latestTokenOne = if (latestTokenOne != null) latestTokenTwo else null
            latestTokenTwo = null
            token
        }
    }

    private fun consumeOrFetchPostToken(host: String): String {
        consumePostToken()?.let { return it }
        return fetchFreshSesTokToken(host)
    }

    private fun peekAvailableToken(): String? {
        return synchronized(tokenLock) {
            latestTokenOne ?: latestTokenTwo
        }
    }

    private fun saveCookiePair(host: String, name: String, value: String) {
        val cleanName = name.trim()
        val cleanValue = value.trim()
        if (cleanName.isNotEmpty() && cleanValue.isNotEmpty()) {
            val key = hostKey(host)
            synchronized(sessionCookiesByHost) {
                val map = sessionCookiesByHost.getOrPut(key) { LinkedHashMap() }
                map[cleanName] = cleanValue
            }
        }
    }

    /**
     * Updates only the token slot(s) present in the response without wiping the other existing token.
     */
    private fun captureResponseMeta(response: Response) {
        val headerOne = response.header("__RequestVerificationTokenone")?.trim()
        val headerTwo = response.header("__RequestVerificationTokentwo")?.trim()
        val headerSingle = response.header("__RequestVerificationToken")?.trim()

        if (!headerOne.isNullOrBlank() || !headerTwo.isNullOrBlank()) {
            updateTokenPair(headerOne, headerTwo)
        } else if (!headerSingle.isNullOrBlank()) {
            val parts = headerSingle.split("#", ",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            updateTokenPair(parts.getOrNull(0), parts.getOrNull(1))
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
                val isApiPath = request.url.encodedPath.startsWith("/api/")
                val isHtml = response.header("Content-Type")?.contains("text/html", ignoreCase = true) == true
                if (isApiPath && !isHtml) {
                    captureResponseMeta(response)
                }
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

    private fun getRequest(
        host: String,
        path: String,
        token: String? = peekAvailableToken()
    ): Pair<Int, String> {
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
        token: String? = consumePostToken()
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
     * Fetches a fresh session and verification token strictly from SesTokInfo:
     * 1) GET / to establish session cookies in the host-bound CookieJar (ignores HTML csrf_token).
     * 2) GET /api/webserver/SesTokInfo to obtain the active SesInfo/TokInfo pair.
     */
    private fun refreshSessionAndToken(host: String): String {
        // Step 1: GET / solely to seed cookies in the host-bound CookieJar (never mix HTML CSRF tokens)
        runCatching { getRequest(host, "/", token = null) }

        // Clear any previously stored tokens before fetching SesTokInfo
        clearTokens()

        // Step 2: GET /api/webserver/SesTokInfo using the same CookieJar
        val (code, body) = getRequest(host, "/api/webserver/SesTokInfo", token = null)
        val errCode = HiLinkXmlParser.parseErrorCode(body)
        if (errCode != null && isAuthOrSessionError(errCode)) {
            throw mapHiLinkError(errCode)
        }
        if (code in 200..299 && errCode == null) {
            val info = HiLinkXmlParser.parseSesTokInfo(body)
            if (info != null) {
                applySesInfo(host, info.sesInfo)
                if (info.tokInfo.isNotBlank()) {
                    // Replace the entire pair: TokInfo in TokenOne and TokenTwo cleared
                    replaceTokenPair(info.tokInfo, null)
                    return info.tokInfo
                }
            }
        }

        peekAvailableToken()?.let { return it }

        throw RouterException(
            type = RouterErrorType.TOKEN_ERROR,
            message = "تعذّر الحصول على رمز الجلسة (SesTokInfo) من الراوتر (HTTP $code)."
        )
    }

    /**
     * Primary source for POST tokens: fetches a fresh verification token from /api/webserver/SesTokInfo
     * while preserving the active host-bound CookieJar session cookies.
     */
    private fun fetchFreshSesTokToken(host: String): String {
        clearTokens()
        val (code, body) = getRequest(host, "/api/webserver/SesTokInfo", token = null)
        val errCode = HiLinkXmlParser.parseErrorCode(body)
        if (errCode != null && isAuthOrSessionError(errCode)) {
            throw mapHiLinkError(errCode)
        }
        if (code in 200..299 && errCode == null) {
            val info = HiLinkXmlParser.parseSesTokInfo(body)
            if (info != null) {
                applySesInfo(host, info.sesInfo)
                if (info.tokInfo.isNotBlank()) {
                    // Replace the entire pair cleanly (TokenTwo stays null); returned token is used immediately
                    replaceTokenPair(null, null)
                    return info.tokInfo
                }
            }
        }
        throw RouterException(
            type = RouterErrorType.TOKEN_ERROR,
            message = "تعذّر الحصول على رمز تحقق جديد من SesTokInfo (HTTP $code)."
        )
    }

    private fun applySesInfo(host: String, sesInfo: String) {
        if (sesInfo.isBlank()) return
        val parts = sesInfo.split("=", limit = 2)
        if (parts.size == 2) {
            saveCookiePair(host, parts[0], parts[1])
        } else {
            saveCookiePair(host, "SessionID", sesInfo)
        }
    }

    suspend fun login(credentials: RouterCredentials): Unit = withContext(Dispatchers.IO) {
        routerMutex.withLock {
            loginInternal(credentials, isAutoRelogin = false)
        }
    }

    /** Must be called while holding [routerMutex]. */
    private fun loginInternal(credentials: RouterCredentials, isAutoRelogin: Boolean) {
        val normalizedHost = LocalNetworkHelper.normalizeHost(credentials.host)
        val cleanCreds = credentials.copy(
            host = normalizedHost,
            username = credentials.username.trim(),
            // Preserve password verbatim (never trim leading/trailing spaces in passwords)
            password = credentials.password
        )
        ensureLocalWifiReady(cleanCreds.host)

        if (!isAutoRelogin) {
            val existing = currentCredentials
            if (existing == null ||
                !existing.host.equals(cleanCreds.host, ignoreCase = true) ||
                existing.username != cleanCreds.username
            ) {
                preferredAuthMethod = null
            }
        }

        try {
            performLoginAttempt(cleanCreds, isAutoRelogin = isAutoRelogin)
        } catch (e: RouterException) {
            // On token/session error (125002 or 125003), refresh GET / + SesTokInfo and retry once
            if (e.errorCode == "125002" || e.errorCode == "125003") {
                performLoginAttempt(cleanCreds, isAutoRelogin = isAutoRelogin)
            } else {
                throw e
            }
        }
    }

    private fun performLoginAttempt(cleanCreds: RouterCredentials, isAutoRelogin: Boolean) {
        clearSession(clearCredentials = false)
        lastChallengeDiagnostic = null
        refreshSessionAndToken(cleanCreds.host)

        // If auto-relogin knows LEGACY succeeded previously in this session (e.g. after 108006),
        // go directly to LEGACY instead of repeating a failing SCRAM challenge every time.
        if (isAutoRelogin && preferredAuthMethod == AuthMethod.LEGACY) {
            attemptLegacyLogin(cleanCreds)
            currentCredentials = cleanCreds
            loginModeLabel = "SHA-256 / Base64 (إعادة دخول مباشرة بالطريقة الناجحة) • password_type=$lastStatePasswordType"
            lastChallengeDiagnostic = "تمت إعادة الدخول تلقائيًا باستخدام الطريقة الاحتياطية (legacy) المحفوظة للجلسة."
            return
        }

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
                clearSession(clearCredentials = false)
                refreshSessionAndToken(cleanCreds.host)
                attemptLegacyLogin(cleanCreds)
                currentCredentials = cleanCreds
                preferredAuthMethod = AuthMethod.LEGACY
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
            preferredAuthMethod = AuthMethod.SCRAM
            loginModeLabel = "SCRAM-SHA-256 (حديث) • password_type=$lastStatePasswordType"
            return
        }

        // Legacy SHA-256 + Base64 login runs strictly when challenge_login returned 404/405
        attemptLegacyLogin(cleanCreds)
        currentCredentials = cleanCreds
        preferredAuthMethod = AuthMethod.LEGACY
        loginModeLabel = "SHA-256 / Base64 (احتياطي) • password_type=$lastStatePasswordType"
    }

    /**
     * Returns true on success; throws stage-labeled error on any failure; returns false ONLY on HTTP 404/405.
     */
    private fun attemptScramLogin(credentials: RouterCredentials): Boolean {
        val firstNonce = ScramSha256.generateClientNonce()
        val challengeXml = HiLinkXmlParser.buildChallengeLoginXml(credentials.username, firstNonce)
        val challengeToken = consumeOrFetchPostToken(credentials.host)
        val (challengeCode, challengeBody) = postXmlRequest(
            credentials.host,
            "/api/user/challenge_login",
            challengeXml,
            token = challengeToken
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
        // Consume TokenOne rotated by challenge_login (shifting TokenTwo into TokenOne); fetch SesTokInfo if empty
        val authToken = consumeOrFetchPostToken(credentials.host)
        val (authCode, authBody) = postXmlRequest(
            credentials.host,
            "/api/user/authentication_login",
            authXml,
            token = authToken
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
        val token = consumeOrFetchPostToken(credentials.host)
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
        routerMutex.withLock {
            val creds = currentCredentials
            if (creds != null) {
                runCatching {
                    val freshToken = fetchFreshSesTokToken(creds.host)
                    postXmlRequest(
                        host = creds.host,
                        path = "/api/user/logout",
                        xmlBody = HiLinkXmlParser.buildLogoutXml(),
                        token = freshToken
                    )
                }
            }
            clearSession(clearCredentials = true)
        }
    }

    suspend fun rebootRouter() = withContext(Dispatchers.IO) {
        routerMutex.withLock {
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
                // Clear credentials, preferred auth method, cookies, and tokens on reboot success
                clearSession(clearCredentials = true)
            }
        }
    }

    suspend fun fetchDashboardSnapshot(): DashboardSnapshot = withContext(Dispatchers.IO) {
        routerMutex.withLock {
            executeWithAutoRelogin { creds ->
                fetchDashboardSnapshotInternal(creds)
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
        ssidCount: Int? = null
    ): String {
        val parts = mutableListOf(
            "فشل الحظر [$stage]",
            "endpoint=$endpoint"
        )
        if (httpCode != null) parts.add("HTTP=$httpCode")
        if (!errorCode.isNullOrBlank()) parts.add("كود=$errorCode")
        if (ssidCount != null) parts.add("عدد SSID=$ssidCount")
        parts.add(detail)
        return parts.joinToString(" | ")
    }

    /** Must be called while holding [routerMutex]. */
    private suspend fun attemptReloginAndReadMacFilter(
        creds: RouterCredentials,
        cleanMac: String,
        expectedBlocked: Boolean
    ): Pair<Boolean?, String?> {
        delay(2_000)
        return try {
            loginInternal(creds, isAutoRelogin = true)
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

    private fun selectTargetSsids(
        filter: MacFilterState,
        cleanMac: String,
        block: Boolean,
        targetSsid: String?
    ): Pair<List<SsidMacFilter>, List<String>> {
        val notes = mutableListOf<String>()
        if (!block) {
            val containing = filter.ssidFilters.filter { ssid ->
                ssid.entries.any { it.macAddress.equals(cleanMac, ignoreCase = true) }
            }
            return containing to notes
        }

        val cleanTarget = targetSsid?.trim().orEmpty()
        val candidateSsids = if (cleanTarget.isNotEmpty()) {
            val matched = filter.ssidFilters.filter { ssid ->
                ssid.index == cleanTarget ||
                    ssid.ssidName?.equals(cleanTarget, ignoreCase = true) == true
            }
            if (matched.isNotEmpty()) {
                matched
            } else {
                filter.ssidFilters
            }
        } else {
            filter.ssidFilters
        }

        // Guard against adding a blocked MAC into a whitelist (WifiMacFilterStatus == 1 would allow it)
        val whitelistSsids = candidateSsids.filter { it.status == 1 }
        val nonWhitelist = candidateSsids.filter { it.status != 1 }

        if (whitelistSsids.isNotEmpty() && nonWhitelist.isEmpty()) {
            throw RouterException(
                type = RouterErrorType.API_ERROR,
                message = "فشل الحظر [التحقق من وضع الفلترة] | الشبكة المستهدفة تعمل بوضع القائمة البيضاء (WifiMacFilterStatus=1) ولن يُضاف الجهاز إليها."
            )
        }
        if (whitelistSsids.isNotEmpty()) {
            notes.add("تم تخطي شبكات القائمة البيضاء (status=1): ${whitelistSsids.joinToString { it.index }}")
        }
        val disabledSsids = nonWhitelist.filter { it.status == 0 }
        if (disabledSsids.isNotEmpty()) {
            notes.add("تم الحفاظ على WifiMacFilterStatus=0 الأصلي للشبكات: ${disabledSsids.joinToString { it.index }}")
        }
        return nonWhitelist to notes
    }

    suspend fun setDeviceBlocked(
        macAddress: String,
        hostName: String,
        block: Boolean,
        targetSsid: String? = null
    ): DashboardSnapshot = withContext(Dispatchers.IO) {
        routerMutex.withLock {
            val creds = currentCredentials ?: throw RouterException(
                type = RouterErrorType.SESSION_EXPIRED,
                message = "انتهت الجلسة. يرجى تسجيل الدخول مجددًا.",
                reloginFailed = true
            )
            ensureLocalWifiReady(creds.host)

            val cleanMac = macAddress.trim().uppercase(Locale.US)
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
                var lastHttpCode: Int? = null
                var lastErrCode: String? = null
                val extraNotes = mutableListOf<String>()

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
                            loginInternal(creds, isAutoRelogin = true)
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

                // Refuse to send completely if parsing was incomplete or returned no SSIDs
                if (!currentFilter.parseComplete || currentFilter.ssidFilters.isEmpty()) {
                    throw RouterException(
                        type = RouterErrorType.INVALID_RESPONSE,
                        message = buildMacStageError(
                            stage = "تحليل قائمة الحظر",
                            endpoint = endpoint,
                            httpCode = null,
                            errorCode = null,
                            detail = currentFilter.parseError ?: "رد قائمة الحظر غير مكتمل، أُلغي الإرسال لحماية القائمة الحالية."
                        )
                    )
                }

                // Stage 2: Send separate POST request per target SSID (preserving original status, order, and empty slots)
                var sendSucceeded = false
                var verifyAlreadyDone = false
                var lastSendException: RouterException? = null
                val endpointsToTry = if (endpoint == MAC_FILTER_EX_ENDPOINT) {
                    listOf(MAC_FILTER_EX_ENDPOINT, MAC_FILTER_LEGACY_ENDPOINT)
                } else {
                    listOf(endpoint)
                }

                var triggerReloginRetry = false
                for ((idx, targetEndpoint) in endpointsToTry.withIndex()) {
                    if (idx > 0) {
                        // Only fall back from -ex to legacy when -ex returned HTTP 404 or 405
                        if (lastHttpCode != 404 && lastHttpCode != 405) break
                        val legacyRead = runCatching {
                            fetchMacFilterSingleEndpoint(creds.host, targetEndpoint)
                        }.getOrNull() ?: break
                        val parsedLegacy = HiLinkXmlParser.parseMacFilterState(
                            xml = legacyRead.body,
                            endpointUsed = targetEndpoint,
                            usedFallback = true
                        )
                        if (!parsedLegacy.parseComplete || parsedLegacy.ssidFilters.isEmpty()) {
                            throw RouterException(
                                type = RouterErrorType.INVALID_RESPONSE,
                                message = buildMacStageError(
                                    stage = "تحليل قائمة الحظر البديلة",
                                    endpoint = targetEndpoint,
                                    httpCode = null,
                                    errorCode = null,
                                    detail = parsedLegacy.parseError ?: "رد قائمة الحظر البديلة غير مكتمل، أُلغي الإرسال."
                                )
                            )
                        }
                        currentFilter = parsedLegacy
                    }

                    endpoint = targetEndpoint
                    val (targetSsids, selectionNotes) = selectTargetSsids(
                        filter = currentFilter,
                        cleanMac = cleanMac,
                        block = block,
                        targetSsid = targetSsid
                    )
                    extraNotes.clear()
                    extraNotes.addAll(selectionNotes)

                    if (targetSsids.isEmpty()) {
                        // When unblocking a MAC not present on any SSID, nothing to POST
                        if (!block) {
                            sendSucceeded = true
                            break
                        }
                        throw RouterException(
                            type = RouterErrorType.API_ERROR,
                            message = buildMacStageError(
                                stage = "اختيار الشبكة",
                                endpoint = endpoint,
                                httpCode = null,
                                errorCode = null,
                                detail = "لا توجد شبكة SSID صالحة لتطبيق الحظر."
                            )
                        )
                    }

                    appliedSsidCount = targetSsids.size
                    var fallbackToLegacy = false
                    var allSsidsOk = true

                    for (ssid in targetSsids) {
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
                                allSsidsOk = false
                                break
                            }
                            throw RouterException(
                                type = e.type,
                                message = buildMacStageError(
                                    stage = "الإرسال (جلب التوكن SSID=${ssid.index})",
                                    endpoint = endpoint,
                                    httpCode = null,
                                    errorCode = e.errorCode,
                                    detail = formatExceptionDetail(e),
                                    ssidCount = appliedSsidCount
                                ),
                                errorCode = e.errorCode,
                                cause = e
                            )
                        }

                        val payload = HiLinkXmlParser.buildUpdatedMacFilterXmlForSingleSsid(
                            ssid = ssid,
                            isFlatResponse = currentFilter.isFlatResponse,
                            targetMac = cleanMac,
                            targetHostName = hostName,
                            block = block
                        )

                        val sendResult = try {
                            postXmlRequest(creds.host, endpoint, payload, token = token)
                        } catch (e: RouterException) {
                            lastSendException = e
                            if (e.type == RouterErrorType.ROUTER_UNREACHABLE || e.type == RouterErrorType.NOT_ON_WIFI) {
                                val (confirmed, verifyErr) = attemptReloginAndReadMacFilter(
                                    creds = creds,
                                    cleanMac = cleanMac,
                                    expectedBlocked = block
                                )
                                if (confirmed == true) {
                                    sendSucceeded = true
                                    verifyAlreadyDone = true
                                    extraNotes.add("انقطع الاتصال أثناء تطبيق الحظر ثم تأكد التغيير بعد إعادة الدخول والقراءة.")
                                    allSsidsOk = true
                                    break
                                } else if (confirmed == false) {
                                    throw RouterException(
                                        type = e.type,
                                        message = buildMacStageError(
                                            stage = "الإرسال ثم إعادة القراءة للتأكد (SSID=${ssid.index})",
                                            endpoint = endpoint,
                                            httpCode = null,
                                            errorCode = e.errorCode,
                                            detail = "${formatExceptionDetail(e)} | بعد إعادة الدخول لم يتغير وجود الجهاز في قائمة الحظر",
                                            ssidCount = appliedSsidCount
                                        ),
                                        errorCode = e.errorCode,
                                        cause = e
                                    )
                                } else {
                                    throw RouterException(
                                        type = e.type,
                                        message = buildMacStageError(
                                            stage = "الإرسال ثم إعادة القراءة للتأكد (SSID=${ssid.index})",
                                            endpoint = endpoint,
                                            httpCode = null,
                                            errorCode = e.errorCode,
                                            detail = "خطأ الإرسال: ${formatExceptionDetail(e)} | خطأ التحقق: ${verifyErr ?: "غير معروف"}",
                                            ssidCount = appliedSsidCount
                                        ),
                                        errorCode = e.errorCode,
                                        cause = e
                                    )
                                }
                            }
                            throw RouterException(
                                type = e.type,
                                message = buildMacStageError(
                                    stage = "الإرسال (SSID=${ssid.index})",
                                    endpoint = endpoint,
                                    httpCode = null,
                                    errorCode = e.errorCode,
                                    detail = formatExceptionDetail(e),
                                    ssidCount = appliedSsidCount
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

                        if (errCode != null && isAuthOrSessionError(errCode)) {
                            if (!didReloginRetry) {
                                triggerReloginRetry = true
                                allSsidsOk = false
                                break
                            }
                            val base = mapHiLinkError(errCode)
                            throw RouterException(
                                type = base.type,
                                message = buildMacStageError(
                                    stage = "الإرسال (SSID=${ssid.index})",
                                    endpoint = endpoint,
                                    httpCode = code,
                                    errorCode = errCode,
                                    detail = base.message,
                                    ssidCount = appliedSsidCount
                                ),
                                errorCode = errCode,
                                cause = base
                            )
                        }

                        if (errCode == null && code in 200..299 && HiLinkXmlParser.isOkResponse(body)) {
                            continue
                        }

                        if (endpoint == MAC_FILTER_EX_ENDPOINT && (code == 404 || code == 405)) {
                            fallbackToLegacy = true
                            allSsidsOk = false
                            break
                        }

                        if (errCode != null) {
                            val base = mapHiLinkError(errCode)
                            throw RouterException(
                                type = base.type,
                                message = buildMacStageError(
                                    stage = "الإرسال (SSID=${ssid.index})",
                                    endpoint = endpoint,
                                    httpCode = code,
                                    errorCode = errCode,
                                    detail = base.message,
                                    ssidCount = appliedSsidCount
                                ),
                                errorCode = errCode,
                                cause = base
                            )
                        } else {
                            throw RouterException(
                                type = RouterErrorType.API_ERROR,
                                message = buildMacStageError(
                                    stage = "الإرسال (SSID=${ssid.index})",
                                    endpoint = endpoint,
                                    httpCode = code,
                                    errorCode = null,
                                    detail = "رفض الراوتر تعديل قائمة الحظر",
                                    ssidCount = appliedSsidCount
                                )
                            )
                        }
                    }

                    if (triggerReloginRetry) break
                    if (allSsidsOk) {
                        sendSucceeded = true
                        break
                    }
                    if (!fallbackToLegacy) break
                }

                if (triggerReloginRetry) {
                    didReloginRetry = true
                    try {
                        loginInternal(creds, isAutoRelogin = true)
                    } catch (reloginErr: RouterException) {
                        throw RouterException(
                            type = reloginErr.type,
                            message = buildMacStageError(
                                stage = "الإرسال (إعادة الدخول)",
                                endpoint = endpoint,
                                httpCode = lastHttpCode,
                                errorCode = reloginErr.errorCode,
                                detail = formatExceptionDetail(reloginErr),
                                ssidCount = appliedSsidCount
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
                            ssidCount = appliedSsidCount
                        ),
                        errorCode = lastErrCode,
                        cause = lastSendException
                    )
                }

                // Stage 3: Re-read blacklist from router to verify persistence
                if (!verifyAlreadyDone) {
                    val isNowBlocked: Boolean = try {
                        val verifiedState = fetchMacFilterStateInternal(creds.host, throwOnReadFailure = true)
                        verifiedState.allBlockedDevices().any {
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
                                ssidCount = appliedSsidCount
                            ),
                            errorCode = verifyErr.errorCode,
                            cause = verifyErr
                        )
                    }

                    if (isNowBlocked != block) {
                        val actionWord = if (block) "إضافة الجهاز إلى" else "إزالة الجهاز من"
                        throw RouterException(
                            type = RouterErrorType.API_ERROR,
                            message = buildMacStageError(
                                stage = "إعادة القراءة للتأكد",
                                endpoint = endpoint,
                                httpCode = lastHttpCode,
                                errorCode = lastErrCode,
                                detail = "أرجع الراوتر OK لكن تعذّر تأكيد $actionWord قائمة الحظر",
                                ssidCount = appliedSsidCount
                            )
                        )
                    }
                }

                val snapshot = fetchDashboardSnapshotInternal(creds)
                val updatedNotes = extraNotes + snapshot.diagnostics.notes
                return@withContext snapshot.copy(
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

    /**
     * Reads monthly and session/cumulative traffic stats independently without cross-mixing fields.
     * Auth/session errors propagate so auto-relogin triggers cleanly.
     */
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

        // Keep session, cumulative, and monthly values strictly separate (never cross-substitute!)
        val merged = TrafficStats(
            currentDownloadBytes = trafficStats?.currentDownloadBytes ?: 0L,
            currentUploadBytes = trafficStats?.currentUploadBytes ?: 0L,
            hasSessionStats = trafficStats?.hasSessionStats == true,
            totalDownloadBytes = trafficStats?.totalDownloadBytes ?: 0L,
            totalUploadBytes = trafficStats?.totalUploadBytes ?: 0L,
            hasCumulativeStats = trafficStats?.hasCumulativeStats == true,
            monthDownloadBytes = monthlyStats?.monthDownloadBytes ?: 0L,
            monthUploadBytes = monthlyStats?.monthUploadBytes ?: 0L,
            monthDurationSeconds = monthlyStats?.monthDurationSeconds ?: 0L,
            monthStartDate = monthlyStats?.monthStartDate,
            hasMonthlyStats = monthlyStats?.hasMonthlyStats == true,
            currentConnectSeconds = trafficStats?.currentConnectSeconds ?: 0L,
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
            if (errCode != null && isAuthOrSessionError(errCode)) {
                throw mapHiLinkError(errCode)
            }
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
            if (e.type == RouterErrorType.SESSION_EXPIRED ||
                e.type == RouterErrorType.UNAUTHORIZED ||
                e.type == RouterErrorType.TOKEN_ERROR
            ) {
                throw e
            }
            MonitoringFetchResult(
                failureReason = "$label: ${e.errorCode?.let { "كود $it - " } ?: ""}${e.message}"
            )
        } catch (e: Exception) {
            MonitoringFetchResult(
                failureReason = "$label: ${e.javaClass.simpleName}"
            )
        }
    }

    private fun fetchOptionalXmlPropagatingAuth(host: String, endpoint: String): String? {
        return try {
            val (code, body) = getRequest(host, endpoint)
            val errCode = HiLinkXmlParser.parseErrorCode(body)
            if (errCode != null) {
                if (isAuthOrSessionError(errCode)) {
                    throw mapHiLinkError(errCode)
                }
                return null
            }
            if (code in 200..299) body else null
        } catch (e: RouterException) {
            if (e.type == RouterErrorType.SESSION_EXPIRED ||
                e.type == RouterErrorType.UNAUTHORIZED ||
                e.type == RouterErrorType.TOKEN_ERROR
            ) {
                throw e
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchDashboardSnapshotInternal(creds: RouterCredentials): DashboardSnapshot {
        val localIp = localNetworkHelper.getLocalIpv4Address()
        val notes = mutableListOf<String>()

        // 1. Network status + signal + operator (all propagate auth/session errors)
        val statusResult = fetchFirstWorkingGet(
            host = creds.host,
            endpoints = listOf("/api/monitoring/status", "/api/monitoring/converged-status"),
            throwOnAuthError = true
        )
        val signalBody = fetchOptionalXmlPropagatingAuth(creds.host, "/api/device/signal")
        val plmnBody = fetchOptionalXmlPropagatingAuth(creds.host, "/api/net/current-plmn")
        val networkStatus = if (statusResult != null) {
            if (statusResult.usedFallback) {
                notes.add("استُخدم المسار البديل للحالة: ${statusResult.endpoint}")
            }
            HiLinkXmlParser.parseNetworkStatus(statusResult.body, signalBody, plmnBody)
        } else {
            notes.add("تعذّر قراءة حالة الشبكة من الراوتر.")
            NetworkStatus()
        }

        // 2. Traffic statistics (monthly & session/cumulative kept separate)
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
            endpoints = listOf("/api/lan/HostInfo", "/api/system/HostInfo", "/api/dhcp/dhcp_host_info"),
            throwOnAuthError = true
        )
        if (hostsResult?.usedFallback == true) {
            notes.add("استُخدم المسار البديل للأجهزة: ${hostsResult.endpoint}")
        }
        val connectedDevices = if (hostsResult != null) {
            HiLinkXmlParser.parseConnectedDevices(hostsResult.body, localIp, blockedMacSet)
        } else {
            notes.add("تعذّر قراءة قائمة الأجهزة المتصلة.")
            emptyList()
        }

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
                usedFallbackEndpoint = true,
                parseComplete = false,
                parseError = msg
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
            usedFallbackEndpoint = false,
            parseComplete = false,
            parseError = exFailure
        )
    }

    companion object {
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
     * Must be called while holding [routerMutex].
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
                loginInternal(creds, isAutoRelogin = true)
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
