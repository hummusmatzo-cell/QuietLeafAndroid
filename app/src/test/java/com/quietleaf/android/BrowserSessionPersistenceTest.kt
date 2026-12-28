package com.quietleaf.android

import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.NavigationStateMachine.BackAction
import com.quietleaf.android.engine.NavigationStateMachine.BrowserSessionSnapshot
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.SavedReadingRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Browser Session Persistence & Novel Reader Navigation regression tests:
 * - Preserves BrowserSession (URL, domain, scrollX/scrollY, historyIndex, browserSessionId)
 *   across opening & closing Novel Reader
 * - Guarantees zero WebView recreation (stable browserSessionId)
 * - Strictly separates Back actions: A (Close Reader -> Browser), B (WebView Back), C (Exit Browser -> Home)
 */
class BrowserSessionPersistenceTest {

    @Test
    fun closingNovelReader_returnsToExactSiteUrlScrollAndSameWebViewSession() {
        var nav = NavigationStateMachine.NavState()
        nav = NavigationStateMachine.openBrowserSection(nav)
        val sid = nav.browserSessionId

        nav = NavigationStateMachine.updateBrowserSnapshot(
            nav,
            BrowserSessionSnapshot(
                url = "https://www.webnovel.com/book/lord-of-mysteries_11022733006234505",
                domain = "www.webnovel.com",
                scrollX = 0,
                scrollY = 920,
                historyIndex = 1,
                historySize = 2
            )
        )

        val ch10 = SavedReadingRef("https://www.webnovel.com/book/lord-of-mysteries_11022733006234505/ch-10", "Глава 10", LibraryKind.NOVEL)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ch10)
        assertEquals(
            BackAction.CLOSE_NOVEL_READER,
            NavigationStateMachine.resolveSystemBack(nav, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
        )

        nav = NavigationStateMachine.closeNovelReader(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals("https://www.webnovel.com/book/lord-of-mysteries_11022733006234505", nav.browserUrl)
        assertEquals(920, nav.browserSnapshot.scrollY)
        assertEquals(sid, nav.browserSessionId)
    }

    @Test
    fun backActions_strictlySeparateCloseReaderBrowserBackAndExitHome() {
        var nav = NavigationStateMachine.openBrowserSection(NavigationStateMachine.NavState())
        nav = NavigationStateMachine.updateBrowserSnapshot(
            nav,
            BrowserSessionSnapshot(url = "https://site.example.org/catalog", domain = "site.example.org", scrollY = 300)
        )

        assertEquals(
            BackAction.BROWSER_GO_BACK,
            NavigationStateMachine.resolveSystemBack(nav, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = true)
        )

        assertEquals(
            BackAction.EXIT_BROWSER_TO_HOME,
            NavigationStateMachine.resolveSystemBack(nav, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
        )
        nav = NavigationStateMachine.returnHome(nav)
        assertEquals(AppDestination.HOME, nav.destination)
        assertTrue(nav.browserSessionActive)
        assertEquals("https://site.example.org/catalog", nav.browserUrl)

        val sid = nav.browserSessionId
        nav = NavigationStateMachine.openBrowserSection(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(sid, nav.browserSessionId)
        assertEquals("https://site.example.org/catalog", nav.browserUrl)
        assertEquals(300, nav.browserSnapshot.scrollY)
    }

    @Test
    fun multiTitleJourney_preservesSessionAcrossNovels() {
        var nav = NavigationStateMachine.openBrowserSection(NavigationStateMachine.NavState())
        val sid = nav.browserSessionId

        val t1Url = "https://site.example.org/novel/alpha"
        nav = NavigationStateMachine.updateBrowserSnapshot(nav, BrowserSessionSnapshot(t1Url, "site.example.org", scrollY = 640))
        nav = NavigationStateMachine.onNovelChapterOpened(nav, SavedReadingRef("$t1Url/c1", "Alpha 1", LibraryKind.NOVEL))
        nav = NavigationStateMachine.closeNovelReader(nav)
        assertEquals(t1Url, nav.browserUrl)
        assertEquals(640, nav.browserSnapshot.scrollY)
        assertEquals(sid, nav.browserSessionId)

        val t2Url = "https://site.example.org/novel/beta"
        nav = NavigationStateMachine.updateBrowserSnapshot(nav, BrowserSessionSnapshot(t2Url, "site.example.org", scrollY = 1120))
        nav = NavigationStateMachine.onNovelChapterOpened(nav, SavedReadingRef("$t2Url/c5", "Beta 5", LibraryKind.NOVEL))
        nav = NavigationStateMachine.closeNovelReader(nav)
        assertEquals(t2Url, nav.browserUrl)
        assertEquals(1120, nav.browserSnapshot.scrollY)
        assertEquals(sid, nav.browserSessionId)

        repeat(4) {
            nav = NavigationStateMachine.onNovelChapterOpened(nav, SavedReadingRef("$t1Url/c2", "Alpha 2", LibraryKind.NOVEL))
            nav = NavigationStateMachine.closeNovelReader(nav)
        }
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(t2Url, nav.browserUrl)
        assertEquals(sid, nav.browserSessionId)
    }

    @Test
    fun readerHistoryIndependenceAndUnfinishedAutoExtractCancelled() {
        var nav = NavigationStateMachine.openBrowserSection(NavigationStateMachine.NavState())
        val liveUrl = "https://site.example.org/browse"
        nav = NavigationStateMachine.updateBrowserSnapshot(nav, BrowserSessionSnapshot(liveUrl, "site.example.org", scrollY = 400))

        val recent = ChatSession("h1", "Old Chapter", "https://other.example.org/ch-99", "novel", 10L)
        nav = nav.copy(resumableNovelRef = SavedReadingRef(recent.url, recent.title, LibraryKind.NOVEL))
        assertEquals(liveUrl, nav.browserUrl)

        nav = NavigationStateMachine.openSettings(nav)
        nav = NavigationStateMachine.closeSettings(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(liveUrl, nav.browserUrl)
        assertEquals(400, nav.browserSnapshot.scrollY)

        val opened = NavigationStateMachine.openExplicitUrlInBrowser(nav, recent.url, "novel", nextRequestId = 50L)
        val afterStale = NavigationStateMachine.consumeAutoExtract(opened, requestId = 49L)
        assertEquals("novel", afterStale.autoExtractKind)
        assertNull(NavigationStateMachine.consumeAutoExtract(opened, requestId = 50L).autoExtractKind)
    }

    @Test
    fun recentsDirectChapterOpen_systemBackOpensChapterSourceInBrowser() {
        val novelRef = SavedReadingRef("https://site.example.org/novel/ch-12", "Глава 12", LibraryKind.NOVEL)
        var novelNav = NavigationStateMachine.onNovelChapterOpened(
            NavigationStateMachine.NavState(),
            novelRef,
            origin = NavigationStateMachine.ContentOrigin.RECENTS
        )
        assertEquals(AppDestination.NOVEL_READER, novelNav.destination)
        assertEquals(NavigationStateMachine.ContentOrigin.RECENTS, novelNav.contentOrigin)
        assertEquals(
            BackAction.CLOSE_NOVEL_READER,
            NavigationStateMachine.resolveSystemBack(novelNav, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
        )
        novelNav = NavigationStateMachine.navigateBackFromNovelReader(novelNav)
        assertEquals(AppDestination.BROWSER, novelNav.destination)
        assertEquals(novelRef.url, novelNav.browserUrl)
        assertTrue(novelNav.browserSessionActive)
        assertNull(novelNav.activeNovelUrl)
    }

    @Test
    fun recentsAndLibraryColdAutoExtract_systemBackReusesLoadedWebViewSession() {
        val novelChat = ChatSession("n1", "Глава 7", "https://site.example.org/novel/ch-7", "novel", 10L)
        var navRec = NavigationStateMachine.openRecentChat(NavigationStateMachine.NavState(), novelChat, nextRequestId = 1L)
        val loadedSid = navRec.browserSessionId
        assertFalse(navRec.browserSessionActive)
        assertEquals(NavigationStateMachine.ContentOrigin.RECENTS, navRec.contentOrigin)

        navRec = NavigationStateMachine.onNovelChapterOpened(
            navRec,
            SavedReadingRef(novelChat.url, novelChat.title, LibraryKind.NOVEL)
        )
        assertEquals(AppDestination.NOVEL_READER, navRec.destination)
        assertEquals(loadedSid, navRec.browserSessionId)
        assertFalse(navRec.browserSessionActive)

        assertEquals(
            BackAction.CLOSE_NOVEL_READER,
            NavigationStateMachine.resolveSystemBack(navRec, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
        )
        navRec = NavigationStateMachine.navigateBackFromNovelReader(navRec)
        assertEquals(AppDestination.BROWSER, navRec.destination)
        assertEquals(novelChat.url, navRec.browserUrl)
        assertEquals(loadedSid, navRec.browserSessionId)
        assertTrue(navRec.browserSessionActive)

        val novelUrl = "https://site.example.org/novel/ch-3"
        var navLib = NavigationStateMachine.openExplicitUrlInBrowser(
            state = NavigationStateMachine.NavState(),
            url = novelUrl,
            autoExtractKind = "novel",
            nextRequestId = 2L,
            origin = NavigationStateMachine.ContentOrigin.LIBRARY
        )
        val libSid = navLib.browserSessionId
        assertEquals(NavigationStateMachine.ContentOrigin.LIBRARY, navLib.contentOrigin)
        navLib = NavigationStateMachine.onNovelChapterOpened(navLib, SavedReadingRef(novelUrl, "Ch 3", LibraryKind.NOVEL))
        assertEquals(
            BackAction.CLOSE_NOVEL_READER,
            NavigationStateMachine.resolveSystemBack(navLib, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
        )
        navLib = NavigationStateMachine.navigateBackFromNovelReader(navLib)
        assertEquals(AppDestination.BROWSER, navLib.destination)
        assertEquals(novelUrl, navLib.browserUrl)
        assertEquals(libSid, navLib.browserSessionId)
        assertTrue(navLib.browserSessionActive)
    }

    @Test
    fun recentsWebsite_backRespectsWebViewHistoryAndOpeningOriginWithoutLosingSession() {
        val webChat = ChatSession("w1", "Каталог", "https://site.example.org/catalog", "web", 10L)

        var fromNovel = NavigationStateMachine.openNovelSection(NavigationStateMachine.NavState())
        fromNovel = NavigationStateMachine.openRecentChat(fromNovel, webChat, nextRequestId = 1L)
        fromNovel = NavigationStateMachine.updateBrowserSnapshot(
            fromNovel,
            BrowserSessionSnapshot(url = "https://site.example.org/catalog/page-2", domain = "site.example.org", scrollY = 540, historyIndex = 1, historySize = 2)
        )
        assertEquals(AppDestination.NOVEL_READER, fromNovel.browserOriginDestination)
        assertEquals(
            BackAction.BROWSER_GO_BACK,
            NavigationStateMachine.resolveSystemBack(fromNovel, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = true)
        )
        assertEquals(
            BackAction.EXIT_BROWSER_TO_HOME,
            NavigationStateMachine.resolveSystemBack(fromNovel, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
        )
        fromNovel = NavigationStateMachine.exitBrowserBack(fromNovel)
        assertEquals(AppDestination.NOVEL_READER, fromNovel.destination)
        assertEquals("https://site.example.org/catalog/page-2", fromNovel.browserUrl)
        assertEquals(540, fromNovel.browserSnapshot.scrollY)
        assertTrue(fromNovel.browserSessionActive)

        var fromHome = NavigationStateMachine.openRecentChat(NavigationStateMachine.NavState(), webChat, nextRequestId = 2L)
        assertEquals(AppDestination.HOME, fromHome.browserOriginDestination)
        fromHome = NavigationStateMachine.exitBrowserBack(fromHome)
        assertEquals(AppDestination.HOME, fromHome.destination)
        assertEquals(webChat.url, fromHome.browserUrl)
        assertTrue(fromHome.browserSessionActive)
    }

    @Test
    fun browserRecentsLibrary_identicalSystemBackFlowForChapters() {
        val url = "https://site.example.org/novel/ch-4"
        val ref = SavedReadingRef(url, "Глава 4", LibraryKind.NOVEL)

        val cases = listOf(
            NavigationStateMachine.openBrowserSection(NavigationStateMachine.NavState()).let { s ->
                val withPage = NavigationStateMachine.updateBrowserSnapshot(s, BrowserSessionSnapshot(url, "site.example.org", scrollY = 200))
                NavigationStateMachine.onNovelChapterOpened(withPage, ref)
            },
            NavigationStateMachine.openRecentChat(NavigationStateMachine.NavState(), ChatSession("r1", "Глава 4", url, "novel", 1L), 10L).let { s ->
                NavigationStateMachine.onNovelChapterOpened(s, ref)
            },
            NavigationStateMachine.onNovelChapterOpened(
                NavigationStateMachine.NavState(),
                ref,
                origin = NavigationStateMachine.ContentOrigin.LIBRARY
            )
        )

        for (readerState in cases) {
            assertEquals(
                BackAction.CLOSE_NOVEL_READER,
                NavigationStateMachine.resolveSystemBack(readerState, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
            )
            val inBrowser = NavigationStateMachine.navigateBackFromNovelReader(readerState)
            assertEquals(AppDestination.BROWSER, inBrowser.destination)
            assertEquals(url, inBrowser.browserUrl)
            assertEquals(
                BackAction.BROWSER_GO_BACK,
                NavigationStateMachine.resolveSystemBack(inBrowser, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = true)
            )
            assertEquals(
                BackAction.EXIT_BROWSER_TO_HOME,
                NavigationStateMachine.resolveSystemBack(inBrowser, glossaryOpen = false, sidebarOpen = false, browserCanGoBack = false)
            )
            val exited = NavigationStateMachine.exitBrowserBack(inBrowser)
            assertEquals(AppDestination.HOME, exited.destination)
            assertEquals(url, exited.browserUrl)
            assertTrue(exited.browserSessionActive)
        }
    }
}
