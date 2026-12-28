package com.quietleaf.android

import com.quietleaf.android.data.SettingsStore
import com.quietleaf.android.engine.BrowserAddressState
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.DomLinkCandidate
import com.quietleaf.android.engine.chapter.NavigationStrategyKind
import com.quietleaf.android.engine.chapter.PageNavSnapshot
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.SavedReadingRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Critical Navigation Repair regression tests:
 * - Browser start page vs history vs reader preview
 * - History URL deduplication
 * - Universal chapter detection (empty TOC, invalid URL, redirects, SPA, rapid switch)
 * - Independent per-chapter reading positions
 */
class NavigationRepairV48Test {
    @Test
    fun independentChats_sameSiteAndTitle_keepSeparatePositions() {
        val a = ChatSession("chat_a", "Title", "https://example.org/1", scrollY = 580, readingIndex = 12)
        val b = a.copy(id = "chat_b", scrollY = 130, readingIndex = 2)
        val both = SettingsStore.deduplicateChats(listOf(a), b, independent = true)
        assertEquals(listOf(b, a), both)
        val next = a.copy(url = "https://example.org/2", kind = "novel", readingIndex = 17)
        assertEquals(listOf(next, b), SettingsStore.deduplicateChats(both, next, independent = true))
        var state = NavigationStateMachine.NavState()
        listOf(next, b, next, b).forEachIndexed { index, chat ->
            val previous = state.browserSessionId
            state = NavigationStateMachine.openRecentChat(state, chat, index.toLong())
            assertEquals(chat.id, state.activeChatId)
            assertEquals(chat.url, state.browserUrl)
            assertEquals(chat.scrollY, state.browserSnapshot.scrollY)
            assertEquals(if (chat == next) "novel" else null, state.autoExtractKind)
            assertTrue(state.browserSessionId > previous)
        }
        val fresh = NavigationStateMachine.createNewChat(state, "chat_new")
        assertEquals(0, fresh.browserSnapshot.scrollY)
        assertNull(fresh.autoExtractKind)
    }

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    @Test
    fun browserStartPage_alwaysOpensHomeEvenAfterChapterAndPreview() {
        var nav = NavigationStateMachine.NavState()
        val ch = SavedReadingRef("https://ranobelib.me/sample_title/v1/c2", "Глава 2", LibraryKind.NOVEL, scrollIndex = 7)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ch)

        nav = NavigationStateMachine.openExplicitUrlInBrowser(
            state = nav,
            url = ch.url,
            autoExtractKind = null,
            nextRequestId = 5L,
            fromReaderPreview = true
        )
        assertFalse(nav.browserSessionActive)

        nav = NavigationStateMachine.openBrowserStartPage(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, nav.browserUrl)
        assertTrue(nav.browserSessionActive)
        assertNull(nav.autoExtractKind)
    }

    @Test
    fun recentSelection_opensExactChosenChapterNotLastRead() {
        val ch1 = ChatSession("n1", "Глава 1", "https://example.org/novel/ch-1", "novel", 100L)
        val ch9 = ChatSession("n9", "Глава 9", "https://example.org/novel/ch-9", "novel", 200L)
        val st = NavigationStateMachine.NavState(
            resumableNovelRef = SavedReadingRef(ch9.url, ch9.title, LibraryKind.NOVEL, 5)
        )
        val opened = NavigationStateMachine.openRecentChat(st, ch1, nextRequestId = 10L)
        assertEquals(ch1.url, opened.browserUrl)
        assertEquals("novel", opened.autoExtractKind)
    }

    @Test
    fun historyDeduplication_removesDuplicateNormalizedUrlsAndPreservesOrder() {
        val existing = listOf(
            ChatSession("a", "Old Ch 1", "https://example.org/ch-1/", "web", 10L),
            ChatSession("b", "Ch 2", "https://example.org/ch-2", "novel", 20L),
            ChatSession("c", "Ch 3", "https://example.org/ch-3#top", "novel", 30L)
        )
        val incoming = ChatSession("d", "New Ch 1", "https://example.org/ch-1", "novel", 40L)
        val result = SettingsStore.deduplicateChats(existing, incoming, maxSize = 30)
        assertEquals(3, result.size)
        assertEquals("d", result[0].id)
        assertEquals("New Ch 1", result[0].title)
        assertEquals("b", result[1].id)
        assertEquals("c", result[2].id)
    }

    @Test
    fun chapterNavigation_emptyTocReturnsManualFallbackAndRejectsInvalidUrls() {
        val res = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://example.org/unknown/page",
                domLinks = listOf(
                    DomLinkCandidate("javascript:void(0)", text = "Next Chapter"),
                    DomLinkCandidate("https://t.me/spam", text = "Next Chapter", rel = "next")
                )
            )
        )
        assertEquals(NavigationStrategyKind.MANUAL_FALLBACK, res.strategyUsed)
        assertNull(res.prevUrl)
        assertNull(res.nextUrl)
        assertTrue(res.chapterList.isEmpty())
    }

    @Test
    fun redirectsAndSpaTransitionsStayStableWithoutEcho() {
        var st = BrowserAddressState(
            committedUrl = "https://www.google.com",
            lastRequestedLoadUrl = "https://www.google.com",
            lastHandledExternalSeq = 1L
        )
        st = BrowserSessionController.onPageStarted(st, "https://ranobelib.me/redirect", true, false)
        st = BrowserSessionController.onPageFinished(st, "https://ranobelib.me/demo/v1/c1", "Глава 1", true, false)
        assertEquals("https://ranobelib.me/demo/v1/c1", st.committedUrl)
        assertEquals("https://ranobelib.me/demo/v1/c1", st.inputText)

        st = BrowserSessionController.onUrlCommitted(st, "https://ranobelib.me/demo/v1/c2", "Глава 2", true, false)
        val echo = BrowserSessionController.onExternalNavigationRequest(st, "https://ranobelib.me/demo/v1/c2/", 2L)
        assertNull(echo.loadUrlCommand)
    }

    @Test
    fun rapidChapterSwitchAndIndependentPositions() {
        var nav = NavigationStateMachine.NavState()
        val ch1 = SavedReadingRef("https://example.org/ch-1", "Ch 1", LibraryKind.NOVEL, scrollIndex = 12)
        val ch2 = SavedReadingRef("https://example.org/ch-2", "Ch 2", LibraryKind.NOVEL, scrollIndex = 0)

        nav = NavigationStateMachine.openExplicitUrlInBrowser(nav, ch1.url, "novel", nextRequestId = 100L)
        nav = NavigationStateMachine.openExplicitUrlInBrowser(nav, ch2.url, "novel", nextRequestId = 101L)
        assertEquals("novel", NavigationStateMachine.consumeAutoExtract(nav, 100L).autoExtractKind)
        assertNull(NavigationStateMachine.consumeAutoExtract(nav, 101L).autoExtractKind)

        val e1 = SettingsStore.parseSavedRef(SettingsStore.encodeSavedRef(ch1))
        val e2 = SettingsStore.parseSavedRef(SettingsStore.encodeSavedRef(ch2))
        assertEquals(12, e1?.scrollIndex)
        assertEquals(0, e2?.scrollIndex)
        assertNotEquals(e1?.url, e2?.url)
    }

    @Test
    fun historyFilter_skipsGoogleSearchError1020AndDeduplicatesSameSiteTitle() {
        assertTrue(SettingsStore.shouldSkipHistoryEntry("Код ошибки 1020 - Site", "https://ranobelib.me/ru"))
        assertTrue(SettingsStore.shouldSkipHistoryEntry("ranobelib - Поиск в Google", "https://www.google.com/search?q=ranobelib"))
        assertTrue(SettingsStore.shouldSkipHistoryEntry("Redirect", "https://www.google.com/goto?url=https://ranobelib.me"))
        assertTrue(SettingsStore.shouldSkipHistoryEntry("Выполнение проверки безопасности", "https://m.webnovel.com/"))
        assertFalse(SettingsStore.shouldSkipHistoryEntry("Ты — мой апокалипсис", "https://ranobelib.me/ru/book/12345"))

        val existing = listOf(
            ChatSession("w1", "Ты — мой апокалипсис", "https://ranobelib.me/ru/book/12345?utm_source=x", "web", 10L),
            ChatSession("w2", "Другой тайтл", "https://ranobelib.me/ru/book/777", "web", 20L)
        )
        val incomingSameSiteTitle = ChatSession(
            "w3",
            "Ты — мой апокалипсис",
            "https://m.ranobelib.me/ru/book/12345/read?fbclid=abc",
            "web",
            30L
        )
        val deduped = SettingsStore.deduplicateChats(existing, incomingSameSiteTitle)
        assertEquals(2, deduped.size)
        assertEquals("w3", deduped[0].id)
        assertEquals("w2", deduped[1].id)
    }
}
