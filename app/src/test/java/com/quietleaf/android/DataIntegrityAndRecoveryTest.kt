package com.quietleaf.android

import com.quietleaf.android.data.SettingsStore
import com.quietleaf.android.engine.clearCacheFiles
import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.model.ApiProfileManager
import com.quietleaf.android.model.ApiProfileManager.RawProviderSlot
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.NovelChapterSession
import com.quietleaf.android.model.NovelParagraph
import com.quietleaf.android.model.SavedReadingRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Data integrity, crash recovery, cache coherency, migration idempotency,
 * network fault tolerance, and lifecycle regression tests (v4.9.5).
 * Exercises real production helpers directly against temporary directories.
 */
class DataIntegrityAndRecoveryTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun changingLanguageClearsPartialAndCompleteTranslations() {
        for (lastLine in listOf(null, "Конец")) {
            val chapter = NovelChapterSession(
                title = "Chapter",
                sourceUrl = "https://example.org/chapter",
                siteHost = "example.org",
                translatedTitle = "Глава",
                translationLanguage = "Русский",
                paragraphs = listOf(
                    NovelParagraph(0, "Start", "Начало"),
                    NovelParagraph(1, "End", lastLine)
                )
            )
            assertEquals(chapter, chapter.forTranslationLanguage("Русский"))
            val changed = chapter.forTranslationLanguage("English")
            assertEquals("English", changed.translationLanguage)
            assertNull(changed.translatedTitle)
            assertTrue(changed.paragraphs.all { it.translated == null })
            assertEquals(listOf("Start", "End"), changed.paragraphs.map { it.original })
        }
    }

    @Test
    fun cleanupCountsDeletedFilesAndCanBeRepeated() {
        val dir = tempFolder.newFolder("panels")
        File(dir, "page").writeBytes(ByteArray(17))
        val report = clearCacheFiles(listOf(dir))
        assertTrue(report.complete)
        assertEquals(1, report.removedFiles)
        assertEquals(17L, report.freedBytes)
        assertEquals(0L, report.remainingBytes)
        assertEquals(0, clearCacheFiles(listOf(dir)).removedFiles)
    }

    @Test
    fun cleanupReportsUnreadableDirectoryEvenWithZeroKnownBytes() {
        val invalidDir = tempFolder.newFile("invalid-cache")
        val report = clearCacheFiles(listOf(invalidDir))
        assertFalse(report.complete)
        assertTrue(invalidDir.exists())
    }

    @Test
    fun novelCache_isolatesByTargetLanguageRecoversFromCorruptionAndKeepsLegacyNameStable() {
        val dir = tempFolder.newFolder("ql_translations")
        val url = "https://novel.example.org/book/ch-42"

        val ruName = LlmApiClient.novelCacheFileName(url, "Русский")
        val enName = LlmApiClient.novelCacheFileName(url, "English")
        assertNotEquals(ruName, enName)
        assertEquals(ruName, LlmApiClient.novelCacheFileName("$url/", "русский"))

        val legacyName = LlmApiClient.legacyNovelCacheFileName(url)
        assertTrue(legacyName.startsWith("novel_") && legacyName.endsWith(".json"))

        val ruFile = File(dir, ruName)
        assertTrue(
            LlmApiClient.saveNovelCacheAtomically(
                ruFile, url, "Русский", "Глава 42", mapOf(1 to "Первый", 2 to "Второй")
            )
        )
        val loaded = LlmApiClient.loadNovelCacheFromFile(ruFile)
        assertNotNull(loaded)
        assertEquals("Глава 42", loaded?.translatedTitle)
        assertEquals(mapOf(1 to "Первый", 2 to "Второй"), loaded?.paragraphs)

        // Corrupt the file and verify safe cleanup without exception
        ruFile.writeText("{{{broken", Charsets.UTF_8)
        assertNull(LlmApiClient.loadNovelCacheFromFile(ruFile))
        assertFalse(ruFile.exists())
    }

    @Test
    fun apiMigration_isIdempotentAndPreservesAllProvidersAcrossUpgrades() {
        val legacyStored = mapOf(
            ApiProvider.CUSTOM to RawProviderSlot(
                baseUrl = "https://my-ollama.example.org/v1/chat/completions",
                apiKey = "placeholder_custom_token",
                model = "qwen2.5:14b"
            ),
            ApiProvider.DEEPSEEK to RawProviderSlot(
                baseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
                apiKey = "placeholder_ds_token",
                model = "deepseek-reasoner"
            )
        )
        val firstPass = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.OPENROUTER,
            stored = legacyStored,
            legacyMigrated = false,
            legacyUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
            legacyKey = "placeholder_or_legacy",
            legacyModel = "google/gemini-2.5-flash"
        )
        val secondPass = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.DEEPSEEK,
            stored = firstPass.mapValues { (_, p) -> RawProviderSlot(p.baseUrl, p.apiKey, p.model) },
            legacyMigrated = true,
            legacyUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
            legacyKey = "placeholder_stale_legacy",
            legacyModel = "google/gemini-2.5-flash"
        )
        assertEquals(firstPass, secondPass)
        assertEquals("https://my-ollama.example.org/v1/chat/completions", secondPass[ApiProvider.CUSTOM]?.baseUrl)
        assertEquals("placeholder_ds_token", secondPass[ApiProvider.DEEPSEEK]?.apiKey)
        assertEquals("placeholder_or_legacy", secondPass[ApiProvider.OPENROUTER]?.apiKey)
    }

    @Test
    fun networkFaultTolerance_retryPolicyIsBoundedAndResumeContextPreventsDoubleBilling() {
        // Retry ONLY transient statuses on attempt 0
        assertTrue(LlmApiClient.shouldRetryHttpStatus(408, 0))
        assertTrue(LlmApiClient.shouldRetryHttpStatus(429, 0))
        assertTrue(LlmApiClient.shouldRetryHttpStatus(502, 0))
        assertTrue(LlmApiClient.shouldRetryHttpStatus(503, 0))

        // NEVER retry indefinitely or on permanent 4xx / 500
        assertFalse(LlmApiClient.shouldRetryHttpStatus(429, 1))
        assertFalse(LlmApiClient.shouldRetryHttpStatus(503, 1))
        assertFalse(LlmApiClient.shouldRetryHttpStatus(400, 0))
        assertFalse(LlmApiClient.shouldRetryHttpStatus(401, 0))
        assertFalse(LlmApiClient.shouldRetryHttpStatus(403, 0))
        assertFalse(LlmApiClient.shouldRetryHttpStatus(404, 0))
        assertFalse(LlmApiClient.shouldRetryHttpStatus(500, 0))

        val paragraphs = listOf(
            NovelParagraph(1, "Orig 1", "Перевод 1"),
            NovelParagraph(2, "Orig 2", "Перевод 2"),
            NovelParagraph(3, "Orig 3", "Перевод 3"),
            NovelParagraph(4, "Orig 4", null),
            NovelParagraph(5, "Orig 5", null)
        )
        assertEquals("Перевод 2\nПеревод 3", LlmApiClient.buildResumeContextSnippet(paragraphs, firstPendingIndex = 4))
        assertEquals("", LlmApiClient.buildResumeContextSnippet(paragraphs, firstPendingIndex = 1))
    }

    @Test
    fun lifecycleAndSettings_malformedEntriesSkippedAndBrowserNeverAutoOpensLastChapter() {
        // Malformed saved ref lines must return null safely
        assertNull(SettingsStore.parseSavedRef("corrupted_no_tabs"))
        assertNull(SettingsStore.parseSavedRef("\tTitle\tNOVEL\t5"))

        val ref = SavedReadingRef("https://novel.example.org/ch-9", "Глава 9", LibraryKind.NOVEL, scrollIndex = 12)
        val decodedRef = SettingsStore.parseSavedRef(SettingsStore.encodeSavedRef(ref))
        assertNotNull(decodedRef)
        assertEquals(ref.url, decodedRef?.url)
        assertEquals(12, decodedRef?.scrollIndex)

        // History deduplication strips tracking params and keeps latest title
        val existing = listOf(
            ChatSession("w1", "Old", "https://site.example.org/ch-1/?utm_source=tg", "web", 10L)
        )
        val updated = SettingsStore.deduplicateChats(
            existing,
            ChatSession("w2", "New", "https://site.example.org/ch-1#top", "web", 20L)
        )
        assertEquals(1, updated.size)
        assertEquals("New", updated.first().title)

        // Closing reader & explicitly opening Browser start page must NOT auto-open last chapter
        var nav = NavigationStateMachine.NavState()
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ref)
        nav = NavigationStateMachine.closeNovelReader(nav)
        nav = NavigationStateMachine.openBrowserStartPage(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(NavigationStateMachine.DEFAULT_BROWSER_HOME_URL, nav.browserUrl)
        assertNull(nav.autoExtractKind)
    }
}
