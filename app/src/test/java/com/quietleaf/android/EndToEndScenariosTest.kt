package com.quietleaf.android

import com.quietleaf.android.data.SettingsStore
import com.quietleaf.android.engine.BrowserAddressState
import com.quietleaf.android.engine.BrowserNavAction
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.DomLinkCandidate
import com.quietleaf.android.engine.chapter.PageNavSnapshot
import com.quietleaf.android.model.ApiProfile
import com.quietleaf.android.model.ApiProfileManager
import com.quietleaf.android.model.ApiProfileManager.RawProviderSlot
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.ChatSession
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
 * Chained cross-module JVM integration tests mirroring the mandatory E2E novel user scenarios.
 * Note: JVM state tests do NOT replace real Android device/emulator E2E verification.
 * Uses strictly synthetic placeholder tokens (no real API keys).
 */
class EndToEndScenariosTest {

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    @Test
    fun scenario01_cleanInstallDefaultsAreSafeAndConsistent() {
        val nav = NavigationStateMachine.NavState()
        val settings = AppSettings()
        assertEquals(AppDestination.HOME, nav.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, nav.browserUrl)
        assertFalse(nav.browserSessionActive)
        assertNull(nav.resumableNovelRef)
        assertEquals(ApiProvider.OPENROUTER, settings.apiProvider)
        assertEquals(ApiProvider.OPENROUTER.defaultBaseUrl, settings.apiBaseUrl)
        assertFalse(settings.allowInsecureLocalHttp)
    }

    @Test
    fun scenario02_upgradeFromLegacyVersionHealsPoisonedProfilesWithoutLosingData() {
        val healed = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.DEEPSEEK,
            stored = mapOf(
                ApiProvider.DEEPSEEK to RawProviderSlot(
                    baseUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
                    apiKey = "test_ds_migrated",
                    model = "google/gemini-2.5-flash"
                ),
                ApiProvider.OPENROUTER to RawProviderSlot(
                    baseUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
                    apiKey = "test_or_migrated",
                    model = "google/gemini-2.5-flash"
                )
            ),
            legacyMigrated = false,
            legacyUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
            legacyKey = "test_or_legacy",
            legacyModel = "google/gemini-2.5-flash"
        )
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, healed[ApiProvider.DEEPSEEK]?.baseUrl)
        assertEquals("deepseek-chat", healed[ApiProvider.DEEPSEEK]?.model)
        assertEquals("test_ds_migrated", healed[ApiProvider.DEEPSEEK]?.apiKey)
        assertEquals(ApiProvider.OPENROUTER.defaultBaseUrl, healed[ApiProvider.OPENROUTER]?.baseUrl)
        assertEquals("test_or_migrated", healed[ApiProvider.OPENROUTER]?.apiKey)
    }

    @Test
    fun scenarios03to07_browserMultiSiteSearchTitleChapterAndReaderChain() {
        var nav = NavigationStateMachine.openBrowserStartPage(NavigationStateMachine.NavState())
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, nav.browserUrl)

        var addr = BrowserAddressState(
            committedUrl = nav.browserUrl,
            lastRequestedLoadUrl = nav.browserUrl,
            lastHandledExternalSeq = nav.browserNavRequestSeq
        )
        val normalized = SecurityGuard.normalizeBrowserInput("http://ranobelib.me/sample_title")
        assertEquals("https://ranobelib.me/sample_title", normalized)
        assertEquals(BrowserNavAction.ALLOW, BrowserSessionController.classifyNavigation(normalized, true))

        val searchQuery = SecurityGuard.normalizeBrowserInput("solo leveling глава 10")
        assertTrue(searchQuery.startsWith("https://www.google.com/search?q="))
        assertTrue(SettingsStore.shouldSkipHistoryEntry("solo leveling - Поиск в Google", searchQuery))

        val chUrl = "https://ranobelib.me/sample_title/v1/c10"
        addr = BrowserSessionController.onPageFinished(addr, chUrl, "Глава 10", canBack = true, canFwd = false)
        assertEquals(chUrl, addr.committedUrl)
        nav = NavigationStateMachine.updateBrowserSnapshot(
            nav,
            NavigationStateMachine.BrowserSessionSnapshot(url = chUrl, domain = "ranobelib.me", scrollY = 640)
        )

        val chapNav = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = chUrl,
                title = "Глава 10",
                domLinks = listOf(
                    DomLinkCandidate("https://ranobelib.me/sample_title/v1/c9", text = "←"),
                    DomLinkCandidate("https://ranobelib.me/sample_title/v1/c11", text = "Следующая")
                ),
                tocLinks = listOf(
                    ChapterListItem("https://ranobelib.me/sample_title/v1/c9", "Том 1 · 9"),
                    ChapterListItem(chUrl, "Том 1 · 10", isCurrent = true),
                    ChapterListItem("https://ranobelib.me/sample_title/v1/c11", "Том 1 · 11")
                )
            )
        )
        assertEquals("https://ranobelib.me/sample_title/v1/c9", chapNav.prevUrl)
        assertEquals("https://ranobelib.me/sample_title/v1/c11", chapNav.nextUrl)
        assertEquals(3, chapNav.chapterList.size)

        val novelRef = SavedReadingRef(chUrl, "Глава 10", LibraryKind.NOVEL, scrollIndex = 3)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, novelRef)
        assertEquals(AppDestination.NOVEL_READER, nav.destination)
        assertTrue(nav.returnToBrowserOnClose)
    }

    @Test
    fun scenarios08to09_novelTranslationParsing() {
        val (title, paras) = LlmApiClient.parseNumberedTranslation("[TITLE] Глава 1\n[1] Привет.\n[2] Пока.")
        assertEquals("Глава 1", title)
        assertEquals(2, paras.size)
        assertEquals("Привет.", paras[1])
        assertEquals("Пока.", paras[2])
    }

    @Test
    fun scenarios10to12_closeReturnSwitchTitlesAndRestartRestoreCleanly() {
        var nav = NavigationStateMachine.openBrowserStartPage(NavigationStateMachine.NavState())
        val titleA = "https://ranobelib.me/ru/book/title_a/ch1"
        nav = nav.copy(browserUrl = titleA)
        val sid = nav.browserSessionId
        nav = NavigationStateMachine.updateBrowserSnapshot(
            nav,
            NavigationStateMachine.BrowserSessionSnapshot(url = titleA, domain = "ranobelib.me", scrollY = 480)
        )
        val refA = SavedReadingRef(titleA, "Тайтл A · Гл. 1", LibraryKind.NOVEL, scrollIndex = 4)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, refA)
        nav = NavigationStateMachine.closeNovelReader(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(sid, nav.browserSessionId)
        assertEquals(titleA, nav.browserUrl)
        assertEquals(480, nav.browserSnapshot.scrollY)

        val titleB = "https://ranobelib.me/ru/book/title_b/ch5"
        val refB = SavedReadingRef(titleB, "Тайтл B · Гл. 5", LibraryKind.NOVEL, scrollIndex = 9)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, refB)
        assertEquals(AppDestination.NOVEL_READER, nav.destination)
        assertEquals(titleB, nav.activeNovelUrl)
        assertEquals(refB.url, nav.resumableNovelRef?.url)

        val persistedNovel = SettingsStore.parseSavedRef(SettingsStore.encodeSavedRef(refB))
        assertEquals(9, persistedNovel?.scrollIndex)

        val freshAfterRestart = NavigationStateMachine.NavState(resumableNovelRef = persistedNovel)
        val openedBrowser = NavigationStateMachine.openBrowserStartPage(freshAfterRestart)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, openedBrowser.browserUrl)
        assertNotEquals(titleA, openedBrowser.browserUrl)
        assertNotEquals(titleB, openedBrowser.browserUrl)
    }

    @Test
    fun scenarios13to14_providerSwitchingHistoryFavoritesIsolation() {
        val settings = AppSettings(
            apiProvider = ApiProvider.DEEPSEEK,
            apiBaseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
            apiKey = "test_ds_tok",
            apiModel = "deepseek-chat",
            apiProfiles = mapOf(
                ApiProvider.DEEPSEEK to ApiProfile(ApiProvider.DEEPSEEK, apiKey = "test_ds_tok", model = "deepseek-chat"),
                ApiProvider.GEMINI to ApiProfile(ApiProvider.GEMINI, apiKey = "test_gem_tok", model = "gemini-2.5-flash"),
                ApiProvider.OPENROUTER to ApiProfile(ApiProvider.OPENROUTER, apiKey = "test_or_tok", model = "google/gemini-2.5-flash")
            )
        )
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, settings.effectiveTextProfile().baseUrl)
        assertNotNull(
            ApiProfileManager.validateCombination(ApiProvider.DEEPSEEK, ApiProvider.OPENROUTER.defaultBaseUrl, "deepseek-chat")
        )

        val hist = listOf(
            ChatSession("c1", "Тайтл A", "https://ranobelib.me/ru/book/1?utm_source=x", "web", 10L),
            ChatSession("c2", "Тайтл B", "https://ranobelib.me/ru/book/2", "novel", 20L)
        )
        val deduped = SettingsStore.deduplicateChats(
            hist,
            ChatSession("c3", "Тайтл A", "https://ranobelib.me/ru/book/1/", "web", 30L)
        )
        assertEquals(2, deduped.size)
        assertEquals("c3", deduped[0].id)
    }
}
