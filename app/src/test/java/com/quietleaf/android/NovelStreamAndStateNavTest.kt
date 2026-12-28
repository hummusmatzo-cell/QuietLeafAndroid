package com.quietleaf.android

import com.quietleaf.android.engine.ChapterExporter
import com.quietleaf.android.engine.ExportContentMode
import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.ChapterNavigationResult
import com.quietleaf.android.engine.chapter.DomLinkCandidate
import com.quietleaf.android.engine.chapter.NavigationStrategyKind
import com.quietleaf.android.engine.chapter.PageNavSnapshot
import com.quietleaf.android.engine.chapter.WebExtractionScripts
import com.quietleaf.android.engine.chapter.WebNovelSiteAdapter
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.NovelChapterSession
import com.quietleaf.android.model.NovelParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NovelStreamAndStateNavTest {

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    @Test
    fun webNovel_stateNavLinksAreResolvedBySiteAdapter() {
        val bookId = "11022733006234505"
        val cur = "https://www.webnovel.com/book/demo_${bookId}/chapter-2_29600000000000002"
        val prev = "https://www.webnovel.com/book/${bookId}/29600000000000001"
        val next = "https://www.webnovel.com/book/${bookId}/29600000000000003"

        val snap = PageNavSnapshot(
            url = cur,
            title = "Chapter 2",
            domLinks = listOf(
                DomLinkCandidate(url = next, text = "Next Chapter", rel = "next", cssMeta = "ql-state-nav"),
                DomLinkCandidate(url = prev, text = "Previous Chapter", rel = "prev", cssMeta = "ql-state-nav")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.SITE_ADAPTER, res.strategyUsed)
        assertEquals(next, res.nextUrl)
        assertEquals(prev, res.prevUrl)
    }

    @Test
    fun genericSite_streamNavLinksResolveWithoutOnPageButtons() {
        val cur = "https://example-novel.org/novel/x/chapter-2"
        val prev = "https://example-novel.org/novel/x/chapter-1"
        val next = "https://example-novel.org/novel/x/chapter-3"

        val snap = PageNavSnapshot(
            url = cur,
            title = "Chapter 2",
            domLinks = listOf(
                DomLinkCandidate(url = next, text = "Next Chapter", rel = "next", cssMeta = "ql-stream-next"),
                DomLinkCandidate(url = prev, text = "Previous Chapter", rel = "prev", cssMeta = "ql-stream-prev")
            )
        )
        val res = ChapterNavigationEngine.analyze(snap)
        assertEquals(next, res.nextUrl)
        assertEquals(prev, res.prevUrl)
    }

    @Test
    fun extractNovelScript_containsStreamStateAndNoiseHelpers() {
        val js = WebExtractionScripts.EXTRACT_NOVEL_JS
        assertTrue(js.contains("function qlCollectStateNav"))
        assertTrue(js.contains("function qlCollectStreamNav"))
        assertTrue(js.contains("function qlCollectDataAttrNav"))
        assertTrue(js.contains("function qlCollectSameBookDomToc"))
        assertTrue(js.contains("function qlFindChapterUnits"))
        assertTrue(js.contains("function qlCleanClone"))
        assertTrue(js.contains("isLocked"))
        val asyncJs = WebExtractionScripts.buildStartAsyncNavJs("tok_test")
        assertTrue(asyncJs.contains("get-chapter-list"))
        assertTrue(asyncJs.contains("parseWebNovelChapterJson"))
        assertTrue(asyncJs.contains("parseGenericCatalogHtml"))
        assertTrue(WebExtractionScripts.buildPollAsyncNavJs("tok_test").contains("tok_test"))
    }

    @Test
    fun mergeWithKnownChapterList_preservesWebNovelListAndComputesAdjacent() {
        val bookId = "36149043000338405"
        val ch1 = "https://www.webnovel.com/book/$bookId/97053080977210186"
        val ch2 = "https://www.webnovel.com/book/$bookId/97053080977210187"
        val ch3 = "https://www.webnovel.com/book/$bookId/97053080977210188"
        val known = listOf(
            ChapterListItem(url = ch1, title = "Chapter 1: Average Aiden", chapterId = "97053080977210186", isCurrent = true),
            ChapterListItem(url = ch2, title = "Chapter 2: Strange Man", chapterId = "97053080977210187"),
            ChapterListItem(url = ch3, title = "Chapter 3: Awakening", chapterId = "97053080977210188")
        )
        val emptyNav = ChapterNavigationResult(currentUrl = ch2)
        val merged = ChapterNavigationEngine.mergeWithKnownChapterList(ch2, emptyNav, known)
        assertEquals(3, merged.chapterList.size)
        assertEquals(ch1, merged.prevUrl)
        assertEquals(ch3, merged.nextUrl)
        assertTrue(merged.chapterList[1].isCurrent)
        assertFalse(merged.chapterList[0].isCurrent)
    }

    @Test
    fun mergeWithKnownChapterList_rejectsDifferentBook() {
        val bookA = "36149043000338405"
        val bookB = "11122233344455566"
        val known = listOf(
            ChapterListItem(url = "https://www.webnovel.com/book/$bookA/97053080977210186", title = "Chapter 1"),
            ChapterListItem(url = "https://www.webnovel.com/book/$bookA/97053080977210187", title = "Chapter 2")
        )
        val otherUrl = "https://www.webnovel.com/book/$bookB/88888888888888881"
        val merged = ChapterNavigationEngine.mergeWithKnownChapterList(otherUrl, ChapterNavigationResult(currentUrl = otherUrl), known)
        assertTrue(merged.chapterList.isEmpty())
        assertNull(merged.nextUrl)
        assertNull(merged.prevUrl)
    }

    @Test
    fun mergeWithKnownChapterList_genericSitePreservesList() {
        val ch1 = "https://example-novel.org/novel/my-story/chapter-1"
        val ch2 = "https://example-novel.org/novel/my-story/chapter-2"
        val ch3 = "https://example-novel.org/novel/my-story/chapter-3"
        val known = listOf(
            ChapterListItem(url = ch1, title = "Chapter 1", isCurrent = true),
            ChapterListItem(url = ch2, title = "Chapter 2"),
            ChapterListItem(url = ch3, title = "Chapter 3")
        )
        val merged = ChapterNavigationEngine.mergeWithKnownChapterList(ch2, ChapterNavigationResult(currentUrl = ch2), known)
        assertEquals(3, merged.chapterList.size)
        assertEquals(ch1, merged.prevUrl)
        assertEquals(ch3, merged.nextUrl)
        assertTrue(merged.chapterList[1].isCurrent)
    }

    @Test
    fun webNovel_localePrefixRuIsSupported() {
        val bookId = "36149043000338405"
        val ch1 = "https://www.webnovel.com/ru/book/locking-in-with-my-life-system_${bookId}/average-aiden_97053080977210186"
        val ch2 = "https://www.webnovel.com/ru/book/locking-in-with-my-life-system_${bookId}/strange-man_97053122047828659"
        val ch3 = "https://www.webnovel.com/ru/book/${bookId}/97077178293871307"

        assertTrue(WebNovelSiteAdapter.matches(ch1))
        assertEquals(bookId to "97053080977210186", WebNovelSiteAdapter.parseBookAndChapterIds(ch1))

        val snap = PageNavSnapshot(
            url = ch1,
            title = "Глава 1: Average Aiden",
            tocLinks = listOf(
                ChapterListItem(url = ch1, title = "Chapter 1: Average Aiden", chapterId = "97053080977210186", isCurrent = true),
                ChapterListItem(url = ch2, title = "Chapter 2: Strange Man", chapterId = "97053122047828659"),
                ChapterListItem(url = ch3, title = "Chapter 3", chapterId = "97077178293871307")
            )
        )
        val analyzed = ChapterNavigationEngine.analyze(snap)
        assertEquals(NavigationStrategyKind.SITE_ADAPTER, analyzed.strategyUsed)
        assertEquals(ch2, analyzed.nextUrl)
        assertEquals(3, analyzed.chapterList.size)

        val merged = ChapterNavigationEngine.mergeWithKnownChapterList(ch2, ChapterNavigationResult(currentUrl = ch2), analyzed.chapterList)
        assertEquals(ch1, merged.prevUrl)
        assertEquals(ch3, merged.nextUrl)
    }

    @Test
    fun llmApi_modelsEndpointAndParserWorkWithoutHardcodedPresets() {
        assertTrue(ApiProvider.entries.all { it.suggestedModels.isEmpty() })
        assertEquals("", ApiProvider.CUSTOM.defaultBaseUrl)
        assertTrue(ApiProvider.entries.filter { it != ApiProvider.CUSTOM }.all { it.defaultBaseUrl.isNotBlank() })

        assertEquals(
            "https://openrouter.ai/api/v1/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.OPENROUTER, ApiProvider.OPENROUTER.defaultBaseUrl)
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.DEEPSEEK, ApiProvider.DEEPSEEK.defaultBaseUrl)
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl)
        )
        assertEquals(
            "https://api.openai.com/v1/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.OPENAI, ApiProvider.OPENAI.defaultBaseUrl)
        )
        assertEquals(
            "https://api.groq.com/openai/v1/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.CUSTOM, "https://api.groq.com/openai/v1/chat/completions")
        )
        assertEquals(
            "https://api.anthropic.com/v1/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.CLAUDE, ApiProvider.CLAUDE.defaultBaseUrl)
        )
        assertEquals(
            "http://127.0.0.1:11434/v1/models",
            LlmApiClient.resolveModelsEndpointUrl(ApiProvider.CUSTOM, "http://127.0.0.1:11434/v1/chat/completions")
        )

        val openAiJson = """{"data":[{"id":"gpt-4o-mini"},{"id":"gpt-4.1"},{"id":"gpt-4o-mini"}]}"""
        assertEquals(listOf("gpt-4.1", "gpt-4o-mini"), LlmApiClient.parseAvailableModelsJson(openAiJson))

        val geminiJson = """{"models":[{"name":"models/gemini-2.5-pro"},{"name":"models/gemini-2.5-flash"}]}"""
        assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro"), LlmApiClient.parseAvailableModelsJson(geminiJson))
    }

    @Test
    fun novelImages_classifierAndExporterHandleInlineIllustrations() {
        val imgOnlyTwo = listOf(
            "[[QL_IMG]]https://cdn.example.org/art1.jpg",
            "[[QL_IMG]]https://cdn.example.org/art2.png"
        )
        assertTrue(PageContentClassifier.isValidNovelExtraction("https://example.org/novel/ch-1", imgOnlyTwo))

        val oneImgShortText = listOf(
            "[[QL_IMG]]https://cdn.example.org/art1.jpg",
            "A short illustrated chapter note that still provides meaningful reading context beyond eighty characters."
        )
        assertTrue(PageContentClassifier.isValidNovelExtraction("https://example.org/novel/ch-1", oneImgShortText))

        val session = NovelChapterSession(
            title = "Chapter 1",
            sourceUrl = "https://example.org/novel/ch-1",
            siteHost = "example.org",
            paragraphs = listOf(
                NovelParagraph(index = 1, original = "Opening paragraph."),
                NovelParagraph(index = 2, original = "", imageUrl = "https://cdn.example.org/art1.jpg"),
                NovelParagraph(index = 3, original = "Closing paragraph.")
            )
        )
        assertTrue(session.paragraphs[1].isImage)
        val txt = ChapterExporter.buildTxt(session, ExportContentMode.ORIGINAL).toString(Charsets.UTF_8)
        assertTrue(txt.contains("Opening paragraph."))
        assertTrue(txt.contains("Closing paragraph."))
        assertFalse(txt.contains("QL_IMG"))
        val epubBytes = ChapterExporter.buildEpub(session, ExportContentMode.ORIGINAL)
        assertTrue(epubBytes.isNotEmpty())
    }
}
