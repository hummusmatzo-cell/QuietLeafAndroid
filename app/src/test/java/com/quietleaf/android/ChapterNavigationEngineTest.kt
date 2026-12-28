package com.quietleaf.android

import com.quietleaf.android.data.SettingsStore
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.chapter.ChapterAdapterRegistry
import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterListParser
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ChapterNavigationEngineTest {

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    // 1 & 2. Next and Previous chapter via standard HTML links
    @Test
    fun resolvesNextAndPrevViaStandardHtmlLinks() {
        val snap = PageNavSnapshot(
            url = "https://example.org/novel/chapter-10",
            title = "Chapter 10",
            domLinks = listOf(
                DomLinkCandidate(url = "https://example.org/novel/chapter-9", text = "Previous Chapter", rel = "prev"),
                DomLinkCandidate(url = "https://example.org/novel/chapter-11", text = "Next Chapter", rel = "next")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.EXPLICIT_DOM_LINKS, res.strategyUsed)
        assertEquals("https://example.org/novel/chapter-9", res.prevUrl)
        assertEquals("https://example.org/novel/chapter-11", res.nextUrl)
    }

    // 3. JavaScript/SPA navigation via data-href / aria-label / icon class
    @Test
    fun resolvesJsAriaAndRussianLinks() {
        val snap = PageNavSnapshot(
            url = "https://reader.example.org/story/glava-5",
            title = "Глава 5",
            domLinks = listOf(
                DomLinkCandidate(
                    url = "https://reader.example.org/story/glava-4",
                    ariaLabel = "Предыдущая глава",
                    cssMeta = "btn-prev-chap fa-chevron-left"
                ),
                DomLinkCandidate(
                    url = "https://reader.example.org/story/glava-6",
                    ariaLabel = "Следующая глава",
                    cssMeta = "btn-next-chap fa-chevron-right"
                )
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.EXPLICIT_DOM_LINKS, res.strategyUsed)
        assertEquals("https://reader.example.org/story/glava-4", res.prevUrl)
        assertEquals("https://reader.example.org/story/glava-6", res.nextUrl)
    }

    // 4. Dropdown <select> chapter list
    @Test
    fun resolvesAdjacentChaptersFromSelectDropdown() {
        val snap = PageNavSnapshot(
            url = "https://novel.example.org/read/12",
            title = "Глава 12",
            selectOptions = listOf(
                ChapterListItem("https://novel.example.org/read/11", "Глава 11"),
                ChapterListItem("https://novel.example.org/read/12", "Глава 12", isCurrent = true),
                ChapterListItem("https://novel.example.org/read/13", "Глава 13")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.CHAPTER_LIST, res.strategyUsed)
        assertEquals("https://novel.example.org/read/11", res.prevUrl)
        assertEquals("https://novel.example.org/read/13", res.nextUrl)
        assertEquals(3, res.chapterList.size)
    }

    // 5. Descending TOC list with Prologue, Special, Side Story, Bonus, 10.5 and duplicates
    @Test
    fun resolvesDescendingTocWithSpecialChaptersAndDeduplicates() {
        val snap = PageNavSnapshot(
            url = "https://manga.example.org/title/ch-10.5",
            title = "Chapter 10.5",
            tocLinks = listOf(
                ChapterListItem("https://manga.example.org/title/bonus", "Bonus Story"),
                ChapterListItem("https://manga.example.org/title/ch-11", "Chapter 11"),
                ChapterListItem("https://manga.example.org/title/ch-10.5", "Chapter 10.5", isCurrent = true),
                ChapterListItem("https://manga.example.org/title/ch-10.5", "Chapter 10.5 duplicate"),
                ChapterListItem("https://manga.example.org/title/ch-10", "Chapter 10"),
                ChapterListItem("https://manga.example.org/title/prologue", "Prologue")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.CHAPTER_LIST, res.strategyUsed)
        assertEquals(5, res.chapterList.size)
        // Descending order: earlier chapter is index+1, next chapter is index-1
        assertEquals("https://manga.example.org/title/ch-10", res.prevUrl)
        assertEquals("https://manga.example.org/title/ch-11", res.nextUrl)
        assertNull(ChapterListParser.extractChapterNumber("Prologue", ""))
        assertNull(ChapterListParser.extractChapterNumber("Special", ""))
        assertNull(ChapterListParser.extractChapterNumber("Side Story", ""))
        assertNull(ChapterListParser.extractChapterNumber("Bonus", ""))
        assertEquals(10.5, ChapterListParser.extractChapterNumber("Chapter 10.5", "") ?: -1.0, 0.001)
    }

    // 6. Numeric URL patterns with async verification
    @Test
    fun urlPatternCandidatesVerifiedBeforePromotion() = runBlocking {
        val patterns = listOf(
            "https://example.org/chapter-10" to ("https://example.org/chapter-9" to "https://example.org/chapter-11"),
            "https://example.org/chapter/10" to ("https://example.org/chapter/9" to "https://example.org/chapter/11"),
            "https://example.org/novel/10" to ("https://example.org/novel/9" to "https://example.org/novel/11"),
            "https://example.org/manga/episode-10" to ("https://example.org/manga/episode-9" to "https://example.org/manga/episode-11"),
            "https://example.org/book/009" to (null to null) // not a chapter keyword -> untouched
        )
        for ((url, expected) in patterns.take(4)) {
            val (p, n) = ChapterUrlResolver.deriveAdjacentUrls(url)
            assertEquals("Prev for $url", expected.first, p)
            assertEquals("Next for $url", expected.second, n)
        }
        val (bp, bn) = ChapterUrlResolver.deriveAdjacentUrls(patterns[4].first)
        assertNull(bp)
        assertNull(bn)

        // When verifier confirms prev exists (200) and next does not (404)
        val snap = PageNavSnapshot(url = "https://example.org/chapter-10", domVersion = 1L)
        val unverified = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.URL_PATTERN, unverified.strategyUsed)
        assertNull(unverified.prevUrl)
        assertNull(unverified.nextUrl)
        assertNotNull(unverified.unverifiedPrevCandidate)
        assertNotNull(unverified.unverifiedNextCandidate)

        val verified = ChapterNavigationEngine.analyzeAndVerify(snap) { cand ->
            cand.endsWith("chapter-9")
        }
        assertEquals("https://example.org/chapter-9", verified.prevUrl)
        assertNull(verified.nextUrl)
    }

    // 7. Non-standard URL via dynamically registered custom SiteAdapter
    @Test
    fun customSiteAdapterResolvesNonStandardUrlsWithoutEngineChanges() {
        val adapterId = "test_custom_slug_adapter"
        val custom = object : ChapterSiteAdapter {
            override val id: String = adapterId
            override fun matches(url: String): Boolean = url.contains("custom-reader.example/")
            override fun extractChapterLabel(url: String, title: String): String = "Арка · Финал"
            override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult {
                return ChapterNavigationResult(
                    currentUrl = snapshot.url,
                    prevUrl = "https://custom-reader.example/arc-a",
                    nextUrl = "https://custom-reader.example/arc-c",
                    currentChapterLabel = "Арка · Финал",
                    strategyUsed = NavigationStrategyKind.SITE_ADAPTER,
                    confidence = 88
                )
            }
        }
        try {
            ChapterAdapterRegistry.register(custom)
            val res = ChapterNavigationEngine.analyze(
                PageNavSnapshot(url = "https://custom-reader.example/arc-b", domVersion = 2L)
            )
            assertEquals(NavigationStrategyKind.SITE_ADAPTER, res.strategyUsed)
            assertEquals("https://custom-reader.example/arc-a", res.prevUrl)
            assertEquals("https://custom-reader.example/arc-c", res.nextUrl)
            assertEquals("Арка · Финал", res.currentChapterLabel)
        } finally {
            ChapterAdapterRegistry.unregister(adapterId)
        }
    }

    // 8 & 9. Missing next chapter (last) and missing prev chapter (first)
    @Test
    fun handlesFirstAndLastChapterInListGracefully() {
        val list = listOf(
            ChapterListItem("https://example.org/c1", "Глава 1"),
            ChapterListItem("https://example.org/c2", "Глава 2")
        )
        val firstRes = ChapterNavigationEngine.analyze(
            PageNavSnapshot(url = "https://example.org/c1", tocLinks = list)
        )
        assertNull(firstRes.prevUrl)
        assertEquals("https://example.org/c2", firstRes.nextUrl)

        val lastRes = ChapterNavigationEngine.analyze(
            PageNavSnapshot(url = "https://example.org/c2", tocLinks = list)
        )
        assertEquals("https://example.org/c1", lastRes.prevUrl)
        assertNull(lastRes.nextUrl)
    }

    // 10. Distinguishes in-chapter page pagination from chapter transitions
    @Test
    fun rejectsInChapterPaginationLinksAsChapterSwitch() {
        assertTrue(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/ch-5?page=1",
                "https://manga.example.org/read/ch-5?page=2",
                "Next page"
            )
        )
        assertTrue(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/ch-5/page/1",
                "https://manga.example.org/read/ch-5/page/2",
                "2"
            )
        )
        assertFalse(
            ChapterUrlResolver.isInChapterPaginationLink(
                "https://manga.example.org/read/ch-5",
                "https://manga.example.org/read/ch-6",
                "Next Chapter"
            )
        )

        val snap = PageNavSnapshot(
            url = "https://manga.example.org/read/ch-5?page=1",
            domLinks = listOf(
                DomLinkCandidate("https://manga.example.org/read/ch-5?page=2", text = "Next Page"),
                DomLinkCandidate("https://manga.example.org/read/ch-6", text = "Next Chapter")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals("https://manga.example.org/read/ch-6", res.nextUrl)
    }

    // 11. Cache hit by (url, domVersion) and invalidation on new domVersion
    @Test
    fun cachesAnalysisByUrlAndDomVersion() {
        val snapV1 = PageNavSnapshot(url = "https://cache.example.org/story/prologue", domVersion = 1L)
        val r1 = ChapterNavigationEngine.analyze(snapV1)
        assertEquals(NavigationStrategyKind.MANUAL_FALLBACK, r1.strategyUsed)

        // Same (url, domVersion) returns cached result even if domLinks changed
        val snapV1Mutated = snapV1.copy(
            domLinks = listOf(
                DomLinkCandidate("https://cache.example.org/story/part-2", text = "Next Chapter", rel = "next")
            )
        )
        val r1Cached = ChapterNavigationEngine.analyze(snapV1Mutated)
        assertEquals(NavigationStrategyKind.MANUAL_FALLBACK, r1Cached.strategyUsed)
        assertNull(r1Cached.nextUrl)

        // New domVersion invalidates cache and recomputes
        val snapV2 = snapV1Mutated.copy(domVersion = 2L)
        val r2 = ChapterNavigationEngine.analyze(snapV2)
        assertEquals(NavigationStrategyKind.EXPLICIT_DOM_LINKS, r2.strategyUsed)
        assertEquals("https://cache.example.org/story/part-2", r2.nextUrl)
    }

    // 12. Telegram and cross-domain links rejected in DOM & chapter lists
    @Test
    fun rejectsExternalAndTelegramLinksInNavigation() {
        val snap = PageNavSnapshot(
            url = "https://novel.example.org/ch-1",
            domLinks = listOf(
                DomLinkCandidate("https://t.me/somechannel", text = "Next Chapter", rel = "next"),
                DomLinkCandidate("https://evil.other.org/ch-2", text = "Next Chapter", rel = "next")
            ),
            tocLinks = listOf(
                ChapterListItem("https://t.me/somechannel", "Telegram"),
                ChapterListItem("https://novel.example.org/ch-1", "Ch 1", isCurrent = true)
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertNull(res.nextUrl)
        assertNull(res.prevUrl)
        assertEquals(1, res.chapterList.size)
    }

    // 13, 14 & 15. Independent Novel chapter switching, stale consume guard, and progress preservation
    @Test
    fun independentNovelSwitchingAndProgressPreservation() {
        val ch5 = SavedReadingRef("https://novel.example.org/ch-5", "Глава 5", LibraryKind.NOVEL, scrollIndex = 12)
        val ch8 = SavedReadingRef("https://novel.example.org/ch-8", "Глава 8", LibraryKind.NOVEL, scrollIndex = 4)

        var state = NavigationStateMachine.NavState()
        state = NavigationStateMachine.onNovelChapterOpened(state, ch5)
        assertEquals(AppDestination.NOVEL_READER, state.destination)
        assertEquals(ch5.url, state.activeNovelUrl)

        state = NavigationStateMachine.onNovelChapterOpened(state, ch8)
        assertEquals(AppDestination.NOVEL_READER, state.destination)
        assertEquals(ch8.url, state.activeNovelUrl)

        // Rapid switch stale consume ignored
        state = NavigationStateMachine.openExplicitUrlInBrowser(state, "https://novel.example.org/ch-9", "novel", 10L)
        state = NavigationStateMachine.openExplicitUrlInBrowser(state, "https://novel.example.org/ch-10", "novel", 11L)
        assertEquals("novel", NavigationStateMachine.consumeAutoExtract(state, 10L).autoExtractKind)
        assertNull(NavigationStateMachine.consumeAutoExtract(state, 11L).autoExtractKind)

        // Progress round-trip intact
        val encoded = SettingsStore.encodeSavedRef(ch5)
        val decoded = SettingsStore.parseSavedRef(encoded)
        assertEquals(12, decoded?.scrollIndex)
        assertEquals(ch5.url, decoded?.url)
    }

    @Test
    fun resolvesRussianStandaloneCamelSnakeSvgAndArrowLinks() {
        val snapRu = PageNavSnapshot(
            url = "https://ranobe.example.org/story/glava-5",
            domLinks = listOf(
                DomLinkCandidate("https://ranobe.example.org/story/glava-4", text = "Предыдущая"),
                DomLinkCandidate("https://ranobe.example.org/story/glava-6", text = "Следующая")
            )
        )
        val resRu = ChapterNavigationEngine.analyze(snapRu)
        assertEquals("https://ranobe.example.org/story/glava-4", resRu.prevUrl)
        assertEquals("https://ranobe.example.org/story/glava-6", resRu.nextUrl)

        val snapNextRu = PageNavSnapshot(
            url = "https://ranobe.example.org/story/glava-8",
            domLinks = listOf(
                DomLinkCandidate("https://ranobe.example.org/story/glava-7", text = "←"),
                DomLinkCandidate("https://ranobe.example.org/story/glava-9", text = "Далее")
            )
        )
        val resNextRu = ChapterNavigationEngine.analyze(snapNextRu)
        assertEquals("https://ranobe.example.org/story/glava-7", resNextRu.prevUrl)
        assertEquals("https://ranobe.example.org/story/glava-9", resNextRu.nextUrl)

        val snapCamel = PageNavSnapshot(
            url = "https://comic.example.org/read/10",
            domLinks = listOf(
                DomLinkCandidate("https://comic.example.org/read/9", cssMeta = "prevBtn fa-chevron-left"),
                DomLinkCandidate("https://comic.example.org/read/11", cssMeta = "nextBtn fa-chevron-right")
            )
        )
        val resCamel = ChapterNavigationEngine.analyze(snapCamel)
        assertEquals("https://comic.example.org/read/9", resCamel.prevUrl)
        assertEquals("https://comic.example.org/read/11", resCamel.nextUrl)

        val snapSnake = PageNavSnapshot(
            url = "https://comic.example.org/read/20",
            domLinks = listOf(
                DomLinkCandidate("https://comic.example.org/read/19", cssMeta = "prev_chapter"),
                DomLinkCandidate("https://comic.example.org/read/21", cssMeta = "next_chapter")
            )
        )
        val resSnake = ChapterNavigationEngine.analyze(snapSnake)
        assertEquals("https://comic.example.org/read/19", resSnake.prevUrl)
        assertEquals("https://comic.example.org/read/21", resSnake.nextUrl)

        val snapArrows = PageNavSnapshot(
            url = "https://comic.example.org/read/30",
            domLinks = listOf(
                DomLinkCandidate("https://comic.example.org/read/29", text = "«"),
                DomLinkCandidate("https://comic.example.org/read/31", text = "→")
            )
        )
        val resArrows = ChapterNavigationEngine.analyze(snapArrows)
        assertEquals("https://comic.example.org/read/29", resArrows.prevUrl)
        assertEquals("https://comic.example.org/read/31", resArrows.nextUrl)
    }

    @Test
    fun engineComplementsMissingDirectionFromAdapterAndUrlPattern() {
        // DOM only exposes next -> VolumeChapterPathAdapter fills missing prev
        val snapAdapterFill = PageNavSnapshot(
            url = "https://novel.example.org/my_work/v2/c10",
            domLinks = listOf(
                DomLinkCandidate("https://novel.example.org/my_work/v2/c9", text = ""),
                DomLinkCandidate("https://novel.example.org/my_work/v2/c11", text = "Следующая глава", rel = "next")
            )
        )
        val r1 = ChapterNavigationEngine.analyze(snapAdapterFill)
        assertEquals("https://novel.example.org/my_work/v2/c9", r1.prevUrl)
        assertEquals("https://novel.example.org/my_work/v2/c11", r1.nextUrl)

        // DOM only exposes prev -> URL pattern fills unverifiedNextCandidate
        val snapUrlFill = PageNavSnapshot(
            url = "https://novel.example.org/book/chapter-10",
            domLinks = listOf(
                DomLinkCandidate("https://novel.example.org/book/chapter-9", text = "Предыдущая глава", rel = "prev")
            )
        )
        val r2 = ChapterNavigationEngine.analyze(snapUrlFill)
        assertEquals("https://novel.example.org/book/chapter-9", r2.prevUrl)
        assertNull(r2.nextUrl)
        assertEquals("https://novel.example.org/book/chapter-11", r2.unverifiedNextCandidate)
    }

    @Test
    fun numericSelectDropdownProducesActionableNavWithoutFabricatingUrls() {
        val snap = PageNavSnapshot(
            url = "https://reader.example.org/manga/some-slug",
            selectOptions = listOf(
                ChapterListItem(url = "", title = "Глава 1", selectValue = "101", selectSelector = "#chapter-select", chapterId = "101"),
                ChapterListItem(url = "", title = "Глава 2", selectValue = "102", selectSelector = "#chapter-select", chapterId = "102", isCurrent = true),
                ChapterListItem(url = "", title = "Глава 3", selectValue = "103", selectSelector = "#chapter-select", chapterId = "103")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.CHAPTER_LIST, res.strategyUsed)
        assertEquals(com.quietleaf.android.engine.chapter.ChapterNavMechanism.SELECT_DROPDOWN, res.mechanism)
        // Must NEVER invent URLs from bare numeric IDs!
        assertNull(res.prevUrl)
        assertNull(res.nextUrl)
        assertNotNull(res.prevAction)
        assertNotNull(res.nextAction)
        assertTrue(res.prevAction!!.isActionable)
        assertTrue(res.nextAction!!.isActionable)
        assertEquals("#chapter-select", res.prevAction!!.selectSelector)
        assertEquals("101", res.prevAction!!.selectValue)
        assertEquals("103", res.nextAction!!.selectValue)
        assertEquals(3, res.chapterList.size)
    }

    @Test
    fun multiVolumeDecimalAndSpecialChaptersOrderCorrectlyBothDirections() {
        val m = ChapterListParser.parseChapterMeta("Том 2 · Глава 1.5")
        assertEquals(2, m.volume)
        assertEquals(1.5, m.number ?: -1.0, 0.001)
        assertFalse(m.isSpecial)

        val sp = ChapterListParser.parseChapterMeta("Том 1 · Экстра")
        assertEquals(1, sp.volume)
        assertNull(sp.number)
        assertTrue(sp.isSpecial)

        // Descending multi-volume list: Vol 2 Ch 1.5 -> Vol 2 Ch 1 -> Vol 1 Extra -> Vol 1 Ch 10
        val desc = listOf(
            ChapterListItem("https://site.example.org/r/v2/c1.5", "Том 2 · Глава 1.5"),
            ChapterListItem("https://site.example.org/r/v2/c1", "Том 2 · Глава 1", isCurrent = true),
            ChapterListItem("https://site.example.org/r/v1/extra", "Том 1 · Экстра"),
            ChapterListItem("https://site.example.org/r/v1/c10", "Том 1 · Глава 10")
        )
        val res = ChapterNavigationEngine.analyze(PageNavSnapshot(url = "https://site.example.org/r/v2/c1", tocLinks = desc))
        // Because list is descending across volume boundary: prev is older (index+1), next is newer (index-1)
        assertEquals("https://site.example.org/r/v1/extra", res.prevUrl)
        assertEquals("https://site.example.org/r/v2/c1.5", res.nextUrl)
    }

    @Test
    fun jsSpaButtonsWorkWithoutHrefAndRejectPaginationButtons() {
        val snap = PageNavSnapshot(
            url = "https://spa.example.org/reader/abc",
            domLinks = listOf(
                DomLinkCandidate(url = "", text = "Next Page", cssMeta = "btn-page-next", clickSelector = "#page-next"),
                DomLinkCandidate(url = "", text = "Предыдущая глава", clickSelector = "button.prev-chap"),
                DomLinkCandidate(url = "", text = "Следующая глава", clickSelector = "button.next-chap")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.EXPLICIT_DOM_LINKS, res.strategyUsed)
        assertEquals(com.quietleaf.android.engine.chapter.ChapterNavMechanism.JS_CLICK_ACTION, res.mechanism)
        assertNull(res.prevUrl)
        assertNull(res.nextUrl)
        assertEquals("button.prev-chap", res.prevAction?.clickSelector)
        assertEquals("button.next-chap", res.nextAction?.clickSelector)
    }

    @Test
    fun largeWindowedTocKeepsCurrentAndNeighborsAndTotalCount() {
        val snap = PageNavSnapshot(
            url = "https://big.example.org/novel/read?cid=850",
            totalChapterCount = 1200,
            tocLinks = listOf(
                ChapterListItem("", "Глава 849", chapterId = "849", clickSelector = ".ch-849"),
                ChapterListItem("", "Глава 850", chapterId = "850", clickSelector = ".ch-850"),
                ChapterListItem("", "Глава 851", chapterId = "851", clickSelector = ".ch-851")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(1200, res.totalChapterCount)
        assertEquals(".ch-849", res.prevAction?.clickSelector)
        assertEquals(".ch-851", res.nextAction?.clickSelector)
        assertEquals("Глава 850", res.currentChapterLabel)
    }

    @Test
    fun mixedStrategiesUnifyUrlPrevWithJsNext() {
        val snap = PageNavSnapshot(
            url = "https://mix.example.org/read/ch-5",
            domLinks = listOf(
                DomLinkCandidate(url = "https://mix.example.org/read/ch-4", text = "Предыдущая глава", rel = "prev"),
                DomLinkCandidate(url = "", text = "Следующая глава", clickSelector = "#next-btn")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals("https://mix.example.org/read/ch-4", res.prevUrl)
        assertEquals("https://mix.example.org/read/ch-4", res.prevAction?.url)
        assertNull(res.nextUrl)
        assertEquals("#next-btn", res.nextAction?.clickSelector)
    }
}
