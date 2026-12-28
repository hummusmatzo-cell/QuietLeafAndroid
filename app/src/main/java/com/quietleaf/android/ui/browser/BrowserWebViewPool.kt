package com.quietleaf.android.ui.browser

import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.quietleaf.android.engine.NavigationStateMachine.BrowserSessionSnapshot
import com.quietleaf.android.security.SecurityGuard

/**
 * Activity-scoped single-slot WebView holder that preserves the live WebView
 * (cookies, DOM state, solved CAPTCHAs, scroll position, and full back/forward stack)
 * when navigating between Browser, Home, Settings, and Readers.
 *
 * Strictly bound to `(sessionId, temporarySession)`: switching sessions or
 * toggling private mode cleanly destroys the previous WebView and clears
 * temporary session data. Always call [destroyAll] from Activity disposal.
 */
class BrowserWebViewPool {
    private var entry: RetainedEntry? = null
    private val pendingRunnables = mutableListOf<Runnable>()

    private fun cancelTrackedRunnables(webView: WebView) {
        val snapshot = synchronized(pendingRunnables) {
            val copy = pendingRunnables.toList()
            pendingRunnables.clear()
            copy
        }
        for (r in snapshot) {
            webView.removeCallbacks(r)
        }
    }

    private data class RetainedEntry(
        val sessionId: Int,
        val temporarySession: Boolean,
        val webView: WebView
    )

    fun obtainOrCreate(
        sessionId: Int,
        temporarySession: Boolean,
        factory: () -> WebView
    ): Pair<WebView, Boolean> {
        val current = entry
        if (current != null &&
            current.sessionId == sessionId &&
            current.temporarySession == temporarySession
        ) {
            val wv = current.webView
            (wv.parent as? ViewGroup)?.removeView(wv)
            runCatching { wv.onResume() }
            return wv to false
        }
        destroyAll()
        val created = factory()
        entry = RetainedEntry(sessionId, temporarySession, created)
        return created to true
    }

    /**
     * Captures exact current URL, domain, scroll coordinates, back/forward index,
     * and Android WebView `saveState` bundle (zero Context/View references leaked).
     */
    fun captureSnapshot(webView: WebView): Pair<BrowserSessionSnapshot, Bundle> {
        val liveUrl = webView.url.orEmpty()
        val domain = SecurityGuard.extractHost(liveUrl)
        val bfList = runCatching { webView.copyBackForwardList() }.getOrNull()
        val snapshot = BrowserSessionSnapshot(
            url = liveUrl,
            domain = domain,
            scrollX = webView.scrollX.coerceAtLeast(0),
            scrollY = webView.scrollY.coerceAtLeast(0),
            historyIndex = bfList?.currentIndex?.coerceAtLeast(0) ?: 0,
            historySize = bfList?.size?.coerceAtLeast(0) ?: 0
        )
        val bundle = Bundle()
        runCatching { webView.saveState(bundle) }
        return snapshot to bundle
    }

    fun restoreScrollIfNeeded(webView: WebView, scrollX: Int, scrollY: Int) {
        if (scrollX <= 0 && scrollY <= 0) return
        cancelTrackedRunnables(webView)
        lateinit var immediateTask: Runnable
        immediateTask = Runnable {
            synchronized(pendingRunnables) { pendingRunnables.remove(immediateTask) }
            runCatching { webView.scrollTo(scrollX, scrollY) }
        }
        lateinit var delayedTask: Runnable
        delayedTask = Runnable {
            synchronized(pendingRunnables) { pendingRunnables.remove(delayedTask) }
            runCatching {
                if (webView.scrollY != scrollY || webView.scrollX != scrollX) {
                    webView.scrollTo(scrollX, scrollY)
                }
            }
        }
        synchronized(pendingRunnables) {
            pendingRunnables.add(immediateTask)
            pendingRunnables.add(delayedTask)
        }
        webView.post(immediateTask)
        webView.postDelayed(delayedTask, 220L)
    }

    fun checkpoint(sessionId: Int): Pair<BrowserSessionSnapshot, Bundle>? {
        val current = entry ?: return null
        if (current.sessionId != sessionId || current.temporarySession) return null
        return runCatching { captureSnapshot(current.webView) }.getOrNull()
    }

    fun detach(webView: WebView, temporarySession: Boolean): Pair<BrowserSessionSnapshot, Bundle>? {
        val current = entry
        if (current == null || current.webView !== webView) return null
        cancelTrackedRunnables(webView)
        val captured = runCatching { captureSnapshot(webView) }.getOrNull()
        (webView.parent as? ViewGroup)?.removeView(webView)
        runCatching {
            webView.onPause()
            if (!temporarySession) {
                CookieManager.getInstance().flush()
            }
        }
        return captured
    }

    fun destroyAll() {
        val current = entry ?: return
        entry = null
        val wv = current.webView
        runCatching {
            cancelTrackedRunnables(wv)
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.webViewClient = WebViewClient()
            wv.webChromeClient = null
            wv.setDownloadListener(null)
            wv.loadUrl("about:blank")
            if (current.temporarySession) {
                wv.clearCache(true)
                wv.clearHistory()
                wv.clearFormData()
                CookieManager.getInstance().removeSessionCookies(null)
                CookieManager.getInstance().flush()
            } else {
                CookieManager.getInstance().flush()
            }
            wv.removeAllViews()
            wv.destroy()
        }
    }
}
