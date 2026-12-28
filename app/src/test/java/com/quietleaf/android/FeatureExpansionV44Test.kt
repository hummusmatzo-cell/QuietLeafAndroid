package com.quietleaf.android

import com.quietleaf.android.engine.ChapterExporter
import com.quietleaf.android.engine.ExportContentMode
import com.quietleaf.android.model.ApiProfile
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.GlossaryCategory
import com.quietleaf.android.model.GlossaryCodec
import com.quietleaf.android.model.GlossaryEntry
import com.quietleaf.android.model.NovelChapterSession
import com.quietleaf.android.model.NovelParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureExpansionV44Test {

    @Test
    fun glossaryCodec_parsesLegacyAndCategorizedLines() {
        val raw = """
            [Имя] 성진우 = Сон Джинву
            [Место] Seoul = Сеул
            Hunter = Охотник
            bad line without equals
        """.trimIndent()
        val parsed = GlossaryCodec.parse(raw)
        assertEquals(3, parsed.size)
        assertEquals(GlossaryCategory.CHARACTER, parsed[0].category)
        assertEquals("Сон Джинву", parsed[0].target)
        assertEquals(GlossaryCategory.PLACE, parsed[1].category)
        assertEquals(GlossaryCategory.TERM, parsed[2].category)
        assertEquals("Охотник", parsed[2].target)
    }

    @Test
    fun glossaryCodec_upsertAndRemoveKeepConsistency() {
        var raw = GlossaryCodec.upsert("", GlossaryEntry("Sora", "Сора", GlossaryCategory.CHARACTER))
        raw = GlossaryCodec.upsert(raw, GlossaryEntry("Guild", "Гильдия", GlossaryCategory.TERM))
        // Case-insensitive update of existing entry
        raw = GlossaryCodec.upsert(raw, GlossaryEntry("sora", "Сора-тян", GlossaryCategory.CHARACTER))
        val list = GlossaryCodec.parse(raw)
        assertEquals(2, list.size)
        assertEquals("Сора-тян", list.first { it.source.equals("sora", ignoreCase = true) }.target)

        val afterRemove = GlossaryCodec.remove(raw, "Guild")
        assertEquals(1, GlossaryCodec.parse(afterRemove).size)
    }

    @Test
    fun chapterExporter_buildsValidTxtAndEpubWithXmlEscaping() {
        val chapter = NovelChapterSession(
            title = "Ch 1: <Begin & \"Test\">",
            translatedTitle = "Глава 1: <Начало & 'Тест'>",
            sourceUrl = "https://example.org/ch-1",
            siteHost = "example.org",
            paragraphs = listOf(
                NovelParagraph(1, "Hello <world> & friends.", "Привет, <мир> & друзья."),
                NovelParagraph(2, "Second line.", "Вторая строка.")
            )
        )

        val txtTrans = ChapterExporter.buildTxt(chapter, ExportContentMode.TRANSLATED).toString(Charsets.UTF_8)
        assertTrue(txtTrans.contains("Глава 1: <Начало & 'Тест'>"))
        assertTrue(txtTrans.contains("Привет, <мир> & друзья."))

        val txtBilingual = ChapterExporter.buildTxt(chapter, ExportContentMode.BILINGUAL).toString(Charsets.UTF_8)
        assertTrue(txtBilingual.contains("Hello <world> & friends."))
        assertTrue(txtBilingual.contains("Привет, <мир> & друзья."))

        val epubBytes = ChapterExporter.buildEpub(chapter, ExportContentMode.BILINGUAL)
        assertTrue(ChapterExporter.validateEpubBytes(epubBytes))
        assertFalse(ChapterExporter.validateEpubBytes("not-a-zip".toByteArray()))
    }

    @Test
    fun chapterExporter_safeFileNameBlocksTraversal() {
        val safe = ChapterExporter.safeFileName("../../bad:name*?<ch>", "epub")
        assertFalse(safe.contains(".."))
        assertFalse(safe.contains("/"))
        assertFalse(safe.contains("\\"))
        assertTrue(safe.endsWith(".epub"))
    }

    @Test
    fun apiProfiles_keepProviderCredentialsIsolated() {
        val openRouter = ApiProfile(ApiProvider.OPENROUTER, apiKey = "or_key_1")
        val deepSeek = ApiProfile(ApiProvider.DEEPSEEK, apiKey = "ds_key_2")
        val map = mapOf(
            ApiProvider.OPENROUTER to openRouter,
            ApiProvider.DEEPSEEK to deepSeek
        )
        assertEquals("or_key_1", map[ApiProvider.OPENROUTER]?.apiKey)
        assertEquals("ds_key_2", map[ApiProvider.DEEPSEEK]?.apiKey)
        assertNotEquals(map[ApiProvider.OPENROUTER]?.baseUrl, map[ApiProvider.DEEPSEEK]?.baseUrl)
    }
}
