package com.quietleaf.android

import com.quietleaf.android.data.SettingsStore
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.SavedReadingRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationAndSessionTest {

    private val novelRef1 = SavedReadingRef(
        url = "https://ranobelib.me/ru/read/story/v1/c12",
        title = "Глава 12",
        kind = LibraryKind.NOVEL,
        scrollIndex = 14,
        updatedAt = 1500L
    )

    private val novelRef2 = SavedReadingRef(
        url = "https://ranobelib.me/ru/read/story/v1/c13",
        title = "Глава 13",
        kind = LibraryKind.NOVEL,
        scrollIndex = 0,
        updatedAt = 2000L
    )

    @Test
    fun openNovelCloseReaderThenOpenBrowserOpensNormalSession() {
        var state = NavigationStateMachine.NavState()
        state = NavigationStateMachine.onNovelChapterOpened(state, novelRef1)
        assertEquals(AppDestination.NOVEL_READER, state.destination)
        assertEquals(novelRef1.url, state.activeNovelUrl)

        state = NavigationStateMachine.closeNovelReader(state)
        assertNull(state.activeNovelUrl)
        assertEquals(novelRef1, state.resumableNovelRef)

        state = NavigationStateMachine.openBrowserSection(state)
        assertEquals(AppDestination.BROWSER, state.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, state.browserUrl)
        assertNull(state.autoExtractKind)
        assertTrue(state.browserSessionActive)
    }

    @Test
    fun openNovelReturnHomeThenOpenBrowserOpensNormalSession() {
        var state = NavigationStateMachine.NavState()
        state = NavigationStateMachine.onNovelChapterOpened(state, novelRef1)
        state = NavigationStateMachine.returnHome(state)
        assertEquals(AppDestination.HOME, state.destination)

        state = NavigationStateMachine.openBrowserSection(state)
        assertEquals(AppDestination.BROWSER, state.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, state.browserUrl)
        assertNull(state.autoExtractKind)
        assertTrue(state.browserSessionActive)
    }

    @Test
    fun tappingRecentItemOpensExactSelectedChapterOrSite() {
        val state0 = NavigationStateMachine.NavState(resumableNovelRef = novelRef1)
        val novelChat = ChatSession(id = "c2", title = "Глава 13", url = novelRef2.url, kind = "novel")
        val afterNovel = NavigationStateMachine.openRecentChat(state0, novelChat, nextRequestId = 11L)
        assertEquals(novelRef2.url, afterNovel.browserUrl)
        assertEquals("novel", afterNovel.autoExtractKind)
        assertEquals(11L, afterNovel.autoExtractRequestId)

        val webChat = ChatSession(id = "c3", title = "Новости", url = "https://example.org/news", kind = "web")
        val afterWeb = NavigationStateMachine.openRecentChat(afterNovel, webChat, nextRequestId = 12L)
        assertEquals("https://example.org/news", afterWeb.browserUrl)
        assertNull(afterWeb.autoExtractKind)
        assertTrue(afterWeb.browserSessionActive)
    }

    @Test
    fun explicitResumeRestoresInMemoryOrPersistedChapter() {
        var state = NavigationStateMachine.NavState()
        state = NavigationStateMachine.onNovelChapterOpened(state, novelRef1)
        state = NavigationStateMachine.closeNovelReader(state)
        assertNull(state.activeNovelUrl)

        val inMem = NavigationStateMachine.resumeNovel(state, hasInMemoryChapter = true, nextRequestId = 1L)
        assertEquals(AppDestination.NOVEL_READER, inMem.destination)
        assertEquals(novelRef1.url, inMem.activeNovelUrl)
        assertNull(inMem.autoExtractKind)

        val fromDisk = NavigationStateMachine.resumeNovel(state, hasInMemoryChapter = false, nextRequestId = 2L)
        assertEquals(AppDestination.BROWSER, fromDisk.destination)
        assertEquals(novelRef1.url, fromDisk.browserUrl)
        assertEquals("novel", fromDisk.autoExtractKind)
        assertEquals(2L, fromDisk.autoExtractRequestId)
    }

    @Test
    fun savedRefRoundTripsAndFreshLaunchNeverAutoOpens() {
        val encoded = SettingsStore.encodeSavedRef(novelRef1)
        val decoded = SettingsStore.parseSavedRef(encoded)
        assertEquals(novelRef1.url, decoded?.url)
        assertEquals(novelRef1.title, decoded?.title)
        assertEquals(LibraryKind.NOVEL, decoded?.kind)
        assertEquals(14, decoded?.scrollIndex)

        val fresh = NavigationStateMachine.NavState(resumableNovelRef = decoded)
        assertEquals(AppDestination.HOME, fresh.destination)
        assertNull(fresh.activeNovelUrl)
        assertNull(fresh.autoExtractKind)
        assertFalse(fresh.browserSessionActive)
    }

    @Test
    fun newChapterReplacesOldAndStaleConsumeIsIgnored() {
        var state = NavigationStateMachine.NavState()
        state = NavigationStateMachine.openExplicitUrlInBrowser(state, novelRef1.url, "novel", nextRequestId = 1L)
        state = NavigationStateMachine.onNovelChapterOpened(state, novelRef1)
        val prevSessionId = state.browserSessionId

        state = NavigationStateMachine.openExplicitUrlInBrowser(state, novelRef2.url, "novel", nextRequestId = 2L)
        assertNotEquals(prevSessionId, state.browserSessionId)
        assertEquals(2L, state.autoExtractRequestId)

        val afterStale = NavigationStateMachine.consumeAutoExtract(state, requestId = 1L)
        assertEquals("novel", afterStale.autoExtractKind)

        val afterValid = NavigationStateMachine.consumeAutoExtract(afterStale, requestId = 2L)
        assertNull(afterValid.autoExtractKind)

        state = NavigationStateMachine.onNovelChapterOpened(afterValid, novelRef2)
        assertEquals(novelRef2.url, state.activeNovelUrl)
        assertEquals(novelRef2.url, state.resumableNovelRef?.url)
    }

    @Test
    fun repeatedSectionSwitchingKeepsNormalBrowserAndReaderIndependent() {
        var state = NavigationStateMachine.NavState()
        state = NavigationStateMachine.onNovelChapterOpened(state, novelRef1)
        state = NavigationStateMachine.openBrowserSection(state)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, state.browserUrl)
        val browseSessionId = state.browserSessionId

        state = state.copy(browserUrl = "https://example.org/catalog")
        state = NavigationStateMachine.openSettings(state)
        assertEquals(AppDestination.SETTINGS, state.destination)
        state = NavigationStateMachine.closeSettings(state)
        assertEquals(AppDestination.BROWSER, state.destination)
        assertEquals(browseSessionId, state.browserSessionId)
        assertEquals("https://example.org/catalog", state.browserUrl)

        state = NavigationStateMachine.openNovelSection(state)
        assertEquals(AppDestination.NOVEL_READER, state.destination)
        assertNull(state.activeNovelUrl)
        state = NavigationStateMachine.openBrowserSection(state)
        assertEquals("https://example.org/catalog", state.browserUrl)
        assertEquals(browseSessionId, state.browserSessionId)
    }
}
