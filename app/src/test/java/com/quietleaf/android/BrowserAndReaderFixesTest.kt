package com.quietleaf.android

import com.quietleaf.android.engine.BrowserPageState
import com.quietleaf.android.engine.PageAnalysisSignals
import com.quietleaf.android.engine.PageContentClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAndReaderFixesTest {

    @Test
    fun blocksTelegramAndExternalAppLinks() {
        val blocked = listOf(
            "tg://resolve?domain=somechannel",
            "https://t.me/s/mychannel",
            "https://t.me/joinchat/abcdef",
            "https://telegram.me/quietleaf_channel",
            "https://telegram.dog/somebot",
            "https://telegram.org/dl?tme=123",
            "intent://scan/#Intent;scheme=zxing;end",
            "https://wa.me/1234567890",
            "https://api.whatsapp.com/send?phone=123",
            "https://discord.gg/abcdef",
            "https://vk.me/somegroup",
            "https://play.google.com/store/apps/details?id=org.telegram.messenger",
            "market://details?id=org.telegram.messenger",
            "mailto:test@example.com"
        )
        for (url in blocked) {
            assertTrue("Expected blocked: $url", PageContentClassifier.isBlockedExternalAppUrl(url))
        }
    }

    @Test
    fun allowsRegularNovelWebUrls() {
        val allowed = listOf(
            "https://ranobelib.me/ru/read/example/v1/c12",
            "https://www.webnovel.com/book/demo_11022733006234505/ch-1_29600000000000001",
            "https://example.org/novel/chapter-7"
        )
        for (url in allowed) {
            assertFalse("Expected allowed: $url", PageContentClassifier.isBlockedExternalAppUrl(url))
        }
    }

    @Test
    fun chapterCandidateRejectsTelegramAndCrossDomainLinks() {
        val current = "https://ranobelib.me/ru/read/series/v1/c10"
        assertTrue(
            PageContentClassifier.isSameOriginChapterCandidate(
                current,
                "https://ranobelib.me/ru/read/series/v1/c11"
            )
        )
        assertTrue(
            PageContentClassifier.isSameOriginChapterCandidate(
                current,
                "https://m.ranobelib.me/ru/read/series/v1/c9"
            )
        )
        assertFalse(
            PageContentClassifier.isSameOriginChapterCandidate(current, current)
        )
        assertFalse(
            PageContentClassifier.isSameOriginChapterCandidate(current, "https://t.me/somechannel")
        )
        assertFalse(
            PageContentClassifier.isSameOriginChapterCandidate(current, "https://other-site.com/v1/c11")
        )
        assertFalse(
            PageContentClassifier.isSameOriginChapterCandidate(current, "javascript:void(0)")
        )
    }

    @Test
    fun classifiesGoogleConsentAndSearchAsNormalWebAndRejectsNovelExtraction() {
        val consent = PageAnalysisSignals(
            url = "https://consent.google.com/m?continue=https://www.google.com/",
            title = "Прежде чем перейти к Google",
            paragraphCount = 8,
            textCharCount = 1800,
            avgParagraphLen = 225
        )
        assertEquals(BrowserPageState.NORMAL_WEB, PageContentClassifier.classify(consent))

        val home = PageAnalysisSignals(
            url = "https://www.google.com/",
            title = "Google",
            paragraphCount = 2,
            textCharCount = 300,
            avgParagraphLen = 150
        )
        assertEquals(BrowserPageState.NORMAL_WEB, PageContentClassifier.classify(home))

        assertFalse(
            PageContentClassifier.isValidNovelExtraction(
                "https://www.google.com/",
                listOf("Прежде чем перейти к Google", "Мы используем файлы cookie для улучшения работы сервисов и показа рекламы.")
            )
        )
        assertFalse(
            PageContentClassifier.isValidNovelExtraction(
                "https://example.org/footer",
                listOf("Copyright 2026")
            )
        )
    }

    @Test
    fun classifiesNovelChaptersWithoutConflictAndNeverByUrlAlone() {
        val novelCatalogOnly = PageAnalysisSignals(
            url = "https://ranobelib.me/",
            title = "RanobeLib",
            paragraphCount = 1,
            textCharCount = 140
        )
        assertEquals(BrowserPageState.NORMAL_WEB, PageContentClassifier.classify(novelCatalogOnly))

        val novelChapter = PageAnalysisSignals(
            url = "https://ranobelib.me/ru/read/title/v1/c5",
            title = "Глава 5",
            paragraphCount = 24,
            textCharCount = 5200,
            avgParagraphLen = 216,
            hasNovelContainer = true
        )
        val states = listOf(novelChapter, novelCatalogOnly).map { PageContentClassifier.classify(it) }
        assertEquals(
            listOf(
                BrowserPageState.NOVEL_CHAPTER,
                BrowserPageState.NORMAL_WEB
            ),
            states
        )
    }

    @Test
    fun classifiesEmptyPageAsUnknown() {
        assertEquals(
            BrowserPageState.UNKNOWN,
            PageContentClassifier.classify(PageAnalysisSignals(url = ""))
        )
        assertEquals(
            BrowserPageState.UNKNOWN,
            PageContentClassifier.classify(PageAnalysisSignals(url = "https://example.org/blank"))
        )
    }

    @Test
    fun validNovelExtractionAcceptsRealChapterText() {
        val p1 = "А".repeat(160)
        val p2 = "Б".repeat(140)
        assertTrue(
            PageContentClassifier.isValidNovelExtraction(
                "https://example.org/novel/chapter-1",
                listOf(p1, p2)
            )
        )
    }
}
