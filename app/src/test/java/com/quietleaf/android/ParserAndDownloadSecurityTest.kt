package com.quietleaf.android

import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.security.SecureKeyStore
import com.quietleaf.android.security.SecurityGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParserAndDownloadSecurityTest {

    @Test
    fun parseNumberedTranslation_parsesTitleAndMultilineParagraphs() {
        val raw = """
            [TITLE] Глава 1: Начало
            [1] Первый абзац.
            [2] Второй абзац
            с продолжением.
            [3] Третий абзац!
        """.trimIndent()
        val (title, map) = LlmApiClient.parseNumberedTranslation(raw)
        assertEquals("Глава 1: Начало", title)
        assertEquals(3, map.size)
        assertEquals("Первый абзац.", map[1])
        assertEquals("Второй абзац\nс продолжением.", map[2])
        assertEquals("Третий абзац!", map[3])
    }

    @Test
    fun parseNumberedTranslation_acceptsMarkdownAndColonMarkers() {
        val raw = """
            **[TITLE]** Ночная дорога
            [1]: Дождь стучал по крыше.
            **[2]** Он открыл дверь.
        """.trimIndent()
        val (title, map) = LlmApiClient.parseNumberedTranslation(raw)
        assertEquals("Ночная дорога", title)
        assertEquals("Дождь стучал по крыше.", map[1])
        assertEquals("Он открыл дверь.", map[2])
    }

    @Test
    fun buildContextSnippet_keepsLastTwoParagraphsAndCapsLength() {
        assertEquals("", LlmApiClient.buildContextSnippet(emptyList()))
        assertEquals(
            "Второй\nТретий",
            LlmApiClient.buildContextSnippet(listOf("Первый", "Второй", "Третий"), maxChars = 100)
        )
        val longSnippet = LlmApiClient.buildContextSnippet(listOf("а".repeat(300), "б".repeat(300)), maxChars = 120)
        assertTrue(longSnippet.startsWith("…"))
        assertTrue(longSnippet.length <= 121)
    }

    @Test
    fun isValidImageMagic_acceptsRealFormatsAndRejectsSpoofedHtml() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val gif = "GIF89a123456".toByteArray(Charsets.US_ASCII)
        val webp = "RIFF1234WEBP".toByteArray(Charsets.US_ASCII)
        val avif = "\u0000\u0000\u0000\u001cftypavif".toByteArray(Charsets.ISO_8859_1)
        val html = "<html><body>fake image</body></html>".toByteArray(Charsets.UTF_8)
        val empty = ByteArray(0)

        assertTrue(SecurityGuard.isValidImageMagic(jpeg))
        assertTrue(SecurityGuard.isValidImageMagic(png))
        assertTrue(SecurityGuard.isValidImageMagic(gif))
        assertTrue(SecurityGuard.isValidImageMagic(webp))
        assertTrue(SecurityGuard.isValidImageMagic(avif))
        assertFalse(SecurityGuard.isValidImageMagic(html))
        assertFalse(SecurityGuard.isValidImageMagic(empty))
        assertFalse(SecurityGuard.isValidImageMagic(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
    }

    @Test
    fun secureKeyStore_recognizesEncryptedFormats() {
        assertTrue(SecureKeyStore.isEncrypted("enc_v2:abc:def"))
        assertTrue(SecureKeyStore.isCurrentFormat("enc_v2:abc:def"))
        assertTrue(SecureKeyStore.isEncrypted("enc_v1:abc:def"))
        assertFalse(SecureKeyStore.isCurrentFormat("enc_v1:abc:def"))
        assertFalse(SecureKeyStore.isEncrypted("sk-plaintext-key"))
    }
}
