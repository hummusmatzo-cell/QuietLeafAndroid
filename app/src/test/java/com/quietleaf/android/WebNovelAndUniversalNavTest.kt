package com.quietleaf.android

import com.quietleaf.android.engine.BrowserAddressState
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.ChapterUrlResolver
import com.quietleaf.android.engine.chapter.DomLinkCandidate
import com.quietleaf.android.engine.chapter.NavigationStrategyKind
import com.quietleaf.android.engine.chapter.PageNavSnapshot
import com.quietleaf.android.engine.chapter.WebNovelSiteAdapter
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.SavedReadingRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Universal 7-site compatibility & chapter navigation matrix:
 *  1. WebNovel (www/m subdomains, j_next_chapter, TOC, same-book filter, opaque ID guard, Cloudflare, intent fallback)
 *  2. Standard HTML novel site
 *  3. JavaScript-navigation novel site
 *  4. Dynamic TOC / <select> site
 *  5. SPA site (History API pushState / replaceState / popstate)
 *  6. Pagination site (page != chapter)
 *  7. Authenticated session persistence vs private session isolation
 */
class WebNovelAndUniversalNavTest {

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    // 1. WebNovel matrix
    @Test
    fun webNovel_sameSiteHostsAndSafeIntentFallback() {
        assertTrue(PageContentClassifier.isSameSiteHost("www.webnovel.com", "m.webnovel.com"))
        assertTrue(PageContentClassifier.isSameSiteHost("m.webnovel.com", "webnovel.com"))
        assertFalse(PageContentClassifier.isSameSiteHost("evil-webnovel.com", "www.webnovel.com"))

        assertTrue(
            PageContentClassifier.isSameOriginChapterCandidate(
                "https://m.webnovel.com/book/demo_123456789/chapter-1_111111111",
                "https://www.webnovel.com/book/demo_123456789/chapter-2_222222222"
            )
        )

        val safeIntent = "intent://www.webnovel.com/book/demo#Intent;scheme=https;package=com.qidian.Int.reader;S.browser_fallback_url=https%3A%2F%2Fwww.webnovel.com%2Fbook%2Fdemo_123456789;end"
        assertEquals(
            "https://www.webnovel.com/book/demo_123456789",
            PageContentClassifier.extractSafeIntentFallbackUrl(safeIntent)
        )

        val blockedTgIntent = "intent://t.me/channel#Intent;scheme=https;S.browser_fallback_url=https%3A%2F%2Ft.me%2Fchannel;end"
        assertNull(PageContentClassifier.extractSafeIntentFallbackUrl(blockedTgIntent))
    }

    @Test
    fun webNovel_adapterResolvesSameBookAndRejectsRecommendationsAndOpaqueIncrement() {
        val bookId = "11022733006234505"
        val cur = "https://www.webnovel.com/book/lord-of-mysteries_${bookId}/chapter-10_29600000000000010"
        val prev = "https://www.webnovel.com/book/lord-of-mysteries_${bookId}/chapter-9_29600000000000009"
        val next = "https://m.webnovel.com/book/lord-of-mysteries_${bookId}/chapter-11_29600000000000011"
        val otherBook = "https://www.webnovel.com/book/other-novel_99999999999999999/chapter-1_88888888888888888"

        assertTrue(WebNovelSiteAdapter.matches(cur))
        assertEquals(bookId to "29600000000000010", WebNovelSiteAdapter.parseBookAndChapterIds(cur))
        assertEquals("Глава 10", WebNovelSiteAdapter.extractChapterLabel(cur, "Chapter 10: Test"))

        // Never blindly increment 18-digit Snowflake IDs
        val (dp, dn) = ChapterUrlResolver.deriveAdjacentUrls(cur)
        assertNull(dp)
        assertNull(dn)

        val snap = PageNavSnapshot(
            url = cur,
            title = "Chapter 10: Test",
            domLinks = listOf(
                DomLinkCandidate(url = otherBook, text = "Next Chapter", rel = "next"), // MUST BE REJECTED
                DomLinkCandidate(url = prev, text = "Prev", cssMeta = "j_prev_chapter"),
                DomLinkCandidate(url = next, text = "Next", cssMeta = "j_next_chapter")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.SITE_ADAPTER, res.strategyUsed)
        assertEquals(prev, res.prevUrl)
        assertEquals(next, res.nextUrl)

        // Cloudflare challenge on m.webnovel.com is detected passively (no bypass)
        assertTrue(
            BrowserSessionController.detectChallengePage(
                "https://m.webnovel.com/",
                "Выполнение проверки безопасности"
            )
        )
    }

    @Test
    fun webNovel_adapterFallsBackToSameBookTocList() {
        val bookId = "11022733006234505"
        val c1 = "https://www.webnovel.com/book/demo_${bookId}/chapter-1_100000000000001"
        val c2 = "https://www.webnovel.com/book/demo_${bookId}/chapter-2_100000000000002"
        val c3 = "https://www.webnovel.com/book/demo_${bookId}/chapter-3_100000000000003"
        val other = "https://www.webnovel.com/book/other_555555555555555/chapter-9_900000000000009"

        val res = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = c2,
                title = "Chapter 2",
                tocLinks = listOf(
                    ChapterListItem(c1, "Chapter 1"),
                    ChapterListItem(other, "Recommended Book Ch 9"),
                    ChapterListItem(c2, "Chapter 2", isCurrent = true),
                    ChapterListItem(c3, "Chapter 3")
                )
            )
        )
        assertEquals(NavigationStrategyKind.SITE_ADAPTER, res.strategyUsed)
        assertEquals(3, res.chapterList.size)
        assertEquals(c1, res.prevUrl)
        assertEquals(c3, res.nextUrl)
    }

    // 2. Standard HTML novel site
    @Test
    fun standardHtmlSite_resolvesRelPrevAndNext() {
        val res = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://classic.example.org/novel/chapter-5",
                domLinks = listOf(
                    DomLinkCandidate("https://classic.example.org/novel/chapter-4", "Previous Chapter", rel = "prev"),
                    DomLinkCandidate("https://classic.example.org/novel/chapter-6", "Next Chapter", rel = "next")
                )
            )
        )
        assertEquals(NavigationStrategyKind.EXPLICIT_DOM_LINKS, res.strategyUsed)
        assertEquals("https://classic.example.org/novel/chapter-4", res.prevUrl)
        assertEquals("https://classic.example.org/novel/chapter-6", res.nextUrl)
    }

    // 3. JavaScript-navigation novel site
    @Test
    fun jsNavigationSite_resolvesButtonDataAttributes() {
        val res = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://jsreader.example.org/book/glava-7",
                domLinks = listOf(
                    DomLinkCandidate("https://jsreader.example.org/book/glava-6", ariaLabel = "Предыдущая глава", cssMeta = "btn-prev-chap"),
                    DomLinkCandidate("https://jsreader.example.org/book/glava-8", ariaLabel = "Следующая глава", cssMeta = "btn-next-chap")
                )
            )
        )
        assertEquals("https://jsreader.example.org/book/glava-6", res.prevUrl)
        assertEquals("https://jsreader.example.org/book/glava-8", res.nextUrl)
    }

    // 4. Dynamic TOC / <select> site
    @Test
    fun dynamicTocSite_handlesDescendingOrderAndSpecialChapters() {
        val res = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://toc.example.org/read/ch-2",
                selectOptions = listOf(
                    ChapterListItem("https://toc.example.org/read/bonus", "Bonus"),
                    ChapterListItem("https://toc.example.org/read/ch-3", "Chapter 3"),
                    ChapterListItem("https://toc.example.org/read/ch-2", "Chapter 2", isCurrent = true),
                    ChapterListItem("https://toc.example.org/read/ch-1", "Chapter 1"),
                    ChapterListItem("https://toc.example.org/read/prologue", "Prologue")
                )
            )
        )
        assertEquals(NavigationStrategyKind.CHAPTER_LIST, res.strategyUsed)
        assertEquals("https://toc.example.org/read/ch-1", res.prevUrl)
        assertEquals("https://toc.example.org/read/ch-3", res.nextUrl)
    }

    // 5. SPA site (History API pushState / replaceState / popstate)
    @Test
    fun spaSite_commitsUrlWithoutReloadLoopOrTypingOverwrite() {
        var st = BrowserAddressState(
            committedUrl = "https://spa.example.org/read/1",
            lastRequestedLoadUrl = "https://spa.example.org/read/1",
            lastHandledExternalSeq = 1L
        )
        // SPA pushState updates URL cleanly
        st = BrowserSessionController.onUrlCommitted(st, "https://spa.example.org/read/2", "Ch 2", true, false)
        assertEquals("https://spa.example.org/read/2", st.committedUrl)
        assertEquals("https://spa.example.org/read/2", st.inputText)

        // Echo back from ViewModel with newer seq MUST NOT trigger reload
        val echo = BrowserSessionController.onExternalNavigationRequest(st, "https://spa.example.org/read/2", 2L)
        assertNull(echo.loadUrlCommand)

        // User typing during replaceState preserves draft
        st = BrowserSessionController.onUserTyping(st, "search query")
        st = BrowserSessionController.onUrlCommitted(st, "https://spa.example.org/read/3", "Ch 3", true, false)
        assertEquals("search query", st.inputText)
        assertEquals("https://spa.example.org/read/3", st.committedUrl)
    }

    // 6. Pagination site
    @Test
    fun paginationSite_ignoresPageSwitchAndSelectsChapterSwitch() {
        val res = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://paged.example.org/read/chapter-5?page=1",
                domLinks = listOf(
                    DomLinkCandidate("https://paged.example.org/read/chapter-5?page=2", "Следующая страница"),
                    DomLinkCandidate("https://paged.example.org/read/chapter-5/2", "2"),
                    DomLinkCandidate("https://paged.example.org/read/chapter-6", "Следующая глава")
                )
            )
        )
        assertEquals("https://paged.example.org/read/chapter-6", res.nextUrl)
    }

    // 7. Authenticated session persistence vs readers
    @Test
    fun authSession_staysAliveAcrossSettingsWhileReadersStayIsolated() {
        var nav = NavigationStateMachine.NavState()
        nav = NavigationStateMachine.openBrowserSection(nav)
        nav = nav.copy(browserUrl = "https://auth.example.org/member/chapter-12")
        val sid = nav.browserSessionId

        nav = NavigationStateMachine.openSettings(nav)
        assertEquals(AppDestination.SETTINGS, nav.destination)
        nav = NavigationStateMachine.closeSettings(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(sid, nav.browserSessionId)
        assertEquals("https://auth.example.org/member/chapter-12", nav.browserUrl)

        val savedNovel = SavedReadingRef("https://auth.example.org/member/chapter-12", "Глава 12", LibraryKind.NOVEL)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, savedNovel)
        nav = NavigationStateMachine.closeNovelReader(nav)
        // Closing reader opened from an active browser session MUST return to that exact page!
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals("https://auth.example.org/member/chapter-12", nav.browserUrl)
        assertEquals(sid, nav.browserSessionId)
        assertNull(nav.autoExtractKind)

        // Explicit openBrowserStartPage still resets to browser home when desired
        val freshHome = NavigationStateMachine.openBrowserStartPage(nav)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, freshHome.browserUrl)
    }
}
