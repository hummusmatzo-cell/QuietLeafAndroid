package com.quietleaf.android

import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.engine.chapter.WebExtractionScripts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterAndGeometryRegressionTest {
    @Test
    fun ranobeLibNovelTextWithLoadingWordsIsValidAndNotBlocked() {
        val url = "https://ranobelib.me/ru/read/12345/v1/c1"
        val paragraphs = listOf(
            "Загрузка системы завершена на 100%. Перед глазами героя вспыхнуло синее окно статуса.",
            "Loading... Надпись медленно растворилась, и он наконец сумел разобрать древние письмена на стене.",
            "«Подождите, это же просто текст внутри главы», — подумал он и шагнул вперёд через каменную арку."
        )
        assertTrue(PageContentClassifier.isValidNovelExtraction(url, paragraphs))
        val js = WebExtractionScripts.EXTRACT_NOVEL_JS
        assertTrue("Expected RanobeLib .node-doc selector", js.contains(".node-doc"))
        assertTrue("Expected progressbar skip", js.contains("[role=\"progressbar\"]"))
        assertFalse("EXTRACT_NOVEL_JS must not scan or scroll root.scrollTop", js.contains("root.scrollTop"))
    }
}
