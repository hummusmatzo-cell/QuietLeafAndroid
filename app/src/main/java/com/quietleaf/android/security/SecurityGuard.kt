package com.quietleaf.android.security

import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * Pure-JVM security validation, URL normalization, image format verification,
 * and secret redaction helpers (directly unit-testable without Robolectric).
 */
object SecurityGuard {
    private val bearerRegex = Regex("""Bearer\s+\S+""", RegexOption.IGNORE_CASE)
    private val headerKeyRegex = Regex("""(x-api-key|api-key|authorization)\s*[:=]\s*\S+""", RegexOption.IGNORE_CASE)
    private val tokenRegex = Regex("""(sk-[A-Za-z0-9_-]{8,}|AIza[0-9A-Za-z_-]{16,})""")
    private val dangerousSchemeRegex = Regex("""^\s*(javascript|file|content|data|intent|blob|about):""", RegexOption.IGNORE_CASE)

    private fun hasControlChars(value: String): Boolean =
        value.any { it == '\r' || it == '\n' || it == '\u0000' }

    /**
     * Safely extracts lowercase URL scheme for both strict ASCII URIs and
     * real-world web URLs containing unescaped Cyrillic/CJK/bracket characters.
     */
    fun extractScheme(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || hasControlChars(trimmed)) return ""
        val uriScheme = runCatching { URI(trimmed).scheme?.lowercase().orEmpty() }.getOrDefault("")
        if (uriScheme.isNotEmpty()) return uriScheme
        val urlScheme = runCatching { URL(trimmed).protocol?.lowercase().orEmpty() }.getOrDefault("")
        if (urlScheme.isNotEmpty()) return urlScheme
        val colon = trimmed.indexOf(':')
        return if (colon > 0) trimmed.substring(0, colon).lowercase() else ""
    }

    /**
     * Safely extracts host for both strict ASCII URIs and real-world web URLs
     * containing unescaped Cyrillic/CJK/pipe/bracket characters in path or query.
     * Rejects control characters and whitespace inside the authority/host.
     */
    fun extractHost(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || hasControlChars(trimmed)) return ""
        val uriHost = runCatching { URI(trimmed).host.orEmpty() }.getOrDefault("")
        if (uriHost.isNotBlank()) {
            return if (uriHost.any { it.isWhitespace() || it == '\\' }) "" else uriHost
        }
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd < 0) return ""
        val afterScheme = trimmed.substring(schemeEnd + 3)
        val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (authorityEnd >= 0) afterScheme.substring(0, authorityEnd) else afterScheme
        if (authority.isBlank() || authority.any { it.isWhitespace() || it == '\\' }) return ""
        val fallbackHost = runCatching { URL(trimmed).host.orEmpty() }.getOrDefault("")
        return if (fallbackHost.isNotBlank() && fallbackHost.none { it.isWhitespace() || it == '\\' }) {
            fallbackHost
        } else {
            ""
        }
    }

    /** Safely extracts path even when query/path contains unencoded non-ASCII characters. */
    fun extractPath(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || hasControlChars(trimmed)) return ""
        val uriPath = runCatching { URI(trimmed).path }.getOrNull()
        if (uriPath != null) return uriPath
        return runCatching { URL(trimmed).path.orEmpty() }.getOrDefault("")
    }

    fun isLocalHost(host: String): Boolean {
        val h = host.trim().lowercase().removeSurrounding("[", "]")
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "10.0.2.2") return true
        if (h.startsWith("192.168.") || h.startsWith("10.")) return true
        if (h.startsWith("172.")) {
            val second = h.split('.').getOrNull(1)?.toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        return false
    }

    /** Returns an error message when the endpoint is invalid or unsafe, or null if allowed. */
    fun validateApiEndpoint(
        url: String,
        hasApiKey: Boolean,
        allowInsecureLocalHttp: Boolean = false
    ): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return "Base URL пуст"
        if (trimmed.any { it == '\r' || it == '\n' || it == '\u0000' || it.isWhitespace() }) {
            return "Base URL содержит недопустимые символы"
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return "Некорректный Base URL"
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host.orEmpty()
        if ((scheme != "http" && scheme != "https") || host.isBlank()) {
            return "Base URL должен начинаться с http:// или https://"
        }
        if (scheme == "http") {
            val local = isLocalHost(host)
            if (!local && hasApiKey) {
                return "Для передачи API-ключа требуется HTTPS (HTTP разрешён только для локального сервера)"
            }
            if (local && !allowInsecureLocalHttp) {
                return "Локальный HTTP отключён. Включите «Разрешить локальный HTTP» в настройках безопасности"
            }
            if (!local && !allowInsecureLocalHttp) {
                return "Для удалённого API требуется HTTPS"
            }
        }
        return null
    }

    /** Allows only standard web schemes inside WebView (blocks file://, content://, javascript:, intent://). */
    fun isSafeWebUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || hasControlChars(trimmed)) return false
        val scheme = extractScheme(trimmed)
        if (scheme != "http" && scheme != "https") return false
        return extractHost(trimmed).isNotBlank()
    }

    /** Normalizes user address-bar input into a safe HTTP/HTTPS URL or Google search query. */
    fun normalizeBrowserInput(raw: String): String {
        val trimmed = raw.trim().replace("\r", "").replace("\n", "")
        if (trimmed.isEmpty()) return "https://www.google.com"
        if (dangerousSchemeRegex.containsMatchIn(trimmed)) {
            return "https://www.google.com"
        }
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            if (!isSafeWebUrl(trimmed)) return "https://www.google.com"
            if (trimmed.startsWith("http://", ignoreCase = true)) {
                val host = extractHost(trimmed)
                if (host.isNotBlank() && !isLocalHost(host)) {
                    return "https://" + trimmed.substring(7)
                }
            }
            return trimmed
        }
        if (trimmed.contains(' ') || !trimmed.contains('.')) {
            return "https://www.google.com/search?q=" + URLEncoder.encode(trimmed, "UTF-8")
        }
        val candidate = "https://$trimmed"
        return if (isSafeWebUrl(candidate)) candidate else "https://www.google.com/search?q=" + URLEncoder.encode(trimmed, "UTF-8")
    }

    /** Prevents leaking session cookies to unrelated third-party image CDN hosts. */
    fun isSameOrSubdomain(targetHost: String, originHost: String): Boolean {
        val t = targetHost.trim().lowercase().trimEnd('.')
        val o = originHost.trim().lowercase().trimEnd('.')
        if (t.isEmpty() || o.isEmpty()) return false
        return t == o || t.endsWith(".$o") || o.endsWith(".$t")
    }

    /** Verifies real binary image magic bytes (JPEG, PNG, GIF, WebP, AVIF/HEIF, BMP). */
    fun isValidImageMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        // JPEG: FF D8 FF
        if ((bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) return true
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if ((bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) return true
        // GIF87a / GIF89a
        if (bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) return true
        // WebP: RIFF....WEBP
        if (bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) return true
        // AVIF / HEIF: ....ftyp
        if (bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        ) return true
        // BMP: BM
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) return true
        return false
    }

    /** Strips any leaked API keys, bearer headers, or known token prefixes from error text. */
    fun sanitizeErrorMessage(raw: String, secretKey: String): String {
        var out = raw
        val key = secretKey.trim()
        if (key.length >= 6) {
            out = out.replace(key, "[REDACTED]")
        }
        out = out.replace(bearerRegex, "Bearer [REDACTED]")
        out = out.replace(headerKeyRegex) { m -> "${m.groupValues[1]}: [REDACTED]" }
        out = out.replace(tokenRegex, "[REDACTED]")
        return out.take(240)
    }
}
