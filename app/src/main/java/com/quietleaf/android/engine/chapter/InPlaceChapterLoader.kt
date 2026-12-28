package com.quietleaf.android.engine.chapter

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.view.View
import android.view.ViewGroup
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
import android.widget.FrameLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.quietleaf.android.engine.BrowserNavAction
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.HttpsSubresourceUpgrader
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.security.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

data class LoadedNovelPayload(
    val title: String,
    val url: String,
    val paragraphs: List<String>,
    val nav: ChapterNavigationResult
)

private sealed class InPlaceOutcome<out T> {
    data class Success<T>(val data: T) : InPlaceOutcome<T>()
    data class Failure(val reason: String) : InPlaceOutcome<Nothing>()
}

/**
 * Loads the next/previous/selected chapter inside a hardened, short-lived off-screen WebView
 * so the user NEVER gets kicked out of Novel Reader into the Browser.
 *
 * Strictly enforces WebView security settings, respects normal vs. private session cookies,
 * fails fast on CAPTCHA/challenge walls or network errors with clear Russian messages,
 * and always destroys the WebView on completion, timeout, error, or cancellation.
 */
object InPlaceChapterLoader {
    private const val NOVEL_LOAD_TIMEOUT_MS = 25_000L
    private const val CHALLENGE_MSG = "Сайт требует проверку (CAPTCHA) — откройте главу в браузере"
    private const val ACCESS_BLOCKED_MSG = "Сайт ограничил доступ через Cloudflare/WAF — откройте во внешнем браузере"
    private const val LOCKED_MSG = "Глава закрыта (платная или нужен вход) — откройте её на сайте"
    private val POLL_DELAYS_MS = longArrayOf(600L, 1500L, 3000L, 5200L, 8000L, 11500L)

    @Volatile
    private var hostContainerRef: WeakReference<ViewGroup>? = null

    fun attachHostContainer(container: ViewGroup?) {
        hostContainerRef = container?.let { WeakReference(it) }
    }

    suspend fun loadNovelChapter(
        context: Context,
        targetUrl: String,
        temporarySession: Boolean = false,
        nativeAction: ChapterNavAction? = null,
        knownChapters: List<ChapterListItem> = emptyList()
    ): Result<LoadedNovelPayload> {
        if (!SecurityGuard.isSafeWebUrl(targetUrl) || PageContentClassifier.isBlockedExternalAppUrl(targetUrl)) {
            return Result.failure(IllegalArgumentException("Небезопасная ссылка главы"))
        }
        val first = loadNovelChapterOnce(context, targetUrl, temporarySession, nativeAction, knownChapters)
        if (first.isSuccess) return first
        val err = first.exceptionOrNull()
        val msg = err?.localizedMessage.orEmpty()
        val isNonRetryable = err is IllegalArgumentException ||
            msg == CHALLENGE_MSG ||
            msg == ACCESS_BLOCKED_MSG ||
            msg == LOCKED_MSG
        if (isNonRetryable) return first
        return loadNovelChapterOnce(context, targetUrl, temporarySession, nativeAction, knownChapters)
    }

    private suspend fun loadNovelChapterOnce(
        context: Context,
        targetUrl: String,
        temporarySession: Boolean = false,
        nativeAction: ChapterNavAction? = null,
        knownChapters: List<ChapterListItem> = emptyList()
    ): Result<LoadedNovelPayload> {
        val safeTargetUrl = BrowserSessionController.upgradeHttpToHttpsIfRemote(targetUrl) ?: targetUrl
        val isNativeSwitch = nativeAction != null && nativeAction.url.isNullOrBlank()
        val previousSourceUrl = targetUrl.substringBefore('#').trimEnd('/')
        val activeAsyncCancel = AtomicReference<(() -> Unit)?>(null)
        val extractionCommitted = AtomicBoolean(false)
        val outcome = withTimeoutOrNull(NOVEL_LOAD_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                loadWithHardenedWebView(
                    context = context,
                    targetUrl = safeTargetUrl,
                    temporarySession = temporarySession,
                    nativeAction = nativeAction,
                    extractionCommitted = extractionCommitted,
                    onCleanup = { activeAsyncCancel.getAndSet(null)?.invoke() }
                ) { wv, fallbackUrl, attemptIdx, onDone ->
                    val domVer = attemptIdx.toLong() + 1L
                    wv.evaluateJavascript(WebExtractionScripts.EXTRACT_NOVEL_JS) { raw ->
                        if (raw.isNullOrBlank() || raw == "null") {
                            onDone(null)
                            return@evaluateJavascript
                        }
                        var asyncStarted = false
                        val parsed = runCatching {
                            val unquoted = JSONObject("{\"v\":$raw}").getString("v")
                            val obj = JSONObject(unquoted)
                            if (obj.optBoolean("isAccessBlocked", false)) {
                                return@runCatching InPlaceOutcome.Failure(ACCESS_BLOCKED_MSG)
                            }
                            if (obj.optBoolean("isChallengePage", false)) {
                                return@runCatching InPlaceOutcome.Failure(CHALLENGE_MSG)
                            }
                            if (obj.optBoolean("isLocked", false)) {
                                return@runCatching InPlaceOutcome.Failure(LOCKED_MSG)
                            }
                            val title = obj.optString("title", "")
                            val pageUrl = obj.optString("url", fallbackUrl)
                            if (isNativeSwitch &&
                                attemptIdx < POLL_DELAYS_MS.lastIndex &&
                                pageUrl.substringBefore('#').trimEnd('/').equals(previousSourceUrl, ignoreCase = true)
                            ) {
                                return@runCatching null
                            }
                            val arr = obj.optJSONArray("paragraphs")
                            val list = mutableListOf<String>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val t = arr.optString(i, "").trim()
                                    if (t.isNotEmpty()) list.add(t)
                                }
                            }
                            if (!PageContentClassifier.isValidNovelExtraction(pageUrl, list)) {
                                null
                            } else {
                                val snapshot = WebExtractionScripts.parseNavSnapshotJson(obj, pageUrl, domVer)
                                val baseNav = ChapterNavigationEngine.analyze(snapshot)
                                val mergedNav = ChapterNavigationEngine.mergeWithKnownChapterList(
                                    currentUrl = pageUrl,
                                    nav = baseNav,
                                    knownChapters = knownChapters
                                )
                                if (ChapterScan.needsAsyncNavEnrichment(mergedNav)) {
                                    extractionCommitted.set(true)
                                    asyncStarted = true
                                    activeAsyncCancel.getAndSet(null)?.invoke()
                                    val cancel = ChapterScan.enrichNavAsync(
                                        view = wv,
                                        baseSnapshot = snapshot,
                                        baseNav = mergedNav,
                                        timeoutMs = 2_500L
                                    ) { enrichedNav ->
                                        activeAsyncCancel.set(null)
                                        val finalNav = ChapterNavigationEngine.mergeWithKnownChapterList(
                                            currentUrl = pageUrl,
                                            nav = enrichedNav,
                                            knownChapters = knownChapters
                                        )
                                        onDone(InPlaceOutcome.Success(LoadedNovelPayload(title, pageUrl, list, finalNav)))
                                    }
                                    activeAsyncCancel.set(cancel)
                                    null
                                } else {
                                    extractionCommitted.set(true)
                                    InPlaceOutcome.Success(LoadedNovelPayload(title, pageUrl, list, mergedNav))
                                }
                            }
                        }.getOrNull()
                        if (!asyncStarted) {
                            onDone(parsed)
                        }
                    }
                }
            }
        }
        return when (outcome) {
            is InPlaceOutcome.Success -> Result.success(outcome.data)
            is InPlaceOutcome.Failure -> Result.failure(IllegalStateException(outcome.reason))
            null -> Result.failure(IllegalStateException("Превышено время ожидания главы — откройте в браузере"))
        }
    }

    private fun buildNativeActionJs(action: ChapterNavAction): String? {
        if (!action.selectSelector.isNullOrBlank() && !action.selectValue.isNullOrBlank()) {
            val selQ = JSONObject.quote(action.selectSelector)
            val valQ = JSONObject.quote(action.selectValue)
            return """(function(){try{var s=document.querySelector($selQ);if(!s)return 'missing';s.value=$valQ;if(s.value!==$valQ){for(var i=0;i<s.options.length;i++){if(s.options[i].value===$valQ||s.options[i].getAttribute('data-chapter-id')===$valQ){s.selectedIndex=i;break;}}}if(typeof Event==='function'){s.dispatchEvent(new Event('input',{bubbles:true}));s.dispatchEvent(new Event('change',{bubbles:true}));}return 'ok';}catch(e){return 'err';}})()"""
        }
        if (!action.clickSelector.isNullOrBlank()) {
            val clkQ = JSONObject.quote(action.clickSelector)
            return """(function(){try{var el=document.querySelector($clkQ);if(!el)return 'missing';el.click();return 'ok';}catch(e){return 'err';}})()"""
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> loadWithHardenedWebView(
        context: Context,
        targetUrl: String,
        temporarySession: Boolean,
        nativeAction: ChapterNavAction? = null,
        extractionCommitted: AtomicBoolean = AtomicBoolean(false),
        onCleanup: () -> Unit = {},
        extractor: (WebView, String, Int, (InPlaceOutcome<T>?) -> Unit) -> Unit
    ): InPlaceOutcome<T> = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        val nativeActionFired = AtomicBoolean(nativeAction == null || !nativeAction.url.isNullOrBlank())
        val pollToken = AtomicInteger(0)
        val upgradedHttpUrls = mutableSetOf<String>()
        val pendingRunnables = mutableListOf<Runnable>()
        val host = hostContainerRef?.get()?.takeIf { it.isAttachedToWindow }
        val wv = WebView(host?.context ?: context.applicationContext)

        fun scheduleOnView(delayMs: Long, block: () -> Unit) {
            if (finished.get()) return
            lateinit var task: Runnable
            task = Runnable {
                synchronized(pendingRunnables) { pendingRunnables.remove(task) }
                if (!finished.get()) block()
            }
            synchronized(pendingRunnables) { pendingRunnables.add(task) }
            wv.postDelayed(task, delayMs)
        }

        fun cancelTrackedRunnables() {
            val snapshot = synchronized(pendingRunnables) {
                val copy = pendingRunnables.toList()
                pendingRunnables.clear()
                copy
            }
            for (r in snapshot) {
                wv.removeCallbacks(r)
            }
        }

        fun cleanupAndResume(value: InPlaceOutcome<T>) {
            if (finished.compareAndSet(false, true)) {
                pollToken.incrementAndGet()
                runCatching {
                    onCleanup()
                    cancelTrackedRunnables()
                    wv.stopLoading()
                    wv.webViewClient = WebViewClient()
                    wv.webChromeClient = null
                    wv.setDownloadListener(null)
                    wv.loadUrl("about:blank")
                    if (temporarySession) {
                        wv.clearCache(true)
                        wv.clearHistory()
                    }
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.removeAllViews()
                    wv.destroy()
                }
                if (cont.isActive) {
                    cont.resume(value)
                }
            }
        }

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                pollToken.incrementAndGet()
                wv.post {
                    runCatching {
                        onCleanup()
                        cancelTrackedRunnables()
                        wv.stopLoading()
                        wv.webViewClient = WebViewClient()
                        wv.webChromeClient = null
                        wv.setDownloadListener(null)
                        wv.loadUrl("about:blank")
                        if (temporarySession) {
                            wv.clearCache(true)
                            wv.clearHistory()
                        }
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        wv.removeAllViews()
                        wv.destroy()
                    }
                }
            }
        }

        // Attach invisibly to live Activity DecorView when available so Chromium keeps
        // requestAnimationFrame and IntersectionObserver active for lazy panels & SPA hydration.
        val targetW = host?.width?.takeIf { it > 0 } ?: 1080
        val targetH = host?.height?.takeIf { it > 0 } ?: 1920
        if (host != null) {
            wv.alpha = 0.01f
            wv.translationX = 0f
            wv.isFocusable = false
            wv.isClickable = false
            wv.setOnTouchListener { _, _ -> true }
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            runCatching {
                host.addView(wv, 0, FrameLayout.LayoutParams(-1, -1))
                wv.post {
                    if (wv.width <= 0 || wv.height <= 0) {
                        wv.measure(
                            View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(targetH, View.MeasureSpec.EXACTLY)
                        )
                        wv.layout(0, 0, targetW, targetH)
                    }
                    runCatching {
                        wv.onResume()
                        wv.resumeTimers()
                        wv.evaluateJavascript("try{if(typeof Event==='function')window.dispatchEvent(new Event('resize'));}catch(e){}", null)
                    }
                }
            }.onFailure {
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(targetH, View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, targetW, targetH)
            }
        } else {
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(targetH, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, targetW, targetH)
        }

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            loadWithOverviewMode = true
            useWideViewPort = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            saveFormData = false
            @Suppress("DEPRECATION")
            databaseEnabled = !temporarySession
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            safeBrowsingEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(this, emptySet())
            }
            cacheMode = if (temporarySession) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            // Keep unmodified system Chromium WebView User-Agent so UA and Client Hints stay consistent
        }
        wv.onResume()
        wv.resumeTimers()
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, !temporarySession)
        }
        wv.setDownloadListener { _, _, _, _, _ -> }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                callback?.invoke(origin, false, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.deny()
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
                val action = BrowserSessionController.classifyNavigation(next, request.isForMainFrame)
                if (action != BrowserNavAction.ALLOW) return true
                if (request.isForMainFrame) {
                    val upgraded = BrowserSessionController.upgradeHttpToHttpsIfRemote(next)
                    if (upgraded != null && upgradedHttpUrls.add(next)) {
                        view?.post { view.loadUrl(upgraded) }
                        return true
                    }
                }
                return false
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.cancel()
                val err = BrowserSessionController.classifyWebError(-11, "ssl")
                cleanupAndResume(InPlaceOutcome.Failure(err.message))
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString().orEmpty()
                    if (desc.contains("ERR_ABORTED", ignoreCase = true)) return
                    val err = BrowserSessionController.classifyWebError(code, desc)
                    cleanupAndResume(InPlaceOutcome.Failure(err.message))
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
                    if (httpErr == null && (status == 403 || status == 503 || status == 429)) {
                        cleanupAndResume(InPlaceOutcome.Failure(CHALLENGE_MSG))
                    } else if (httpErr != null && status >= 404) {
                        cleanupAndResume(InPlaceOutcome.Failure(httpErr.message))
                    }
                }
            }

            private fun startPolling(view: WebView, fallback: String) {
                if (extractionCommitted.get()) return
                if (nativeAction != null && nativeAction.url.isNullOrBlank() && nativeActionFired.compareAndSet(false, true)) {
                    val actionJs = buildNativeActionJs(nativeAction)
                    if (actionJs != null) {
                        view.evaluateJavascript(actionJs) { res ->
                            if (finished.get()) return@evaluateJavascript
                            if (res == "\"missing\"" || res == "\"err\"") {
                                cleanupAndResume(InPlaceOutcome.Failure("Не удалось выполнить переключение главы на странице — откройте в браузере"))
                            } else {
                                // Allow SPA navigation or full reload triggered by the site's native handler
                                scheduleOnView(1200L) {
                                    if (!finished.get()) {
                                        startPolling(view, view.url ?: fallback)
                                    }
                                }
                            }
                        }
                        return
                    }
                }
                val token = pollToken.incrementAndGet()
                val title = view.title.orEmpty()
                BrowserSessionController.detectAccessBlock(fallback, title)?.let { blocked ->
                    cleanupAndResume(InPlaceOutcome.Failure(blocked.message))
                    return
                }
                if (BrowserSessionController.detectChallengePage(fallback, title)) {
                    cleanupAndResume(InPlaceOutcome.Failure(CHALLENGE_MSG))
                    return
                }
                fun poll(idx: Int) {
                    if (finished.get() || pollToken.get() != token) return
                    val delayMs = if (idx == 0) POLL_DELAYS_MS[0] else POLL_DELAYS_MS[idx] - POLL_DELAYS_MS[idx - 1]
                    scheduleOnView(delayMs) {
                        if (finished.get() || pollToken.get() != token) return@scheduleOnView
                        extractor(view, fallback, idx) { result ->
                            if (finished.get() || pollToken.get() != token) return@extractor
                            if (result != null) {
                                cleanupAndResume(result)
                            } else if (idx == POLL_DELAYS_MS.lastIndex) {
                                cleanupAndResume(InPlaceOutcome.Failure("Не удалось извлечь содержимое главы — откройте в браузере"))
                            } else {
                                poll(idx + 1)
                            }
                        }
                    }
                }
                poll(0)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                if (finished.get() || extractionCommitted.get() || view == null) return
                // Fallback trigger in case third-party ads/pixels stall onPageFinished indefinitely
                val fallback = url ?: targetUrl
                val commitToken = pollToken.get()
                scheduleOnView(1600L) {
                    if (!finished.get() && !extractionCommitted.get() && pollToken.get() == commitToken) {
                        startPolling(view, fallback)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (finished.get() || extractionCommitted.get() || view == null) return
                startPolling(view, url ?: targetUrl)
            }
        }

        wv.onResume()
        wv.resumeTimers()
        wv.loadUrl(targetUrl)
    }
}
