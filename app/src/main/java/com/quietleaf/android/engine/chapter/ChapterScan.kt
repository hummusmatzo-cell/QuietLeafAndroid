package com.quietleaf.android.engine.chapter

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.WebView
import com.quietleaf.android.engine.PageContentClassifier
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Dedicated, non-scrolling, bounded text extraction helper for novel chapters.
 * Evaluates [WebExtractionScripts.EXTRACT_NOVEL_JS] immediately (attempt 0)
 * and returns a cancel handle so callers can abort cleanly at any time.
 */
object ChapterScan {
    private val NOVEL_RETRY_DELAYS_MS = longArrayOf(350L, 850L, 1500L)
    private const val NOVEL_HARD_TIMEOUT_MS = 5_000L
    private const val ASYNC_NAV_POLL_MS = 180L
    private val asyncNavSeq = AtomicLong(1L)

    fun needsAsyncNavEnrichment(nav: ChapterNavigationResult): Boolean =
        (nav.prevUrl == null &&
            nav.nextUrl == null &&
            nav.prevAction?.isActionable != true &&
            nav.nextAction?.isActionable != true) ||
            nav.chapterList.isEmpty()

    /**
     * Runs a short, bounded, same-origin async fetch inside the already-loaded WebView
     * to discover lazy chapter lists (e.g. WebNovel get-chapter-list / catalog HTML)
     * when the synchronous DOM snapshot lacked prev/next or TOC entries.
     */
    fun enrichNavAsync(
        view: WebView,
        baseSnapshot: PageNavSnapshot,
        baseNav: ChapterNavigationResult,
        timeoutMs: Long = 2_400L,
        onDone: (ChapterNavigationResult) -> Unit
    ): () -> Unit {
        val handler = Handler(Looper.getMainLooper())
        val settled = AtomicBoolean(false)
        val token = "ql_nav_${SystemClock.uptimeMillis()}_${asyncNavSeq.incrementAndGet()}"
        val mainFrame = view.url?.substringBefore('#')
        var pollTask: Runnable? = null

        val timeoutTask = Runnable {
            if (settled.compareAndSet(false, true)) {
                pollTask?.let { handler.removeCallbacks(it) }
                pollTask = null
                onDone(baseNav)
            }
        }
        handler.postDelayed(timeoutTask, timeoutMs)

        fun finishWith(nav: ChapterNavigationResult) {
            if (settled.compareAndSet(false, true)) {
                handler.removeCallbacks(timeoutTask)
                pollTask?.let { handler.removeCallbacks(it) }
                pollTask = null
                onDone(nav)
            }
        }

        val started = runCatching {
            view.evaluateJavascript(WebExtractionScripts.buildStartAsyncNavJs(token), null)
            true
        }.getOrDefault(false)
        if (!started) {
            finishWith(baseNav)
            return {}
        }

        fun schedulePoll() {
            if (settled.get()) return
            val task = Runnable {
                if (settled.get()) return@Runnable
                val curFrame = view.url?.substringBefore('#')
                if (mainFrame != null && curFrame != null && curFrame != mainFrame) {
                    finishWith(baseNav)
                    return@Runnable
                }
                val evalOk = runCatching {
                    view.evaluateJavascript(WebExtractionScripts.buildPollAsyncNavJs(token)) { raw ->
                        if (settled.get()) return@evaluateJavascript
                        if (raw.isNullOrBlank() || raw == "null") {
                            schedulePoll()
                            return@evaluateJavascript
                        }
                        val obj = runCatching {
                            val unquoted = JSONObject("{\"v\":$raw}").getString("v")
                            JSONObject(unquoted)
                        }.getOrNull()
                        if (obj == null) {
                            finishWith(baseNav)
                            return@evaluateJavascript
                        }
                        if (!obj.optBoolean("done", false)) {
                            schedulePoll()
                            return@evaluateJavascript
                        }
                        val mergedSnapshot = WebExtractionScripts.parseAsyncNavMerge(baseSnapshot, obj)
                        val enriched = ChapterNavigationEngine.analyze(mergedSnapshot)
                        finishWith(enriched)
                    }
                    true
                }.getOrDefault(false)
                if (!evalOk) finishWith(baseNav)
            }
            pollTask = task
            handler.postDelayed(task, ASYNC_NAV_POLL_MS)
        }

        schedulePoll()
        return {
            if (settled.compareAndSet(false, true)) {
                handler.removeCallbacks(timeoutTask)
                pollTask?.let { handler.removeCallbacks(it) }
                pollTask = null
            }
        }
    }

    fun extractNovel(
        view: WebView,
        fallbackUrl: String,
        allowShortRetries: Boolean = true,
        onDone: (String?) -> Unit
    ): () -> Unit {
        val handler = Handler(Looper.getMainLooper())
        val settled = AtomicBoolean(false)
        val mainFrame = view.url?.substringBefore('#')
        var pendingRetry: Runnable? = null

        val timeoutTask = Runnable {
            if (settled.compareAndSet(false, true)) {
                pendingRetry?.let { handler.removeCallbacks(it) }
                pendingRetry = null
                onDone(null)
            }
        }
        handler.postDelayed(timeoutTask, NOVEL_HARD_TIMEOUT_MS)

        fun finishWith(payload: String?) {
            if (settled.compareAndSet(false, true)) {
                handler.removeCallbacks(timeoutTask)
                pendingRetry?.let { handler.removeCallbacks(it) }
                pendingRetry = null
                onDone(payload)
            }
        }

        fun attempt(idx: Int) {
            if (settled.get()) return
            val curFrame = view.url?.substringBefore('#')
            if (mainFrame != null && curFrame != null && curFrame != mainFrame) {
                finishWith(null)
                return
            }
            val evalStarted = runCatching {
                view.evaluateJavascript(WebExtractionScripts.EXTRACT_NOVEL_JS) { raw ->
                    if (settled.get()) return@evaluateJavascript
                    if (raw.isNullOrBlank() || raw == "null") {
                        if (allowShortRetries && idx < NOVEL_RETRY_DELAYS_MS.size) {
                            val next = Runnable { attempt(idx + 1) }
                            pendingRetry = next
                            val delay = if (idx == 0) NOVEL_RETRY_DELAYS_MS[0] else NOVEL_RETRY_DELAYS_MS[idx] - NOVEL_RETRY_DELAYS_MS[idx - 1]
                            handler.postDelayed(next, delay)
                        } else {
                            finishWith(null)
                        }
                        return@evaluateJavascript
                    }
                    val obj = runCatching {
                        val unquoted = JSONObject("{\"v\":$raw}").getString("v")
                        JSONObject(unquoted)
                    }.getOrNull()
                    if (obj == null) {
                        finishWith(null)
                        return@evaluateJavascript
                    }
                    if (obj.optBoolean("isChallengePage", false) || obj.optBoolean("isAccessBlocked", false)) {
                        finishWith(raw)
                        return@evaluateJavascript
                    }
                    if (obj.optBoolean("isLocked", false)) {
                        finishWith(raw)
                        return@evaluateJavascript
                    }
                    val pageUrl = obj.optString("url", view.url ?: fallbackUrl)
                    val arr = obj.optJSONArray("paragraphs")
                    val paras = if (arr != null) {
                        buildList(arr.length()) {
                            for (i in 0 until arr.length()) {
                                val t = arr.optString(i, "").trim()
                                if (t.isNotEmpty()) add(t)
                            }
                        }
                    } else {
                        emptyList()
                    }
                    if (PageContentClassifier.isValidNovelExtraction(pageUrl, paras)) {
                        finishWith(raw)
                    } else if (allowShortRetries && idx < NOVEL_RETRY_DELAYS_MS.size) {
                        val next = Runnable { attempt(idx + 1) }
                        pendingRetry = next
                        val delay = if (idx == 0) NOVEL_RETRY_DELAYS_MS[0] else NOVEL_RETRY_DELAYS_MS[idx] - NOVEL_RETRY_DELAYS_MS[idx - 1]
                        handler.postDelayed(next, delay)
                    } else {
                        finishWith(null)
                    }
                }
                true
            }.getOrDefault(false)
            if (!evalStarted) finishWith(null)
        }

        attempt(0)
        return {
            if (settled.compareAndSet(false, true)) {
                handler.removeCallbacks(timeoutTask)
                pendingRetry?.let { handler.removeCallbacks(it) }
                pendingRetry = null
            }
        }
    }
}
