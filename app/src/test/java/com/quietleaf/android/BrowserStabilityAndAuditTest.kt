package com.quietleaf.android

import com.quietleaf.android.engine.BrowserAddressState
import com.quietleaf.android.engine.BrowserErrorKind
import com.quietleaf.android.engine.BrowserNavAction
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.chapter.ChapterAdapterRegistry
import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.ChapterNavigationResult
import com.quietleaf.android.engine.chapter.ChapterSiteAdapter
import com.quietleaf.android.engine.chapter.ChapterUrlResolver
import com.quietleaf.android.engine.chapter.DomLinkCandidate
import com.quietleaf.android.engine.chapter.NavigationStrategyKind
import com.quietleaf.android.engine.chapter.PageNavSnapshot
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.SavedReadingRef
import com.quietleaf.android.security.SecurityGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Deep functional audit test suite covering:
 * - Browser navigation classification, redirects, non-ASCII URLs, CAPTCHA detection & errors
 * - Address bar single-source-of-truth stability (no jitter, no echo reload, no typing loss)
 * - Chapter navigation strategy priority, pagination separation, volume/html URL patterns
 * - Full end-to-end 10-step Novel user journey
 */
class BrowserStabilityAndAuditTest {

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    // ==================== BROWSER TESTS ====================

    @Test
    fun browser_allowsHttpsAndUnicodeUrlsWhileBlockingDangerousSchemes() {
        assertEquals(
            BrowserNavAction.ALLOW,
            BrowserSessionController.classifyNavigation("https://example.org/read/chapter-1", isForMainFrame = true)
        )
        assertEquals(
            BrowserNavAction.ALLOW,
            BrowserSessionController.classifyNavigation("https://ranobe.example.org/глава/12?lang=ru", isForMainFrame = true)
        )
        assertEquals(
            BrowserNavAction.ALLOW,
            BrowserSessionController.classifyNavigation("https://comic.example.org/웹툰/화-3", isForMainFrame = true)
        )
        assertTrue(SecurityGuard.isSafeWebUrl("https://ranobe.example.org/глава/12?lang=ru"))
        assertEquals(
            BrowserNavAction.BLOCK_EXTERNAL_APP,
            BrowserSessionController.classifyNavigation("https://t.me/somechannel", isForMainFrame = true)
        )
        assertEquals(
            BrowserNavAction.BLOCK_EXTERNAL_APP,
            BrowserSessionController.classifyNavigation("tg://resolve?domain=foo", isForMainFrame = false)
        )
        assertEquals(
            BrowserNavAction.BLOCK_UNSAFE_SCHEME,
            BrowserSessionController.classifyNavigation("file:///data/data/com.quietleaf.android/files/key", isForMainFrame = true)
        )
        assertEquals(
            BrowserNavAction.BLOCK_UNSAFE_SCHEME,
            BrowserSessionController.classifyNavigation("javascript:alert(1)", isForMainFrame = true)
        )
    }

    @Test
    fun browser_allowsAboutBlankOnlyInSubframesForCaptchaWidgets() {
        assertEquals(
            BrowserNavAction.ALLOW,
            BrowserSessionController.classifyNavigation("about:blank", isForMainFrame = false)
        )
        assertEquals(
            BrowserNavAction.ALLOW,
            BrowserSessionController.classifyNavigation("about:srcdoc", isForMainFrame = false)
        )
        assertEquals(
            BrowserNavAction.BLOCK_UNSAFE_SCHEME,
            BrowserSessionController.classifyNavigation("about:blank", isForMainFrame = true)
        )
    }

    @Test
    fun browser_allowsBlobHttpsOnlyInSubframes() {
        assertEquals(
            BrowserNavAction.ALLOW,
            BrowserSessionController.classifyNavigation("blob:https://site.example.org/550e8400-e29b-41d4-a716-446655440000", isForMainFrame = false)
        )
        assertEquals(
            BrowserNavAction.BLOCK_UNSAFE_SCHEME,
            BrowserSessionController.classifyNavigation("blob:https://site.example.org/550e8400-e29b-41d4-a716-446655440000", isForMainFrame = true)
        )
        assertEquals(
            BrowserNavAction.BLOCK_UNSAFE_SCHEME,
            BrowserSessionController.classifyNavigation("blob:http://site.example.org/uuid", isForMainFrame = false)
        )
        assertEquals(
            BrowserNavAction.BLOCK_UNSAFE_SCHEME,
            BrowserSessionController.classifyNavigation("blob:https://site.example.org/bad\r\nid", isForMainFrame = false)
        )
    }

    @Test
    fun browser_upgradesRemoteHttpToHttpsAndKeepsLocalHttp() {
        assertEquals(
            "https://manga.example.org/ch1",
            BrowserSessionController.upgradeHttpToHttpsIfRemote("http://manga.example.org/ch1")
        )
        assertNull(BrowserSessionController.upgradeHttpToHttpsIfRemote("https://manga.example.org/ch1"))
        assertNull(BrowserSessionController.upgradeHttpToHttpsIfRemote("http://localhost:8080/test"))
        assertNull(BrowserSessionController.upgradeHttpToHttpsIfRemote("http://127.0.0.1:8080/test"))
        assertNull(BrowserSessionController.upgradeHttpToHttpsIfRemote("http://192.168.1.5:11434/v1"))

        assertEquals(
            "https://manga.example.org/ch1",
            SecurityGuard.normalizeBrowserInput("http://manga.example.org/ch1")
        )
        assertEquals(
            "http://127.0.0.1:8080/test",
            SecurityGuard.normalizeBrowserInput("http://127.0.0.1:8080/test")
        )
    }

    @Test
    fun browser_handlesMultiHopRedirectWithoutAddressJitter() {
        var st = BrowserAddressState(
            committedUrl = "https://www.google.com",
            lastRequestedLoadUrl = "https://www.google.com",
            lastHandledExternalSeq = 1L
        )
        st = BrowserSessionController.onUserTyping(st, "example.org")
        val submit = BrowserSessionController.onSubmitInput(st)
        assertEquals("https://example.org", submit.loadUrlCommand)
        st = submit.state
        assertEquals("https://example.org", st.inputText)

        // Intermediate redirect hops reported in onPageStarted must NOT flicker inputText
        st = BrowserSessionController.onPageStarted(st, "https://example.org/", canBack = true, canFwd = false)
        st = BrowserSessionController.onPageStarted(st, "https://m.example.org/r?hop=1", canBack = true, canFwd = false)
        assertEquals("https://example.org", st.inputText)

        // Final committed URL updates address bar cleanly once
        st = BrowserSessionController.onPageFinished(
            st,
            "https://m.example.org/home",
            "Example Home",
            canBack = true,
            canFwd = false
        )
        assertEquals("https://m.example.org/home", st.committedUrl)
        assertEquals("https://m.example.org/home", st.inputText)
        assertFalse(st.isLoading)
        assertEquals(100, st.progress)
    }

    @Test
    fun browser_detectsCaptchaPassivelyWithoutErrorBlocker() {
        val cfUrl = "https://site.example.org/cdn-cgi/challenge-platform/h/b"
        assertTrue(BrowserSessionController.detectChallengePage(cfUrl, "Just a moment..."))
        assertTrue(BrowserSessionController.detectChallengePage("https://site.example.org/read/1", "Я не робот"))
        assertTrue(BrowserSessionController.detectChallengePage("https://www.google.com/sorry/index", "Sorry"))
        assertFalse(BrowserSessionController.detectChallengePage("https://site.example.org/read/1", "Глава 1"))

        // HTTP 403/503 with challenge title must return null error so user can solve manually
        assertNull(BrowserSessionController.classifyHttpError(403, cfUrl, "Just a moment..."))
        assertNull(BrowserSessionController.classifyHttpError(503, "https://site.example.org/", "Checking your browser"))
        assertEquals(
            BrowserErrorKind.HTTP_FORBIDDEN,
            BrowserSessionController.classifyHttpError(403, "https://site.example.org/private", "Forbidden")?.kind
        )
    }

    @Test
    fun browser_classifiesDnsOfflineTimeoutSslAndHttpErrors() {
        assertEquals(BrowserErrorKind.DNS, BrowserSessionController.classifyWebError(-2, "ERR_NAME_NOT_RESOLVED").kind)
        assertEquals(BrowserErrorKind.OFFLINE, BrowserSessionController.classifyWebError(-6, "ERR_INTERNET_DISCONNECTED").kind)
        assertEquals(BrowserErrorKind.TIMEOUT, BrowserSessionController.classifyWebError(-8, "ERR_CONNECTION_TIMED_OUT").kind)
        assertEquals(BrowserErrorKind.REDIRECT_LOOP, BrowserSessionController.classifyWebError(-9, "ERR_TOO_MANY_REDIRECTS").kind)
        val sslErr = BrowserSessionController.classifyWebError(-11, "SSL handshake failed")
        assertEquals(BrowserErrorKind.SSL, sslErr.kind)
        assertFalse(sslErr.canRetry)
        val cleartextErr = BrowserSessionController.classifyWebError(-1, "net::ERR_CLEARTEXT_NOT_PERMITTED")
        assertEquals(BrowserErrorKind.CLEARTEXT_BLOCKED, cleartextErr.kind)
        assertFalse(cleartextErr.canRetry)

        assertEquals(BrowserErrorKind.HTTP_RATE_LIMIT, BrowserSessionController.classifyHttpError(429, "https://a.org")?.kind)
        assertEquals(BrowserErrorKind.HTTP_NOT_FOUND, BrowserSessionController.classifyHttpError(404, "https://a.org")?.kind)
        assertEquals(BrowserErrorKind.HTTP_SERVER, BrowserSessionController.classifyHttpError(502, "https://a.org")?.kind)
    }

    @Test
    fun browser_stopLoadingClearsProgressAndBackForwardPreserved() {
        var st = BrowserAddressState(committedUrl = "https://site.example.org/page-2", canGoBack = true, canGoForward = true)
        st = BrowserSessionController.onProgressChanged(st, 45)
        assertTrue(st.isLoading)
        assertEquals(45, st.progress)

        st = BrowserSessionController.onStopLoading(st)
        assertFalse(st.isLoading)
        assertEquals(0, st.progress)
        assertTrue(st.canGoBack)
        assertTrue(st.canGoForward)
    }

    // ==================== ADDRESS BAR TESTS ====================

    @Test
    fun addressBar_echoFromViewModelNeverTriggersDuplicateLoadUrl() {
        var st = BrowserAddressState(
            committedUrl = "https://example.org/chapter-1",
            lastRequestedLoadUrl = "https://example.org/chapter-1",
            lastHandledExternalSeq = 2L
        )
        // Same seq echo -> ignored
        val t1 = BrowserSessionController.onExternalNavigationRequest(st, "https://example.org/chapter-2", requestSeq = 2L)
        assertNull(t1.loadUrlCommand)

        // Newer seq but same normalized URL (trailing slash) -> no duplicate reload
        val t2 = BrowserSessionController.onExternalNavigationRequest(st, "https://example.org/chapter-1/", requestSeq = 3L)
        assertNull(t2.loadUrlCommand)

        // Genuine new URL with newer seq -> emits exactly one loadUrlCommand
        val t3 = BrowserSessionController.onExternalNavigationRequest(t2.state, "https://example.org/chapter-2", requestSeq = 4L)
        assertEquals("https://example.org/chapter-2", t3.loadUrlCommand)
        st = t3.state

        // Repeated recomposition with same seq=4 -> ignored (no infinite loop)
        val t4 = BrowserSessionController.onExternalNavigationRequest(st, "https://example.org/chapter-2", requestSeq = 4L)
        assertNull(t4.loadUrlCommand)
    }

    @Test
    fun addressBar_preservesUserTypingDuringPageEventsAndRestoresOnBlur() {
        var st = BrowserAddressState(committedUrl = "https://example.org/old")
        st = BrowserSessionController.onFocusChanged(st, focused = true)
        st = BrowserSessionController.onUserTyping(st, "ranobe поиск")
        assertTrue(st.isEditing)

        // Incoming WebView events while user types MUST NOT overwrite inputText
        st = BrowserSessionController.onPageStarted(st, "https://example.org/redirect", canBack = true, canFwd = false)
        st = BrowserSessionController.onUrlCommitted(st, "https://example.org/final", "Final", canBack = true, canFwd = false)
        st = BrowserSessionController.onPageFinished(st, "https://example.org/final", "Final", canBack = true, canFwd = false)
        assertEquals("ranobe поиск", st.inputText)
        assertEquals("https://example.org/final", st.committedUrl)

        // Blur without submit restores committedUrl cleanly
        st = BrowserSessionController.onFocusChanged(st, focused = false)
        assertFalse(st.isEditing)
        assertEquals("https://example.org/final", st.inputText)
    }

    // ==================== CHAPTER NAVIGATION TESTS ====================

    @Test
    fun chapter_priorityPrefersExplicitDomOverListAndComplementsMissingDirection() {
        val snap = PageNavSnapshot(
            url = "https://example.org/read/chapter-10",
            domLinks = listOf(
                DomLinkCandidate(url = "https://example.org/read/chapter-11-special", text = "Next Chapter", rel = "next")
            ),
            tocLinks = listOf(
                ChapterListItem("https://example.org/read/chapter-9", "Chapter 9"),
                ChapterListItem("https://example.org/read/chapter-10", "Chapter 10", isCurrent = true),
                ChapterListItem("https://example.org/read/chapter-11", "Chapter 11")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.EXPLICIT_DOM_LINKS, res.strategyUsed)
        // Explicit DOM wins for nextUrl
        assertEquals("https://example.org/read/chapter-11-special", res.nextUrl)
        // Chapter list fills missing prevUrl
        assertEquals("https://example.org/read/chapter-9", res.prevUrl)
        assertEquals(3, res.chapterList.size)
    }

    @Test
    fun chapter_distinguishesTrailingPageSegmentsFromNextChapter() {
        assertTrue(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/chapter-5/1",
                "https://manga.example.org/read/chapter-5/2",
                "2"
            )
        )
        assertTrue(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/chapter-5",
                "https://manga.example.org/read/chapter-5/2",
                "Страница 2"
            )
        )
        assertTrue(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/chapter-5",
                "https://manga.example.org/read/chapter-5#page=2",
                "Next"
            )
        )
        assertFalse(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/chapter-5",
                "https://manga.example.org/read/chapter-6",
                "Следующая глава"
            )
        )
    }

    @Test
    fun chapter_derivesVolumeAndHtmlAdjacentUrls() {
        val (vp, vn) = ChapterUrlResolver.deriveAdjacentUrls("https://reader.example.org/ru/v2/c10")
        assertEquals("https://reader.example.org/ru/v2/c9", vp)
        assertEquals("https://reader.example.org/ru/v2/c11", vn)

        val (hp, hn) = ChapterUrlResolver.deriveAdjacentUrls("https://novel.example.org/book/chapter-04.html")
        assertEquals("https://novel.example.org/book/chapter-03.html", hp)
        assertEquals("https://novel.example.org/book/chapter-05.html", hn)
    }

    @Test
    fun chapter_supportsCustomAdapterAndManualFallback() {
        val id = "audit_test_adapter"
        ChapterAdapterRegistry.register(object : ChapterSiteAdapter {
            override val id: String = id
            override fun matches(url: String): Boolean = url.contains("special-site.example/")
            override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult =
                ChapterNavigationResult(
                    currentUrl = snapshot.url,
                    prevUrl = "https://special-site.example/alpha",
                    nextUrl = "https://special-site.example/gamma",
                    strategyUsed = NavigationStrategyKind.SITE_ADAPTER,
                    confidence = 85
                )
        })
        try {
            val adapted = ChapterNavigationEngine.analyze(PageNavSnapshot(url = "https://special-site.example/beta"))
            assertEquals(NavigationStrategyKind.SITE_ADAPTER, adapted.strategyUsed)
            assertEquals("https://special-site.example/gamma", adapted.nextUrl)
        } finally {
            ChapterAdapterRegistry.unregister(id)
        }

        val manual = ChapterNavigationEngine.analyze(PageNavSnapshot(url = "https://unknown.example.org/story/intro"))
        assertEquals(NavigationStrategyKind.MANUAL_FALLBACK, manual.strategyUsed)
        assertNull(manual.nextUrl)
        assertNull(manual.prevUrl)
    }

    // ==================== FULL 10-STEP INTEGRATION JOURNEYS ====================

    @Test
    fun integration_fullNovelUserJourneyWithoutStateConfusion() {
        var nav = NavigationStateMachine.NavState()
        // 1. Open browser
        nav = NavigationStateMachine.openBrowserSection(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        val seqAfterOpen = nav.browserNavRequestSeq

        // 2. Open site & 3. manual CAPTCHA state -> stays in browser without resetting session
        var addr = BrowserAddressState(
            committedUrl = nav.browserUrl,
            lastRequestedLoadUrl = nav.browserUrl,
            lastHandledExternalSeq = seqAfterOpen
        )
        addr = BrowserSessionController.onPageFinished(
            addr,
            "https://novel.example.org/ch-10",
            "Just a moment...",
            canBack = true,
            canFwd = false
        )
        assertTrue(addr.isChallengePage)
        // User completes CAPTCHA manually -> same session URL finishes normally
        addr = BrowserSessionController.onPageFinished(
            addr,
            "https://novel.example.org/ch-10",
            "Глава 10",
            canBack = true,
            canFwd = false
        )
        assertFalse(addr.isChallengePage)

        // 4. Open chapter 10 in Novel Reader
        val ch10 = SavedReadingRef("https://novel.example.org/ch-10", "Глава 10", LibraryKind.NOVEL, scrollIndex = 5)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ch10)
        assertEquals(AppDestination.NOVEL_READER, nav.destination)
        assertEquals(ch10.url, nav.activeNovelUrl)

        // 5 & 6. Switch to next chapter 11 in-place
        val ch11 = SavedReadingRef("https://novel.example.org/ch-11", "Глава 11", LibraryKind.NOVEL, scrollIndex = 0)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ch11)
        assertEquals(AppDestination.NOVEL_READER, nav.destination)
        assertEquals(ch11.url, nav.activeNovelUrl)

        // 7. Return to previous chapter 10 in-place
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ch10)
        assertEquals(ch10.url, nav.activeNovelUrl)

        // 8. Close reader
        nav = NavigationStateMachine.closeNovelReader(nav)
        assertNull(nav.activeNovelUrl)
        assertEquals(ch10, nav.resumableNovelRef)

        // 9 & 10. Open Browser -> starts clean browser home, NOT chapter 10
        nav = NavigationStateMachine.openBrowserSection(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, nav.browserUrl)
        assertNull(nav.autoExtractKind)
        assertNotEquals(ch10.url, nav.browserUrl)
    }
}
