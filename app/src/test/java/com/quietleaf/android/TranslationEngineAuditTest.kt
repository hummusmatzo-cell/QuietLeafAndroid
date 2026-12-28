package com.quietleaf.android

import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.model.NovelParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationEngineAuditTest {

    @Test
    fun parseAndMergeBatch_acceptsAllBracketVariantsPreservesCyrillicAndEmDashes() {
        val batch = listOf(
            NovelParagraph(index = 1, original = "— Stop right there!"),
            NovelParagraph(index = 2, original = "She looked back quietly."),
            NovelParagraph(index = 3, original = "Nothing else remained.")
        )
        val raw = """
            **[TITLE]** Ночная тень
            [1] — Стой прямо там!
            **[2]** Она тихо оглянулась.
            【3】 Больше ничего не осталось.
        """.trimIndent()

        val res = LlmApiClient.parseAndMergeBatch(raw, batch, allowTitle = true)
        assertEquals("Ночная тень", res.translatedTitle)
        assertEquals(3, res.accepted.size)
        assertEquals("— Стой прямо там!", res.accepted[1])
        assertEquals("Она тихо оглянулась.", res.accepted[2])
        assertEquals("Больше ничего не осталось.", res.accepted[3])
        assertTrue(res.missingIndices.isEmpty())
        assertEquals(0, res.duplicateCount)
        assertEquals(0, res.droppedForeignCount)
        assertEquals("— Stop right there!", batch[0].original)
    }

    @Test
    fun parseAndMergeBatch_rejectsForeignIndicesDeduplicatesAndReportsMissing() {
        val batch = listOf(
            NovelParagraph(index = 10, original = "First line"),
            NovelParagraph(index = 11, original = "Second line"),
            NovelParagraph(index = 12, original = "Third line")
        )
        val raw = """
            [TITLE] Forbidden title
            [10] Первая строка
            [10] Дубликат первой строки
            [99] Посторонний абзац
            [12] Третья строка
        """.trimIndent()

        val res = LlmApiClient.parseAndMergeBatch(raw, batch, allowTitle = false)
        assertEquals(null, res.translatedTitle)
        assertEquals(mapOf(10 to "Первая строка", 12 to "Третья строка"), res.accepted)
        assertEquals(listOf(11), res.missingIndices)
        assertEquals(1, res.duplicateCount)
        assertEquals(2, res.droppedForeignCount)
    }

    @Test
    fun parseAndMergeBatch_supportsNumberedDotParenAndUnnumberedFallbacks() {
        val batch = listOf(
            NovelParagraph(index = 1, original = "One"),
            NovelParagraph(index = 2, original = "Two"),
            NovelParagraph(index = 3, original = "Three")
        )

        val dotRaw = """
            1. Один
            2) Два
            3. Три
        """.trimIndent()
        val dotRes = LlmApiClient.parseAndMergeBatch(dotRaw, batch, allowTitle = false)
        assertEquals(mapOf(1 to "Один", 2 to "Два", 3 to "Три"), dotRes.accepted)
        assertTrue(dotRes.missingIndices.isEmpty())

        val plainRaw = """
            Глава первая
            Один
            Два
            Три
        """.trimIndent()
        val plainRes = LlmApiClient.parseAndMergeBatch(plainRaw, batch, allowTitle = true)
        assertEquals("Глава первая", plainRes.translatedTitle)
        assertEquals(mapOf(1 to "Один", 2 to "Два", 3 to "Три"), plainRes.accepted)
        assertTrue(plainRes.missingIndices.isEmpty())

        val mismatchedRaw = "Один\nДва"
        val mismatchedRes = LlmApiClient.parseAndMergeBatch(mismatchedRaw, batch, allowTitle = false)
        assertTrue(mismatchedRes.accepted.isEmpty())
        assertEquals(listOf(1, 2, 3), mismatchedRes.missingIndices)
    }

    @Test
    fun buildNovelBatches_preservesEveryParagraphAndOrderOnLongChapter() {
        val paragraphs = (1..150).map { i ->
            NovelParagraph(
                index = i,
                original = "Paragraph $i — " + "dialog content ".repeat(14)
            )
        }
        val batches = LlmApiClient.buildNovelBatches(paragraphs, maxChars = 2600, maxItems = 18)
        assertTrue(batches.size > 8)
        assertTrue(batches.all { it.size <= 18 })
        val flattened = batches.flatten()
        assertEquals(paragraphs.size, flattened.size)
        assertEquals(paragraphs.map { it.index }, flattened.map { it.index })
        assertEquals(paragraphs.map { it.original }, flattened.map { it.original })
    }
}
