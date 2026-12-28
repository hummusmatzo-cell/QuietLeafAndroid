package com.quietleaf.android

import com.quietleaf.android.security.SecurityGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityGuardTest {

    @Test
    fun validateApiEndpoint_allowsHttpsRemote() {
        assertNull(SecurityGuard.validateApiEndpoint("https://api.openai.com/v1/chat/completions", hasApiKey = true))
        assertNull(SecurityGuard.validateApiEndpoint("https://openrouter.ai/api/v1/chat/completions", hasApiKey = true))
    }

    @Test
    fun validateApiEndpoint_blocksHttpRemoteWithOrWithoutKey() {
        assertNotNull(SecurityGuard.validateApiEndpoint("http://api.openai.com/v1/chat/completions", hasApiKey = true))
        assertNotNull(SecurityGuard.validateApiEndpoint("http://example.com/v1/chat/completions", hasApiKey = false))
    }

    @Test
    fun validateApiEndpoint_localHttpRequiresExplicitOptIn() {
        assertNotNull(
            SecurityGuard.validateApiEndpoint(
                "http://127.0.0.1:11434/v1/chat/completions",
                hasApiKey = false,
                allowInsecureLocalHttp = false
            )
        )
        assertNull(
            SecurityGuard.validateApiEndpoint(
                "http://127.0.0.1:11434/v1/chat/completions",
                hasApiKey = false,
                allowInsecureLocalHttp = true
            )
        )
        assertNull(
            SecurityGuard.validateApiEndpoint(
                "http://192.168.1.42:11434/v1/chat/completions",
                hasApiKey = true,
                allowInsecureLocalHttp = true
            )
        )
    }

    @Test
    fun validateApiEndpoint_rejectsCrlfAndInvalidSchemes() {
        assertNotNull(SecurityGuard.validateApiEndpoint("https://api.openai.com/\r\nX-Injected: 1", hasApiKey = true))
        assertNotNull(SecurityGuard.validateApiEndpoint("https://api.openai.com/\u0000foo", hasApiKey = true))
        assertNotNull(SecurityGuard.validateApiEndpoint("file:///etc/passwd", hasApiKey = false))
        assertNotNull(SecurityGuard.validateApiEndpoint("javascript:alert(1)", hasApiKey = false))
    }

    @Test
    fun isSafeWebUrl_blocksDangerousSchemes() {
        assertTrue(SecurityGuard.isSafeWebUrl("https://example.com/chapter-1"))
        assertTrue(SecurityGuard.isSafeWebUrl("http://localhost:8080/page"))
        assertFalse(SecurityGuard.isSafeWebUrl("file:///data/data/com.quietleaf.android/files/secret"))
        assertFalse(SecurityGuard.isSafeWebUrl("content://media/external/images/1"))
        assertFalse(SecurityGuard.isSafeWebUrl("javascript:alert(1)"))
        assertFalse(SecurityGuard.isSafeWebUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(SecurityGuard.isSafeWebUrl("data:text/html,<script>alert(1)</script>"))
        assertFalse(SecurityGuard.isSafeWebUrl("https://"))
    }

    @Test
    fun normalizeBrowserInput_handlesQueriesUrlsAndDangerousSchemes() {
        assertEquals("https://www.google.com", SecurityGuard.normalizeBrowserInput(""))
        assertEquals("https://www.google.com", SecurityGuard.normalizeBrowserInput("javascript:alert(1)"))
        assertEquals("https://www.google.com", SecurityGuard.normalizeBrowserInput("file:///etc/hosts"))
        assertEquals("https://example.org", SecurityGuard.normalizeBrowserInput("example.org"))
        assertTrue(SecurityGuard.normalizeBrowserInput("manga chapter 1").startsWith("https://www.google.com/search?q="))
    }

    @Test
    fun isSameOrSubdomain_scopesCookiesProperly() {
        assertTrue(SecurityGuard.isSameOrSubdomain("cdn.example.com", "example.com"))
        assertTrue(SecurityGuard.isSameOrSubdomain("example.com", "www.example.com"))
        assertFalse(SecurityGuard.isSameOrSubdomain("evil-example.com", "example.com"))
        assertFalse(SecurityGuard.isSameOrSubdomain("tracker.net", "example.com"))
    }

    @Test
    fun sanitizeErrorMessage_redactsSecretsAndTokens() {
        val fakeSk = "sk-" + "a".repeat(20)
        val fakeGoogle = "AIza" + "B".repeat(24)
        val fakeCustom = "custom_secret_val_99"
        val raw = "Failed with Bearer token_val_12345 and $fakeSk and $fakeGoogle x-api-key: $fakeCustom"
        val clean = SecurityGuard.sanitizeErrorMessage(raw, fakeCustom)
        assertFalse(clean.contains("token_val_12345"))
        assertFalse(clean.contains(fakeSk))
        assertFalse(clean.contains(fakeGoogle))
        assertFalse(clean.contains(fakeCustom))
        assertTrue(clean.contains("[REDACTED]"))
    }

    @Test
    fun fuzzMalformedUrls_neverThrows() {
        val samples = listOf(
            "", " ", "://bad", "http://[::1]:11434", "https://example.com/" + "a".repeat(2000),
            "javascript:void(0)", "file://\u0000", "http://user:pass@evil.com\r\nHost: good.com",
            "новелла тест", "https://172.16.0.1/api", "https://172.32.0.1/api"
        )
        for (s in samples) {
            SecurityGuard.isSafeWebUrl(s)
            SecurityGuard.normalizeBrowserInput(s)
            SecurityGuard.validateApiEndpoint(s, hasApiKey = true, allowInsecureLocalHttp = false)
        }
    }
}
