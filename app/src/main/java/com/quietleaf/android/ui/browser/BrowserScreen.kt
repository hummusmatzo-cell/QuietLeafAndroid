package com.quietleaf.android.ui.browser

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.quietleaf.android.engine.BrowserAddressState
import com.quietleaf.android.engine.BrowserNavAction
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.HttpsSubresourceUpgrader
import com.quietleaf.android.engine.NavigationStateMachine.BrowserSessionSnapshot
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.ChapterNavigationResult
import com.quietleaf.android.engine.chapter.ChapterScan
import com.quietleaf.android.engine.chapter.WebExtractionScripts
import com.quietleaf.android.security.SecurityGuard
import com.quietleaf.android.ui.components.QuietLeafIcons
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LiquidGlassCapsule
import com.quietleaf.android.ui.theme.LiquidGlassCircle
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private fun applyWebViewTheme(wv: WebView, isDark: Boolean) {
    val bgHex = if (isDark) "#141414" else "#F9F9F7"
    runCatching { wv.setBackgroundColor(android.graphics.Color.parseColor(bgHex)) }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, isDark) }
    }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
        @Suppress("DEPRECATION")
        runCatching {
            WebSettingsCompat.setForceDark(
                wv.settings,
                if (isDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF
            )
        }
    }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
        @Suppress("DEPRECATION")
        runCatching {
            WebSettingsCompat.setForceDarkStrategy(
                wv.settings,
                WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
            )
        }
    }
    val scheme = if (isDark) "dark" else "light"
    runCatching {
        wv.evaluateJavascript(
            "(function(){try{document.documentElement.style.colorScheme='$scheme';var m=document.querySelector('meta[name=\"color-scheme\"]');if(!m){m=document.createElement('meta');m.name='color-scheme';if(document.head)document.head.appendChild(m);}m.content='$scheme';}catch(e){}})()",
            null
        )
    }
}

private fun runExtractNovel(
    wv: WebView,
    fallbackUrl: String,
    domVersion: Long,
    allowShortRetries: Boolean = true,
    onEmpty: (isChallenge: Boolean, isLocked: Boolean) -> Unit,
    onResult: (
        title: String,
        url: String,
        paragraphs: List<String>,
        nav: ChapterNavigationResult
    ) -> Unit
): () -> Unit {
    val currentUrl = wv.url ?: fallbackUrl
    val activeCancel = AtomicReference<(() -> Unit)?>(null)
    val initialCancel = ChapterScan.extractNovel(
        view = wv,
        fallbackUrl = currentUrl,
        allowShortRetries = allowShortRetries
    ) scan@{ raw ->
        if (raw.isNullOrBlank() || raw == "null") {
            onEmpty(false, false)
            return@scan
        }
        var detectedChallenge = false
        var detectedLocked = false
        var asyncStarted = false
        val parsed = runCatching {
            val unquoted = JSONObject("{\"v\":$raw}").getString("v")
            val obj = JSONObject(unquoted)
            detectedChallenge = obj.optBoolean("isChallengePage", false)
            detectedLocked = obj.optBoolean("isLocked", false)
            if (detectedChallenge || detectedLocked) return@runCatching false
            val title = obj.optString("title", "")
            val pageUrl = obj.optString("url", currentUrl)
            val arr = obj.optJSONArray("paragraphs")
            val list = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val pText = arr.optString(i, "").trim()
                    if (pText.isNotEmpty()) list.add(pText)
                }
            }
            if (PageContentClassifier.isValidNovelExtraction(pageUrl, list)) {
                val snapshot = WebExtractionScripts.parseNavSnapshotJson(obj, pageUrl, domVersion)
                val nav = ChapterNavigationEngine.analyze(snapshot)
                if (ChapterScan.needsAsyncNavEnrichment(nav)) {
                    asyncStarted = true
                    val enrichCancel = ChapterScan.enrichNavAsync(
                        view = wv,
                        baseSnapshot = snapshot,
                        baseNav = nav,
                        timeoutMs = 2_400L
                    ) { enrichedNav ->
                        activeCancel.set(null)
                        onResult(title, pageUrl, list, enrichedNav)
                    }
                    activeCancel.set(enrichCancel)
                } else {
                    onResult(title, pageUrl, list, nav)
                }
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!parsed && !asyncStarted) onEmpty(detectedChallenge, detectedLocked)
    }
    activeCancel.set(initialCancel)
    return {
        activeCancel.getAndSet(null)?.invoke()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    sessionId: Int,
    initialUrl: String,
    navRequestSeq: Long = 1L,
    webViewPool: BrowserWebViewPool = remember { BrowserWebViewPool() },
    savedSnapshot: BrowserSessionSnapshot = BrowserSessionSnapshot(),
    savedWebViewBundle: Bundle? = null,
    onSnapshotCaptured: (BrowserSessionSnapshot, Bundle?) -> Unit = { _, _ -> },
    temporarySession: Boolean = false,
    autoExtractKind: String?,
    autoExtractRequestId: Long = 0L,
    onAutoExtractConsumed: (Long) -> Unit,
    onCurrentUrlChanged: (String) -> Unit = {},
    onPageVisited: (title: String, url: String) -> Unit,
    onOpenSidebar: () -> Unit,
    onNavigateBack: () -> Unit,
    backHandlerEnabled: Boolean = true,
    onExtractNovel: (
        title: String,
        url: String,
        paragraphs: List<String>,
        nav: ChapterNavigationResult
    ) -> Unit
) {
    val p = LocalQuietLeafPalette.current
    val ctx = LocalContext.current
    val focusManager = LocalFocusManager.current

    val safeInitialUrl = remember(sessionId, initialUrl) {
        if (BrowserSessionController.classifyNavigation(initialUrl, isForMainFrame = true) == BrowserNavAction.ALLOW) {
            BrowserSessionController.upgradeHttpToHttpsIfRemote(initialUrl) ?: initialUrl
        } else {
            "https://www.google.com"
        }
    }

    var addressState by remember(sessionId, temporarySession) {
        mutableStateOf(
            BrowserAddressState(
                committedUrl = safeInitialUrl,
                inputText = safeInitialUrl,
                lastRequestedLoadUrl = safeInitialUrl,
                lastHandledExternalSeq = navRequestSeq
            )
        )
    }
    var fieldValue by remember(sessionId, temporarySession) {
        mutableStateOf(TextFieldValue(safeInitialUrl, TextRange(0)))
    }
    var isExtractingNovel by remember(sessionId, temporarySession) { mutableStateOf(false) }
    var autoExtractRunning by remember(sessionId, temporarySession) { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var showChallengeBanner by remember { mutableStateOf(false) }
    var showReaderPickerSheet by remember { mutableStateOf(false) }
    var webViewRef by remember(sessionId, temporarySession) { mutableStateOf<WebView?>(null) }

    val pageTokenRef = remember(sessionId, temporarySession) { AtomicInteger(0) }
    val upgradedHttpUrls = remember(sessionId, temporarySession) { mutableSetOf<String>() }
    var novelExtractCancel by remember(sessionId, temporarySession) { mutableStateOf<(() -> Unit)?>(null) }

    val latestAutoKind by rememberUpdatedState(autoExtractKind)
    val latestAutoReqId by rememberUpdatedState(autoExtractRequestId)
    val latestOnConsumed by rememberUpdatedState(onAutoExtractConsumed)
    val latestOnUrlChanged by rememberUpdatedState(onCurrentUrlChanged)
    val latestOnVisited by rememberUpdatedState(onPageVisited)
    val latestOnNovel by rememberUpdatedState(onExtractNovel)
    val latestAddressState by rememberUpdatedState(addressState)
    val latestTemporary by rememberUpdatedState(temporarySession)
    val latestOnSnapshotCaptured by rememberUpdatedState(onSnapshotCaptured)
    val latestSavedSnapshot by rememberUpdatedState(savedSnapshot)
    val latestSavedBundle by rememberUpdatedState(savedWebViewBundle)
    val latestIsDark by rememberUpdatedState(p.isDark)

    LaunchedEffect(p.isDark, webViewRef) {
        webViewRef?.let { applyWebViewTheme(it, p.isDark) }
    }

    // Keep TextFieldValue synced strictly when the user is NOT editing the address bar
    LaunchedEffect(addressState.inputText, addressState.isEditing) {
        if (!addressState.isEditing && fieldValue.text != addressState.inputText) {
            fieldValue = TextFieldValue(
                text = addressState.inputText,
                selection = TextRange(0)
            )
        }
    }

    fun startAutoExtractWithRetries(wv: WebView, kind: String, reqId: Long, token: Int, fallback: String) {
        if (kind != "novel") {
            autoExtractRunning = false
            latestOnConsumed(reqId)
            return
        }
        val delays = longArrayOf(650L, 1500L, 2700L, 4300L)
        autoExtractRunning = true
        fun attempt(idx: Int) {
            if (pageTokenRef.get() != token || latestAutoKind != kind || latestAutoReqId != reqId) {
                if (latestAutoKind == null) autoExtractRunning = false
                return
            }
            wv.postDelayed({
                if (pageTokenRef.get() != token || latestAutoKind != kind || latestAutoReqId != reqId) {
                    if (latestAutoKind == null) autoExtractRunning = false
                    return@postDelayed
                }
                if (latestAddressState.isChallengePage) {
                    autoExtractRunning = false
                    latestOnConsumed(reqId)
                    return@postDelayed
                }
                val isLast = idx == delays.lastIndex
                val domVer = token.toLong() * 10L + idx.toLong()
                novelExtractCancel?.invoke()
                novelExtractCancel = runExtractNovel(
                    wv = wv,
                    fallbackUrl = fallback,
                    domVersion = domVer,
                    allowShortRetries = false,
                    onEmpty = { isChallenge, isLocked ->
                        novelExtractCancel = null
                        if (pageTokenRef.get() != token || latestAutoKind != kind || latestAutoReqId != reqId) return@runExtractNovel
                        if (isChallenge) {
                            autoExtractRunning = false
                            addressState = latestAddressState.copy(isChallengePage = true, loadError = null)
                            latestOnConsumed(reqId)
                        } else if (isLocked) {
                            autoExtractRunning = false
                            latestOnConsumed(reqId)
                            feedbackMessage = "Глава закрыта (платная или нужен вход) — откройте её на сайте"
                        } else if (isLast) {
                            autoExtractRunning = false
                            latestOnConsumed(reqId)
                            feedbackMessage = "Глава не открылась автоматически — нажмите иконку книги справа вверху → «Читалка новелл»"
                        } else {
                            attempt(idx + 1)
                        }
                    },
                    onResult = { title, url, paragraphs, nav ->
                        novelExtractCancel = null
                        if (pageTokenRef.get() != token || latestAutoKind != kind || latestAutoReqId != reqId) return@runExtractNovel
                        autoExtractRunning = false
                        latestOnConsumed(reqId)
                        latestOnNovel(title, url, paragraphs, nav)
                    }
                )
            }, if (idx == 0) delays[0] else delays[idx] - delays[idx - 1])
        }
        attempt(0)
    }

    LaunchedEffect(feedbackMessage) {
        if (feedbackMessage != null) {
            delay(5_000L)
            feedbackMessage = null
        }
    }

    LaunchedEffect(addressState.isChallengePage) {
        if (addressState.isChallengePage) {
            showChallengeBanner = true
            delay(5_000L)
            showChallengeBanner = false
        } else {
            showChallengeBanner = false
        }
    }

    LaunchedEffect(addressState.loadError) {
        val currentErr = addressState.loadError ?: return@LaunchedEffect
        delay(5_000L)
        if (latestAddressState.loadError == currentErr) {
            addressState = latestAddressState.copy(loadError = null)
        }
    }

    BackHandler(enabled = backHandlerEnabled) {
        novelExtractCancel?.invoke()
        novelExtractCancel = null
        isExtractingNovel = false
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            autoExtractRunning = false
            wv.goBack()
        } else {
            onNavigateBack()
        }
    }

    DisposableEffect(sessionId, temporarySession) {
        onDispose {
            novelExtractCancel?.invoke()
            novelExtractCancel = null
            isExtractingNovel = false
            pageTokenRef.incrementAndGet()
            autoExtractRunning = false
            webViewRef?.let { wv ->
                val captured = webViewPool.detach(wv, temporarySession)
                if (captured != null) {
                    val (snap, bundle) = captured
                    latestOnSnapshotCaptured(snap, if (temporarySession) null else bundle)
                }
            }
            webViewRef = null
        }
    }

    val pendingScroll = remember(sessionId) { AtomicBoolean(true) }
    fun attachClients(wv: WebView) {
        wv.setDownloadListener { _, _, _, _, _ ->
            feedbackMessage = "Загрузка файлов отключена для безопасности"
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val cur = latestAddressState
                if (newProgress in 1..99 && kotlin.math.abs(newProgress - cur.progress) < 4) return
                addressState = BrowserSessionController.onProgressChanged(cur, newProgress)
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, false, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.deny()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (!isUserGesture || view == null || resultMsg == null) return false
                val hitExtra = view.hitTestResult?.extra?.trim().orEmpty()
                if (hitExtra.isNotEmpty() &&
                    BrowserSessionController.classifyNavigation(hitExtra, isForMainFrame = true) == BrowserNavAction.ALLOW
                ) {
                    val target = BrowserSessionController.upgradeHttpToHttpsIfRemote(hitExtra) ?: hitExtra
                    view.loadUrl(target)
                    return false
                }
                val transportWebView = WebView(view.context)
                val disposed = AtomicBoolean(false)
                fun disposeTransport() {
                    if (disposed.compareAndSet(false, true)) {
                        runCatching {
                            transportWebView.stopLoading()
                            transportWebView.removeAllViews()
                            transportWebView.destroy()
                        }
                    }
                }
                transportWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        popupView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val nextUrl = request?.url?.toString().orEmpty()
                        when (BrowserSessionController.classifyNavigation(nextUrl, isForMainFrame = true)) {
                            BrowserNavAction.ALLOW -> {
                                val target = BrowserSessionController.upgradeHttpToHttpsIfRemote(nextUrl) ?: nextUrl
                                view.post { view.loadUrl(target) }
                            }
                            BrowserNavAction.BLOCK_EXTERNAL_APP -> {
                                feedbackMessage = "Переход в стороннее приложение заблокирован"
                            }
                            BrowserNavAction.BLOCK_UNSAFE_SCHEME -> {
                                feedbackMessage = "Небезопасная ссылка заблокирована"
                            }
                        }
                        view.post { disposeTransport() }
                        return true
                    }
                }
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: run {
                    disposeTransport()
                    return false
                }
                transport.webView = transportWebView
                resultMsg.sendToTarget()
                view.postDelayed({ disposeTransport() }, 5_000L)
                return true
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request == null || request.isForMainFrame) return null
                if (!request.method.equals("GET", ignoreCase = true)) return null
                val rawUrl = request.url?.toString() ?: return null
                val httpsUrl = BrowserSessionController.upgradeHttpToHttpsIfRemote(rawUrl) ?: return null
                val res = HttpsSubresourceUpgrader.fetchHttpsUpgradedSubresource(
                    httpsUrl = httpsUrl,
                    requestHeaders = request.requestHeaders ?: emptyMap()
                ) ?: return null
                return WebResourceResponse(
                    res.mimeType,
                    res.charset,
                    res.statusCode,
                    res.reasonPhrase,
                    res.headers,
                    ByteArrayInputStream(res.bytes)
                )
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val next = request?.url?.toString() ?: return true
                val isMain = request.isForMainFrame
                if (isMain && next.startsWith("intent:", ignoreCase = true)) {
                    val fallback = PageContentClassifier.extractSafeIntentFallbackUrl(next)
                    if (fallback != null &&
                        BrowserSessionController.normalizeCompareUrl(fallback) !=
                        BrowserSessionController.normalizeCompareUrl(view?.url.orEmpty())
                    ) {
                        val safeFallback = BrowserSessionController.upgradeHttpToHttpsIfRemote(fallback) ?: fallback
                        view?.post { view.loadUrl(safeFallback) }
                        return true
                    }
                    feedbackMessage = "Переход в стороннее приложение заблокирован"
                    return true
                }
                return when (BrowserSessionController.classifyNavigation(next, isMain)) {
                    BrowserNavAction.BLOCK_EXTERNAL_APP -> {
                        if (isMain) feedbackMessage = "Переход в стороннее приложение заблокирован"
                        true
                    }
                    BrowserNavAction.BLOCK_UNSAFE_SCHEME -> {
                        if (isMain) feedbackMessage = "Небезопасная ссылка заблокирована"
                        true
                    }
                    // Upgrade remote HTTP main-frame navigations to HTTPS once per URL
                    BrowserNavAction.ALLOW -> {
                        if (isMain) {
                            val upgraded = BrowserSessionController.upgradeHttpToHttpsIfRemote(next)
                            if (upgraded != null && upgradedHttpUrls.add(next)) {
                                view?.post { view.loadUrl(upgraded) }
                                return true
                            }
                        }
                        false
                    }
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                handler?.cancel()
                val err = BrowserSessionController.classifyWebError(-11, "ssl")
                addressState = BrowserSessionController.onError(latestAddressState, err)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString().orEmpty()
                    val err = BrowserSessionController.classifyWebError(code, desc)
                    addressState = BrowserSessionController.onError(latestAddressState, err)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true && errorResponse != null) {
                    val status = errorResponse.statusCode
                    val reqUrl = request.url?.toString().orEmpty()
                    val title = view?.title.orEmpty()
                    val httpErr = BrowserSessionController.classifyHttpError(status, reqUrl, title)
                    if (httpErr != null) {
                        addressState = BrowserSessionController.onError(latestAddressState, httpErr)
                    } else if (status == 403 || status == 503 || status == 429) {
                        addressState = latestAddressState.copy(isChallengePage = true, loadError = null)
                    }
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                novelExtractCancel?.invoke()
                novelExtractCancel = null
                pageTokenRef.incrementAndGet()
                isExtractingNovel = false
                addressState = BrowserSessionController.onPageStarted(
                    state = latestAddressState,
                    url = url,
                    canBack = view?.canGoBack() == true,
                    canFwd = view?.canGoForward() == true
                )
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                val updated = BrowserSessionController.onUrlCommitted(
                    state = latestAddressState,
                    url = url,
                    title = view?.title.orEmpty(),
                    canBack = view?.canGoBack() == true,
                    canFwd = view?.canGoForward() == true
                )
                addressState = updated
                if (!url.isNullOrBlank() &&
                    BrowserSessionController.classifyNavigation(url, isForMainFrame = true) == BrowserNavAction.ALLOW
                ) {
                    latestOnUrlChanged(url)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                val updated = BrowserSessionController.onUrlCommitted(
                    state = latestAddressState,
                    url = url,
                    title = view?.title.orEmpty(),
                    canBack = view?.canGoBack() == true,
                    canFwd = view?.canGoForward() == true
                )
                addressState = updated
                if (!isReload &&
                    !url.isNullOrBlank() &&
                    BrowserSessionController.classifyNavigation(url, isForMainFrame = true) == BrowserNavAction.ALLOW
                ) {
                    latestOnUrlChanged(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val title = view?.title.orEmpty()
                val updated = BrowserSessionController.onPageFinished(
                    state = latestAddressState,
                    url = url,
                    title = title,
                    canBack = view?.canGoBack() == true,
                    canFwd = view?.canGoForward() == true
                )
                addressState = updated
                if (!latestTemporary) {
                    runCatching { CookieManager.getInstance().flush() }
                }
                view?.let { applyWebViewTheme(it, latestIsDark) }
                val validUrl = url?.takeIf {
                    BrowserSessionController.classifyNavigation(it, isForMainFrame = true) == BrowserNavAction.ALLOW
                }
                if (validUrl != null) {
                    latestOnUrlChanged(validUrl)
                    if (view != null && validUrl == latestSavedSnapshot.url && pendingScroll.getAndSet(false)) {
                        webViewPool.restoreScrollIfNeeded(view, latestSavedSnapshot.scrollX, latestSavedSnapshot.scrollY)
                    }
                    latestOnVisited(title, validUrl)
                }
                if (view != null) {
                    val token = pageTokenRef.get()
                    val fallback = validUrl ?: updated.committedUrl
                    val kind = latestAutoKind
                    val reqId = latestAutoReqId
                    if (kind != null && !updated.isChallengePage) {
                        startAutoExtractWithRetries(view, kind, reqId, token, fallback)
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.bg)
            .statusBarsPadding()
            .imePadding()
    ) {
        // Unified Liquid Glass top header with fixed-width slots to prevent ANY horizontal jitter
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiquidGlassCircle(
                size = 44.dp,
                contentDescription = "Открыть меню",
                onClick = {
                    focusManager.clearFocus()
                    onOpenSidebar()
                }
            ) {
                QuietLeafIcons.UnequalMenu(tint = p.ink, size = 18.dp)
            }

            LiquidGlassCapsule(
                height = 44.dp,
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 38.dp, height = 44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                focusManager.clearFocus()
                                val wv = webViewRef
                                if (wv != null && wv.canGoBack()) {
                                    autoExtractRunning = false
                                    wv.goBack()
                                } else {
                                    onNavigateBack()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        QuietLeafIcons.ChevronLeft(
                            tint = if (addressState.canGoBack) p.ink else p.secondary,
                            size = 17.dp
                        )
                    }
                    // Always reserved width so Forward never shifts the text field horizontally
                    Box(
                        modifier = Modifier
                            .size(width = 32.dp, height = 44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = addressState.canGoForward) {
                                focusManager.clearFocus()
                                autoExtractRunning = false
                                webViewRef?.goForward()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        QuietLeafIcons.ChevronRight(
                            tint = if (addressState.canGoForward) p.ink else p.secondary.copy(alpha = 0.35f),
                            size = 16.dp
                        )
                    }
                    BasicTextField(
                        value = fieldValue,
                        onValueChange = { next ->
                            fieldValue = next
                            addressState = BrowserSessionController.onUserTyping(addressState, next.text)
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = InterSansFont, color = p.ink, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(p.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                focusManager.clearFocus()
                                val transition = BrowserSessionController.onSubmitInput(addressState)
                                addressState = transition.state
                                transition.feedback?.let { feedbackMessage = it }
                                transition.loadUrlCommand?.let { target ->
                                    novelExtractCancel?.invoke()
                                    novelExtractCancel = null
                                    isExtractingNovel = false
                                    autoExtractRunning = false
                                    upgradedHttpUrls.clear()
                                    pageTokenRef.incrementAndGet()
                                    webViewRef?.loadUrl(target)
                                }
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 2.dp)
                            .onFocusChanged { focusState ->
                                addressState = BrowserSessionController.onFocusChanged(addressState, focusState.isFocused)
                                if (focusState.isFocused) {
                                    fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
                                } else if (fieldValue.text != addressState.committedUrl) {
                                    fieldValue = TextFieldValue(
                                        text = addressState.committedUrl,
                                        selection = TextRange(0)
                                    )
                                }
                            }
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 38.dp, height = 44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                focusManager.clearFocus()
                                val wv = webViewRef ?: return@clickable
                                if (addressState.isLoading) {
                                    wv.stopLoading()
                                    addressState = BrowserSessionController.onStopLoading(addressState)
                                } else {
                                    val target = addressState.committedUrl
                                    addressState = addressState.copy(loadError = null, isLoading = true, progress = 5)
                                    if (wv.url.isNullOrBlank()) {
                                        wv.loadUrl(target)
                                    } else {
                                        wv.reload()
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (addressState.isLoading) {
                            QuietLeafIcons.CloseX(tint = p.ink, size = 15.dp)
                        } else {
                            QuietLeafIcons.RefreshArrow(tint = p.secondary, size = 17.dp)
                        }
                    }
                }
            }

            // Compact top-bar Reader launcher (keeps webpage bottom 100% clean)
            LiquidGlassCircle(
                size = 44.dp,
                contentDescription = if (isExtractingNovel) "Отменить извлечение" else "Открыть в читалке",
                onClick = {
                    focusManager.clearFocus()
                    if (isExtractingNovel) {
                        novelExtractCancel?.invoke()
                        novelExtractCancel = null
                        isExtractingNovel = false
                        feedbackMessage = "Извлечение главы отменено"
                    } else {
                        showReaderPickerSheet = true
                    }
                }
            ) {
                if (isExtractingNovel) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = p.accent
                    )
                } else {
                    QuietLeafIcons.BookOpen(tint = p.ink, size = 18.dp)
                }
            }
        }

        // Fixed 2.dp progress track so loading start/finish never shifts the WebView vertically
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
        ) {
            if (addressState.isLoading || addressState.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { (addressState.progress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxSize(),
                    color = p.accent,
                    trackColor = p.divider
                )
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val (wv, isNew) = webViewPool.obtainOrCreate(sessionId, temporarySession) {
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.loadsImagesAutomatically = true
                            settings.blockNetworkImage = false
                            settings.blockNetworkLoads = false
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            @Suppress("DEPRECATION")
                            settings.allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            settings.allowUniversalAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            settings.saveFormData = false
                            @Suppress("DEPRECATION")
                            settings.databaseEnabled = !temporarySession
                            settings.setGeolocationEnabled(false)
                            settings.setSupportMultipleWindows(true)
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.safeBrowsingEnabled = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            // Disable automatic X-Requested-With package header leakage so CDNs
                            // and WAFs treat requests like a standard browser view.
                            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                                @Suppress("DEPRECATION")
                                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
                            }
                            // Keep unmodified system Chromium WebView User-Agent so UA and
                            // Sec-CH-UA client hints match (prevents Cloudflare Turnstile loops).
                            settings.cacheMode = if (temporarySession) {
                                WebSettings.LOAD_NO_CACHE
                            } else {
                                WebSettings.LOAD_DEFAULT
                            }
                            val wvSelf = this
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(wvSelf, !temporarySession)
                            }
                        }
                    }
                    attachClients(wv)
                    applyWebViewTheme(wv, latestIsDark)
                    if (isNew) {
                        val bundle = latestSavedBundle
                        val restored = !temporarySession && bundle != null &&
                            runCatching { wv.restoreState(bundle) != null }.getOrDefault(false)
                        if (restored) {
                            val liveUrl = wv.url?.takeIf { it.isNotBlank() } ?: safeInitialUrl
                            addressState = BrowserSessionController.onUrlCommitted(
                                state = latestAddressState.copy(
                                    committedUrl = liveUrl,
                                    inputText = liveUrl,
                                    lastRequestedLoadUrl = liveUrl,
                                    lastHandledExternalSeq = navRequestSeq
                                ),
                                url = liveUrl,
                                title = wv.title.orEmpty(),
                                canBack = wv.canGoBack(),
                                canFwd = wv.canGoForward()
                            )
                            webViewPool.restoreScrollIfNeeded(wv, latestSavedSnapshot.scrollX, latestSavedSnapshot.scrollY)
                            pageTokenRef.incrementAndGet()
                        } else {
                            wv.loadUrl(safeInitialUrl)
                        }
                    } else {
                        val liveUrl = wv.url?.takeIf { it.isNotBlank() } ?: safeInitialUrl
                        addressState = BrowserSessionController.onUrlCommitted(
                            state = latestAddressState.copy(
                                committedUrl = liveUrl,
                                inputText = liveUrl,
                                lastRequestedLoadUrl = liveUrl,
                                lastHandledExternalSeq = navRequestSeq
                            ),
                            url = liveUrl,
                            title = wv.title.orEmpty(),
                            canBack = wv.canGoBack(),
                            canFwd = wv.canGoForward()
                        )
                        webViewPool.restoreScrollIfNeeded(wv, latestSavedSnapshot.scrollX, latestSavedSnapshot.scrollY)
                        pageTokenRef.incrementAndGet()
                    }
                    webViewRef = wv
                    wv
                },
                update = { wv ->
                    webViewRef = wv
                    val transition = BrowserSessionController.onExternalNavigationRequest(
                        state = latestAddressState,
                        url = initialUrl,
                        requestSeq = navRequestSeq
                    )
                    if (transition.state != latestAddressState) {
                        addressState = transition.state
                    }
                    transition.feedback?.let { feedbackMessage = it }
                    transition.loadUrlCommand?.let { target ->
                        upgradedHttpUrls.clear()
                        pageTokenRef.incrementAndGet()
                        val safeTarget = BrowserSessionController.upgradeHttpToHttpsIfRemote(target) ?: target
                        wv.loadUrl(safeTarget)
                    }
                }
            )

            // Non-blocking status banners (all auto-dismiss after 5 seconds)
            val bannerBg = if (p.isDark) p.panel.copy(alpha = 0.94f) else p.panel.copy(alpha = 0.97f)
            val bannerBorder = if (p.isDark) p.glassBorder else p.composerBorder.copy(alpha = 0.75f)
            val challengeBorder = p.accent.copy(alpha = 0.45f)
            val bannerTextColor = p.ink
            val activeError = addressState.loadError
            when {
                showChallengeBanner && addressState.isChallengePage -> {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = bannerBg,
                        border = BorderStroke(0.7.dp, challengeBorder),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 18.dp, start = 20.dp, end = 20.dp)
                    ) {
                        Text(
                            text = "Сайт требует проверку (CAPTCHA) — пройдите её вручную",
                            fontFamily = InterSansFont,
                            fontSize = 12.5.sp,
                            color = bannerTextColor,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                        )
                    }
                }
                activeError != null -> {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = bannerBg,
                        border = BorderStroke(0.7.dp, bannerBorder),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 18.dp, start = 20.dp, end = 20.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = activeError.message,
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                color = bannerTextColor,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (activeError.canRetry) {
                                Text(
                                    text = "Повторить",
                                    fontFamily = InterSansFont,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = p.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            addressState = addressState.copy(loadError = null, isLoading = true, progress = 5)
                                            webViewRef?.reload()
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                isExtractingNovel -> {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = bannerBg,
                        border = BorderStroke(0.7.dp, bannerBorder),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 18.dp, start = 20.dp, end = 20.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = p.accent
                            )
                            Text(
                                text = "Извлечение текста главы…",
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                color = bannerTextColor
                            )
                            Text(
                                text = "Отмена",
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = p.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable {
                                        novelExtractCancel?.invoke()
                                        novelExtractCancel = null
                                        isExtractingNovel = false
                                        feedbackMessage = "Извлечение главы отменено"
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                autoExtractRunning && autoExtractKind != null -> {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = bannerBg,
                        border = BorderStroke(0.7.dp, bannerBorder),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 18.dp, start = 20.dp, end = 20.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = p.accent
                            )
                            Text(
                                text = "Загрузка следующей главы…",
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                color = bannerTextColor
                            )
                            Text(
                                text = "Отмена",
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = p.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable {
                                        autoExtractRunning = false
                                        latestOnConsumed(latestAutoReqId)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                feedbackMessage != null -> {
                    feedbackMessage?.let { msg ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = bannerBg,
                            border = BorderStroke(0.7.dp, bannerBorder),
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = 18.dp, start = 20.dp, end = 20.dp)
                        ) {
                            Text(
                                text = msg,
                                fontFamily = InterSansFont,
                                fontSize = 13.sp,
                                color = bannerTextColor,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

        }
    }

    if (showReaderPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showReaderPickerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = p.bg,
            dragHandle = null,
            shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassCircle(
                        size = 42.dp,
                        onClick = { showReaderPickerSheet = false },
                        contentDescription = "Закрыть"
                    ) {
                        QuietLeafIcons.CloseX(tint = p.ink, size = 16.dp)
                    }
                    Text(
                        text = "Открыть в читалке",
                        fontFamily = InterSansFont,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.size(42.dp))
                }

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = p.panel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .clickable {
                                    showReaderPickerSheet = false
                                    novelExtractCancel?.invoke()
                                    novelExtractCancel = null
                                    val wv = webViewRef ?: run {
                                        isExtractingNovel = false
                                        feedbackMessage = "Браузер ещё загружается"
                                        return@clickable
                                    }
                                    autoExtractRunning = false
                                    latestOnConsumed(latestAutoReqId)
                                    val opToken = pageTokenRef.get()
                                    isExtractingNovel = true
                                    novelExtractCancel = runExtractNovel(
                                        wv = wv,
                                        fallbackUrl = addressState.committedUrl,
                                        domVersion = opToken.toLong(),
                                        allowShortRetries = true,
                                        onEmpty = { isChallenge, isLocked ->
                                            novelExtractCancel = null
                                            if (pageTokenRef.get() != opToken) {
                                                isExtractingNovel = false
                                                return@runExtractNovel
                                            }
                                            isExtractingNovel = false
                                            if (isChallenge) {
                                                addressState = addressState.copy(isChallengePage = true, loadError = null)
                                            } else if (isLocked) {
                                                feedbackMessage = "Глава закрыта (платная или нужен вход) — откройте её на сайте"
                                            } else {
                                                feedbackMessage = "На этой странице нет главы новеллы — откройте текст главы"
                                            }
                                        },
                                        onResult = { title, url, paragraphs, nav ->
                                            novelExtractCancel = null
                                            if (pageTokenRef.get() != opToken) {
                                                isExtractingNovel = false
                                                return@runExtractNovel
                                            }
                                            isExtractingNovel = false
                                            latestOnNovel(title, url, paragraphs, nav)
                                        }
                                    )
                                }
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            QuietLeafIcons.BookOpen(tint = p.ink, size = 20.dp)
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "Читалка новелл",
                                fontFamily = InterSansFont,
                                fontSize = 17.sp,
                                color = p.ink,
                                modifier = Modifier.weight(1f)
                            )
                            QuietLeafIcons.ChevronRight(tint = p.secondary, size = 15.dp)
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = p.divider,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .clickable {
                                    showReaderPickerSheet = false
                                    val u = addressState.committedUrl
                                    if (SecurityGuard.isSafeWebUrl(u) && !PageContentClassifier.isBlockedExternalAppUrl(u)) {
                                        runCatching {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                                        }.onFailure {
                                            feedbackMessage = "Не удалось открыть внешний браузер"
                                        }
                                    } else {
                                        feedbackMessage = "Небезопасная или сторонняя ссылка заблокирована"
                                    }
                                }
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            QuietLeafIcons.CompassGlobe(tint = p.ink, size = 20.dp)
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "Открыть во внешнем браузере",
                                fontFamily = InterSansFont,
                                fontSize = 17.sp,
                                color = p.ink,
                                modifier = Modifier.weight(1f)
                            )
                            QuietLeafIcons.ChevronRight(tint = p.secondary, size = 15.dp)
                        }
                    }
                }
            }
        }
    }
}
