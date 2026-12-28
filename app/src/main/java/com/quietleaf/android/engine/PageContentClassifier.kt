package com.quietleaf.android.engine

import com.quietleaf.android.security.SecurityGuard
import java.net.URI

enum class BrowserPageState {
    LOADING,
    NORMAL_WEB,
    NOVEL_CHAPTER,
    UNKNOWN,
    ERROR
}

data class PageAnalysisSignals(
    val url: String,
    val title: String = "",
    val paragraphCount: Int = 0,
    val textCharCount: Int = 0,
    val avgParagraphLen: Int = 0,
    val hasNovelContainer: Boolean = false,
    val isSearchOrConsentPage: Boolean = false
)

/**
 * Pure-JVM content classifier and external app-link blocker.
 * Decides whether a browser page is a novel chapter or a regular webpage
 * without relying on URL alone.
 */
object PageContentClassifier {
    private val blockedSchemes = listOf(
        "tg:", "intent:", "market:", "whatsapp:", "viber:",
        "discord:", "vk:", "mailto:", "tel:", "sms:"
    )

    private val blockedExactHosts = setOf(
        "t.me", "telegram.me", "telegram.dog",
        "wa.me", "api.whatsapp.com", "chat.whatsapp.com",
        "discord.gg", "vk.me", "apps.apple.com"
    )

    private val novelUrlHintRegex = Regex(
        """(novel|ranobe|ranobelib|rulate|ficbook|syosetu|kakuyomu|munpia|ridibooks|wuxia|lightnovel|webnovel|litnet|author\.today|samlib|tl\.rulate|readnovelfull|novelbin|book)""",
        RegexOption.IGNORE_CASE
    )

    private val chapterUrlHintRegex = Regex(
        """(chapter|glava|episode|ep[-_/]?\d|ch[-_/]?\d|/c\d+|/v\d+/c\d+|/read/|no=\d+|part[-_/]?\d|tom[-_/]?\d)""",
        RegexOption.IGNORE_CASE
    )

    private val googleHostRegex = Regex("""^(www\.)?google\.[a-z.]+$""")
    private val consentGoogleHostRegex = Regex("""^(consent|accounts)\.google\.[a-z.]+$""")
    private val yandexHostRegex = Regex("""^(www\.)?(yandex\.[a-z.]+|ya\.ru)$""")

    /**
     * Blocks external messenger/app schemes and web hosts that Android App Links
     * hijack into third-party apps (such as Telegram, WhatsApp, Discord, Play Store).
     */
    fun isBlockedExternalAppUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        if (blockedSchemes.any { lower.startsWith(it) }) return true

        val scheme = SecurityGuard.extractScheme(trimmed)
        if (scheme != "http" && scheme != "https") return false

        val host = SecurityGuard.extractHost(trimmed).lowercase().removePrefix("www.")
        val path = SecurityGuard.extractPath(trimmed).lowercase()
        if (host.isEmpty()) return false

        if (host in blockedExactHosts) return true
        if (host == "telegram.org" && (path.startsWith("/dl") || path.startsWith("/share") || path.contains("joinchat"))) {
            return true
        }
        if (host == "play.google.com" && path.startsWith("/store")) return true
        if (blockedExactHosts.any { host.endsWith(".$it") }) return true
        return false
    }

    /**
     * Detects search engine home/results pages, consent walls, login pages, and captchas.
     */
    fun isSearchOrConsentUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val host = SecurityGuard.extractHost(trimmed).lowercase()
        val path = SecurityGuard.extractPath(trimmed).lowercase()
        if (host.isEmpty()) return false

        if (consentGoogleHostRegex.matches(host)) return true
        if (googleHostRegex.matches(host)) {
            if (path.isEmpty() || path == "/" || path.startsWith("/search") || path.startsWith("/sorry") || path.startsWith("/consent")) {
                return true
            }
        }
        if (yandexHostRegex.matches(host)) {
            if (path.isEmpty() || path == "/" || path.startsWith("/search") || path.startsWith("/showcaptcha")) {
                return true
            }
        }
        if (host.endsWith("bing.com") && (path.isEmpty() || path == "/" || path.startsWith("/search"))) return true
        if (host.endsWith("duckduckgo.com") && (path.isEmpty() || path == "/" || path.contains("search"))) return true
        return false
    }

    /**
     * Classifies the currently loaded browser page into a mutually exclusive state
     * using combined DOM structure, text/image metrics, and URL hints.
     */
    fun classify(signals: PageAnalysisSignals): BrowserPageState {
        if (signals.url.isBlank()) return BrowserPageState.UNKNOWN
        if (isBlockedExternalAppUrl(signals.url)) return BrowserPageState.NORMAL_WEB
        if (signals.isSearchOrConsentPage || isSearchOrConsentUrl(signals.url)) {
            return BrowserPageState.NORMAL_WEB
        }

        val urlLower = signals.url.lowercase()
        val hasNovelUrlHint = novelUrlHintRegex.containsMatchIn(urlLower)
        val hasChapterUrlHint = chapterUrlHintRegex.containsMatchIn(urlLower)

        var novelScore = 0
        if (signals.textCharCount >= 600 && signals.paragraphCount >= 3 && signals.avgParagraphLen >= 40) novelScore += 45
        if (signals.textCharCount >= 1400 && signals.paragraphCount >= 5) novelScore += 30
        if (signals.textCharCount >= 3000 && signals.paragraphCount >= 10) novelScore += 20
        if (signals.hasNovelContainer && signals.textCharCount >= 400 && signals.paragraphCount >= 2) novelScore += 30
        if (hasNovelUrlHint && signals.textCharCount >= 400 && signals.paragraphCount >= 2) novelScore += 20
        if (hasChapterUrlHint && signals.textCharCount >= 500 && signals.paragraphCount >= 3) novelScore += 10

        val novelEligible = novelScore >= 55 &&
            signals.textCharCount >= 450 &&
            signals.paragraphCount >= 3

        return when {
            novelEligible -> BrowserPageState.NOVEL_CHAPTER
            signals.textCharCount > 0 || signals.title.isNotBlank() -> BrowserPageState.NORMAL_WEB
            else -> BrowserPageState.UNKNOWN
        }
    }

    /**
     * Prevents dumping cookie-consent walls, search pages, or footer lines into Novel Reader.
     */
    fun isValidNovelExtraction(url: String, paragraphs: List<String>): Boolean {
        if (url.isNotBlank() && (isSearchOrConsentUrl(url) || isBlockedExternalAppUrl(url))) {
            return false
        }
        if (paragraphs.isEmpty()) return false
        var textCount = 0
        var totalChars = 0
        var imageCount = 0
        for (raw in paragraphs) {
            val t = raw.trim()
            if (t.startsWith("[[QL_IMG]]")) {
                imageCount++
            } else if (t.isNotEmpty()) {
                textCount++
                totalChars += t.length
            }
        }
        return (textCount >= 2 && totalChars >= 220) ||
            (textCount == 1 && totalChars >= 450) ||
            imageCount >= 2 ||
            (imageCount >= 1 && totalChars >= 80)
    }

    /**
     * Checks whether two hosts belong to the same site, treating `www.`, `m.`,
     * and Grouple-style single-label mirror prefixes (e.g., `1.mintmanga.com`, `a.mintmanga.com`)
     * as equivalent while still rejecting unrelated domains like `evil-mintmanga.com`.
     */
    fun isSameSiteHost(hostA: String, hostB: String): Boolean {
        fun normalize(h: String): String {
            var cur = h.trim().lowercase().trimEnd('.')
                .removePrefix("www.")
                .removePrefix("m.")
            val parts = cur.split('.')
            if (parts.size >= 3 && parts[0].matches(Regex("""^(\d{1,2}|[a-z])$"""))) {
                cur = parts.drop(1).joinToString(".")
            }
            return cur
        }
        val a = normalize(hostA)
        val b = normalize(hostB)
        if (a.isEmpty() || b.isEmpty()) return false
        return SecurityGuard.isSameOrSubdomain(a, b)
    }

    /**
     * Extracts a safe HTTP/HTTPS `S.browser_fallback_url` from an Android `intent://` URI
     * (commonly emitted by Google Search `/goto` redirects) while continuing to block
     * external messenger/store URLs (Telegram, WhatsApp, Discord, Play Store).
     */
    fun extractSafeIntentFallbackUrl(intentUrl: String): String? {
        val trimmed = intentUrl.trim()
        if (!trimmed.startsWith("intent:", ignoreCase = true)) return null
        val match = Regex("""S\.browser_fallback_url=([^;]+)""", RegexOption.IGNORE_CASE).find(trimmed)
            ?: return null
        val rawVal = match.groupValues[1]
        val decoded = runCatching { java.net.URLDecoder.decode(rawVal, "UTF-8") }.getOrNull()?.trim()
            ?: return null
        if (!SecurityGuard.isSafeWebUrl(decoded)) return null
        if (isBlockedExternalAppUrl(decoded)) return null
        return decoded
    }

    /**
     * Accepts only safe, same-site, non-messenger URLs as prev/next chapter links.
     */
    fun isSameOriginChapterCandidate(currentUrl: String, candidateUrl: String): Boolean {
        val cur = currentUrl.trim()
        val cand = candidateUrl.trim()
        if (cand.isEmpty() || cand == cur) return false
        if (!SecurityGuard.isSafeWebUrl(cand)) return false
        if (isBlockedExternalAppUrl(cand)) return false
        val curHost = SecurityGuard.extractHost(cur)
        val candHost = SecurityGuard.extractHost(cand)
        if (curHost.isBlank() || candHost.isBlank()) return false
        return isSameSiteHost(candHost, curHost)
    }
}
