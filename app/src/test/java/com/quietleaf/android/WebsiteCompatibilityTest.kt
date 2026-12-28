package com.quietleaf.android

import com.quietleaf.android.engine.BrowserAddressState
import com.quietleaf.android.engine.BrowserErrorKind
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.ChapterUrlResolver
import com.quietleaf.android.engine.chapter.DomLinkCandidate
import com.quietleaf.android.engine.chapter.PageNavSnapshot
import com.quietleaf.android.engine.chapter.WebExtractionScripts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Universal Website Compatibility test suite covering:
 *  - WebNovel & novel platforms
 *  - SPA navigation, Shadow DOM / same-origin iframe extraction scripts
 *  - Opaque 6+ digit ID derivation guard & Cloudflare/WAF Access-Block detection (no bypass)
 */
class WebsiteCompatibilityTest {

    @Before
    fun setup() {
        ChapterNavigationEngine.clearCache()
    }

    @Test
    fun opaqueIdsAndKnownPlatforms_neverBlindlyIncrementChapterNumbers() {
        val blockedUrls = listOf(
            "https://www.webnovel.com/book/demo_11022733006234505/chapter-1_29600000000000001",
            "https://ficbook.net/readfic/1234567",
            "https://author.today/reader/123456",
            "https://example.org/read/chapter-654321"
        )
        for (url in blockedUrls) {
            val (p, n) = ChapterUrlResolver.deriveAdjacentUrls(url)
            assertNull("Must not fabricate prev for $url", p)
            assertNull("Must not fabricate next for $url", n)
        }
    }

    @Test
    fun queryEpisodesAndCjkLabels_resolveCorrectly() {
        val korean = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://novel.example.org/detail?titleId=123&no=10",
                domLinks = listOf(
                    DomLinkCandidate("https://novel.example.org/detail?titleId=123&no=9", text = "이전화"),
                    DomLinkCandidate("https://novel.example.org/detail?titleId=123&no=11", text = "다음화")
                )
            )
        )
        assertEquals("https://novel.example.org/detail?titleId=123&no=9", korean.prevUrl)
        assertEquals("https://novel.example.org/detail?titleId=123&no=11", korean.nextUrl)

        val chinese = ChapterNavigationEngine.analyze(
            PageNavSnapshot(
                url = "https://novel.example.org/书/第10话",
                domLinks = listOf(
                    DomLinkCandidate("https://novel.example.org/书/第9话", text = "上一话"),
                    DomLinkCandidate("https://novel.example.org/书/第11话", text = "下一话")
                )
            )
        )
        assertEquals("https://novel.example.org/书/第9话", chinese.prevUrl)
        assertEquals("https://novel.example.org/书/第11话", chinese.nextUrl)
    }

    @Test
    fun spaNavigation_commitsWithoutReloadEcho() {
        var st = BrowserAddressState(
            committedUrl = "https://spa.example.org/novel/demo/1",
            lastRequestedLoadUrl = "https://spa.example.org/novel/demo/1",
            lastHandledExternalSeq = 1L
        )
        st = BrowserSessionController.onUrlCommitted(st, "https://spa.example.org/novel/demo/2", "Глава 2", true, false)
        assertEquals("https://spa.example.org/novel/demo/2", st.committedUrl)
        assertNull(BrowserSessionController.onExternalNavigationRequest(st, "https://spa.example.org/novel/demo/2/", 2L).loadUrlCommand)
    }

    @Test
    fun extractionScripts_supportShadowDomSameOriginIframeAndAccessBlock() {
        val script = WebExtractionScripts.EXTRACT_NOVEL_JS
        assertTrue(script.contains("function qlCollectRoots()"))
        assertTrue(script.contains("function qlQueryAllDeep("))
        assertTrue(script.contains("isAccessBlocked"))
    }

    @Test
    fun accessBlockDetection_distinguishesWaf1020FromInteractiveCaptchaWithoutBypass() {
        val err1020 = BrowserSessionController.detectAccessBlock(
            url = "https://novel.example.org/ru",
            title = "Код ошибки 1020 - Access Denied",
            httpStatus = 403
        )
        assertNotNull(err1020)
        assertEquals(BrowserErrorKind.ACCESS_BLOCKED, err1020?.kind)
        assertTrue(err1020?.message?.contains("Cloudflare") == true)

        val ddos = BrowserSessionController.classifyHttpError(403, "https://site.example.org/", "DDoS-Guard")
        assertNotNull(ddos)
        assertEquals(BrowserErrorKind.ACCESS_BLOCKED, ddos?.kind)

        assertNull(BrowserSessionController.detectAccessBlock("https://m.webnovel.com/", "Выполнение проверки безопасности", 403))
        assertTrue(BrowserSessionController.detectChallengePage("https://m.webnovel.com/", "Выполнение проверки безопасности", 403))
        assertFalse(BrowserSessionController.detectChallengePage("https://novel.example.org/ru", "Код ошибки 1020 - Access Denied", 403))
    }
}
