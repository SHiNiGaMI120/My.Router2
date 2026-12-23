package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R

private const val ORANGE_ACCOUNT_URL = "https://www.orange.eg/myinternet"
private const val ORANGE_ALT_LOGIN_URL = "https://www.orange.eg/en/my-account/login"
private const val LOAD_TIMEOUT_MS = 20_000L
private const val MOBILE_BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OrangeAccountScreen(onBack: () -> Unit) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var autoRetried by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf(ORANGE_ACCOUNT_URL) }
    var pageTitle by remember { mutableStateOf("") }
    var timedOut by remember { mutableStateOf(false) }
    var extractedInfo by remember { mutableStateOf<String?>(null) }
    var extractedAt by remember { mutableStateOf("") }
    val context = LocalContext.current

    BackHandler {
        val current = webView
        if (current?.canGoBack() == true) current.goBack() else onBack()
    }

    LaunchedEffect(loading) {
        if (loading) {
            kotlinx.coroutines.delay(LOAD_TIMEOUT_MS)
            if (loading) {
                timedOut = true
                loading = false
                webView?.stopLoading()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.orange_web_back)
                        )
                    }
                    Text(
                        text = stringResource(R.string.orange_web_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        autoRetried = false
                        loadFailed = false
                        timedOut = false
                        loading = true
                        webView?.reload()
                    }) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.orange_web_refresh)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.orange_web_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                )
                if (extractedInfo != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(text = "باقة My Orange", style = MaterialTheme.typography.titleSmall)
                            Text(text = extractedInfo ?: "", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "آخر قراءة: " + extractedAt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Text(
                    text = "الرابط الحالي: " + currentUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                )
            }
        }

        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { context ->
                WebView(context).apply {
                    webView = this
                    setBackgroundColor(Color.WHITE)
                    settings.javaScriptEnabled = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.setSupportMultipleWindows(true)
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.userAgentString = MOBILE_BROWSER_USER_AGENT
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        settings.forceDark = android.webkit.WebSettings.FORCE_DARK_OFF
                    }
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = object : WebChromeClient() {
                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: android.os.Message?
                        ): Boolean {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport
                                ?: return false
                            transport.webView = this@apply
                            resultMsg.sendToTarget()
                            return true
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(
                            view: WebView?,
                            url: String?,
                            favicon: android.graphics.Bitmap?
                        ) {
                            loading = true
                            loadFailed = false
                            timedOut = false
                            if (!url.isNullOrBlank()) currentUrl = url
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            loading = false
                            autoRetried = false
                            CookieManager.getInstance().flush()
                            if (!url.isNullOrBlank()) currentUrl = url
                            pageTitle = view?.title ?: ""
                            // Read visible page text and extract remaining/usage if shown.
                            // No password is stored; this only reads what Orange displays.
                            view?.postDelayed({
                                if (!view.isAttachedToWindow) return@postDelayed
                                view.evaluateJavascript(
                                    "(function(){return document.body?document.body.innerText:'';})()"
                                ) { raw ->
                                    // evaluateJavascript returns a JSON-encoded string;
                                    // decode it properly so Arabic/escapes survive.
                                    val text = try {
                                        if (raw.isNullOrBlank() || raw == "null") ""
                                        else org.json.JSONArray("[" + raw + "]").optString(0, "")
                                    } catch (e: Exception) {
                                        ""
                                    }
                                    if (text.isBlank()) {
                                        // Page "finished" but rendered nothing (white hang):
                                        // surface the retry/alternate-login UI instead of
                                        // leaving a blank screen forever.
                                        timedOut = true
                                    }
                                    val patterns = listOf(
                                        Regex("(?i)([^\\n]{0,40}(متبقي|المتبقي|remaining|left)[^\\n]{0,60})"),
                                        Regex("(?i)([^\\n]{0,40}(استهلاك|المستهلك|used|usage)[^\\n]{0,60})"),
                                        Regex("(?i)(\\d+(?:[.,]\\d+)?\\s*(GB|جيجا|MB|ميجا)[^\\n]{0,40})")
                                    )
                                    val hits = patterns.flatMap { it.findAll(text).map { m -> m.value.trim() } }
                                        .filter { it.length in 3..120 }
                                        .distinct().take(4)
                                    if (hits.isNotEmpty()) {
                                        extractedInfo = hits.joinToString("\n")
                                        extractedAt = java.text.SimpleDateFormat(
                                            "HH:mm", java.util.Locale.US
                                        ).format(java.util.Date())
                                    }
                                }
                            }, 3500)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: android.webkit.WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                if (!autoRetried) {
                                    autoRetried = true
                                    view?.postDelayed({ view.reload() }, 800)
                                } else {
                                    loading = false
                                    loadFailed = true
                                }
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: android.webkit.WebResourceResponse?
                        ) {
                            if (request?.isForMainFrame == true &&
                                (errorResponse?.statusCode ?: 0) >= 400
                            ) {
                                loading = false
                                loadFailed = true
                            }
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val uri = request?.url ?: return true
                            // Follow every http/https redirect inside this same WebView
                            // (Orange redirects across its own subdomains during login).
                            // false = let this same WebView load it.
                            return !(uri.scheme == "https" || uri.scheme == "http")
                        }
                    }
                    loadUrl(ORANGE_ACCOUNT_URL)
                }
            },
            update = { view -> webView = view }
        )

        if (loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth().padding(8.dp)
            ) {
                CircularProgressIndicator()
                Text(
                    text = stringResource(R.string.orange_web_loading),
                    modifier = Modifier.padding(start = 10.dp)
                )
            }
        }
        if (loadFailed || timedOut) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(12.dp)
            ) {
                Text(
                    text = if (timedOut) "الصفحة علّقت أكثر من 20 ثانية" else stringResource(R.string.orange_web_error),
                    color = MaterialTheme.colorScheme.error
                )
                Text(text = "الرابط: " + currentUrl, style = MaterialTheme.typography.bodySmall)
                if (pageTitle.isNotBlank()) {
                    Text(text = "عنوان الصفحة: " + pageTitle, style = MaterialTheme.typography.bodySmall)
                }
                Row(modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = {
                        timedOut = false; loadFailed = false; autoRetried = false; loading = true
                        webView?.loadUrl(ORANGE_ACCOUNT_URL)
                    }) { Text(text = "إعادة المحاولة") }
                    Button(
                        onClick = {
                            timedOut = false; loadFailed = false; autoRetried = false; loading = true
                            webView?.loadUrl(ORANGE_ALT_LOGIN_URL)
                        },
                        modifier = Modifier.padding(start = 8.dp)
                    ) { Text(text = "دخول بديل") }
                }
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(ORANGE_ACCOUNT_URL))
                            )
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text(text = stringResource(R.string.orange_web_open_browser))
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }
}
