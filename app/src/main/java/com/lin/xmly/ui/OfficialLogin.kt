package com.lin.xmly.ui

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.lin.xmly.api.CurrentUserResult
import com.lin.xmly.api.UserProfile
import com.lin.xmly.data.CookieStore
import com.lin.xmly.data.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text

/** Only the official site handles the SMS form and WeChat authorization.
 * No JavaScript bridge, form inspection, SMS permissions or external intents.
 */
@Composable
internal fun OfficialLogin(
    method: WebLoginMethod,
    verify: suspend (String, (String) -> Unit) -> CurrentUserResult,
    onVerified: (UserProfile, String) -> Unit,
    onClose: () -> Unit,
) = OfficialPage(method.url, method.label, method::allows, onClose,
    method = method, verify = verify, onVerified = onVerified)

@Composable
internal fun OfficialSubscription(albumId: Long, cookie: String, onClose: () -> Unit) {
    val url = "${AccountSession.ORIGIN}/album/$albumId"
    OfficialPage(url, "管理订阅", { it.startsWith("${AccountSession.ORIGIN}/") },
        onClose, albumCookie = cookie)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OfficialPage(
    urlToOpen: String,
    title: String,
    allows: (String) -> Boolean,
    onClose: () -> Unit,
    albumCookie: String? = null,
    method: WebLoginMethod? = null,
    verify: (suspend (String, (String) -> Unit) -> CurrentUserResult)? = null,
    onVerified: ((UserProfile, String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var validating by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val subscription = albumCookie != null
    var ready by remember(urlToOpen) { mutableStateOf(false) }
    val browser = remember(urlToOpen) {
        runCatching { WebView(context) }.getOrNull()?.apply {
            // WRAP_CONTENT collapses the official page's percentage-height login panel.
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                setSupportMultipleWindows(false)
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                // Use the desktop album layout for the in-page subscription controls.
                if (subscription) userAgentString = userAgentString
                    .replace("Android", "Linux").replace("Mobile", "").replace("; wv", "")
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    if (allows(request.url.toString())) return false
                    message = "该链接无法在此窗口打开，请返回喜马拉雅页面。"
                    return true
                }

                override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) {
                    if (!allows(url)) {
                        view.stopLoading()
                        failed = true
                        return
                    }
                    host = android.net.Uri.parse(url).host.orEmpty()
                    failed = false
                    loading = true
                    message = null
                }

                override fun onPageFinished(view: WebView, url: String) {
                    loading = false
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed = true
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                    if (request.isForMainFrame) failed = true
                }
            }
        }
    }
    // Both official pages use temporary WebView storage, separate from CookieStore.
    DisposableEffect(browser) {
        var active = true
        if (browser != null) {
            WebStorage.getInstance().deleteAllData()
            val manager = CookieManager.getInstance()
            manager.removeAllCookies {
                if (!active) return@removeAllCookies
                val cookies = albumCookie?.let(AccountSession::albumCookies).orEmpty()
                fun open() {
                    if (!active) return
                    ready = true
                    browser.loadUrl(urlToOpen)
                }
                if (cookies.isEmpty()) open()
                else {
                    var remaining = cookies.size
                    cookies.forEach { cookie ->
                        manager.setCookie(AccountSession.ORIGIN, cookie) {
                            if (--remaining == 0) open()
                        }
                    }
                }
            }
        }
        onDispose {
            active = false
            if (browser != null) {
                browser.stopLoading()
                browser.webViewClient = WebViewClient()
                browser.destroy()
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
            }
        }
    }

    fun finishLogin() {
        if (validating || browser == null || verify == null || onVerified == null) return
        // Read only the session scoped to the same Ximalaya origin that verifies it.
        val session = CookieManager.getInstance()
            .getCookie("https://www.ximalaya.com/revision/main/getCurrentUser").orEmpty()
        if (!CookieStore.looksValid(session)) {
            message = "尚未完成喜马拉雅登录，请先在网页上完成验证。"
            return
        }
        validating = true
        message = null
        scope.launch {
            var verifiedSession = session
            val result = try {
                verify(session) { verifiedSession = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                CurrentUserResult.Error("验证失败")
            }
            ensureActive()
            validating = false
            when (result) {
                is CurrentUserResult.LoggedIn -> onVerified(result.profile, verifiedSession)
                CurrentUserResult.NotLoggedIn -> message = "登录尚未生效，请完成授权后重试。"
                is CurrentUserResult.Error -> message = "账号验证失败，请检查网络后重试。"
            }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        Column(Modifier.fillMaxSize().background(XmlyColors.Card).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextAction(if (subscription) "返回" else "取消", action = onClose)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(title, style = XmlyType.Body, color = XmlyColors.TextPrimary)
                    if (host.isNotEmpty()) Text(host, style = XmlyType.Caption, color = XmlyColors.TextSecondary)
                }
                if (subscription) TextAction("完成并同步", accent = true, action = onClose)
                else TextAction(if (validating) "验证中" else "完成",
                    enabled = !validating && browser != null && ready, accent = true, action = ::finishLogin)
            }
            Row(Modifier.fillMaxWidth().background(XmlyColors.Bg).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(message ?: when {
                    browser == null -> "系统网页组件不可用，请更新 Android System WebView。"
                    failed -> "页面加载失败，请检查网络后重试。"
                    loading -> "正在打开喜马拉雅…"
                    subscription -> "在专辑标题下点「订阅」或「已订阅」，然后点「完成并同步」。可双指放大。"
                    host == "open.weixin.qq.com" -> "请用另一台设备上的微信扫码确认，授权成功后点「完成」。"
                    host == "www.ximalaya.com" || host == "m.ximalaya.com" ->
                        "如果已完成登录，请点右上角「完成」验证账号。"
                    else -> method?.help.orEmpty()
                }, Modifier.weight(1f).padding(vertical = 12.dp), style = XmlyType.Meta,
                    color = if (message != null || failed) XmlyColors.AccentDeep else XmlyColors.TextSecondary)
                if (browser != null) TextAction("重载", enabled = !validating && ready) {
                    failed = false
                    loading = true
                    message = null
                    browser.loadUrl(urlToOpen)
                }
            }
            if (browser != null) AndroidView(
                factory = {
                    when {
                        subscription -> DesktopPageFrame(browser, 1200)
                        method == WebLoginMethod.WeChat -> DesktopPageFrame(browser, 570)
                        else -> browser
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth().background(Color.White),
            )
        }
    }
}

// Scale the native child so the desktop page, touch events and accessibility share a viewport.
// The album toolbar sits far to the right of the play button on a fixed-width desktop layout.
private class DesktopPageFrame(private val browser: WebView, private val minWidthDp: Int) :
    FrameLayout(browser.context) {
    init {
        browser.pivotX = 0f
        browser.pivotY = 0f
        addView(browser)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val viewport = maxOf(width, (minWidthDp * resources.displayMetrics.density).roundToInt())
        val scale = width.coerceAtLeast(1).toFloat() / viewport
        browser.scaleX = scale
        browser.scaleY = scale
        browser.measure(
            MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((height / scale).roundToInt(), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(width, height)
    }
}
