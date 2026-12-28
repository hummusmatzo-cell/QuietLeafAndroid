package com.quietleaf.android.engine.chapter

import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.security.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Strategy B — URL Pattern Analysis, in-chapter pagination guard, and
 * hardened URL existence verification (never blindly navigates to 404 URLs).
 */
object ChapterUrlResolver : ChapterNavigationStrategy {
    override val kind: NavigationStrategyKind = NavigationStrategyKind.URL_PATTERN

    private val pathChapterRegex = Regex(
        """^(.*/(?:chapter|chap|glava|episode|ep|ch|c|novel|part|tom)[-_]?/?)(\d+)((?:\.html?)?|/|$)""",
        RegexOption.IGNORE_CASE
    )
    private val volumeChapterDeriveRegex = Regex(
        """^(.*/v\d+/c)(\d+)((?:\.html?)?|/|$)""",
        RegexOption.IGNORE_CASE
    )
    private val queryChapterRegex = Regex(
        """([?&](?:chapter|chap|glava|episode|ep|ch|no)=)(\d+)(&|$)""",
        RegexOption.IGNORE_CASE
    )
    private val paginationQueryRegex = Regex("""[?&](page|p|pg)=(\d+)""", RegexOption.IGNORE_CASE)
    private val paginationPathRegex = Regex("""/(page|p)/(\d+)(/|$)""", RegexOption.IGNORE_CASE)
    private val trailingPageSegRegex = Regex("""^(.*?(?:chapter|chap|glava|episode|ep|ch|c)[-_]?\d+)/(\d+)(/|$)""", RegexOption.IGNORE_CASE)
    private val paginationTextRegex = Regex(
        """(next\s+page|prev(?:ious)?\s+page|next\s+image|page[-_]?next|next[-_]?page|page\s+\d+|стр\.?\s*\d+|страниц\p{L}*\s+\d+|следующ\p{L}*\s+страниц\p{L}*|предыдущ\p{L}*\s+страниц\p{L}*)""",
        RegexOption.IGNORE_CASE
    )
    private val volumeChapterRegex = Regex("""/v(\d+)/c(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val specialTitleRegex = Regex(
        """(prologue|пролог|epilogue|эпилог|special|спешл|экстра|extra|side\s*story|bonus|бонус)""",
        RegexOption.IGNORE_CASE
    )

    private val verifyClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * Distinguishes in-chapter page switches (?page=2, /page/2, "Next Page")
     * from actual chapter transitions.
     */
    fun isInChapterPaginationLink(
        currentUrl: String,
        candidateUrl: String,
        linkText: String = "",
        cssMeta: String = ""
    ): Boolean {
        val textMeta = "$linkText $cssMeta".trim()
        if (paginationTextRegex.containsMatchIn(textMeta) &&
            !textMeta.contains("chapter", ignoreCase = true) &&
            !textMeta.contains("глав", ignoreCase = true)
        ) {
            return true
        }
        val candFrag = candidateUrl.substringAfter('#', "")
        if (Regex("""^page=\d+$""", RegexOption.IGNORE_CASE).matches(candFrag)) return true

        val curPath = SecurityGuard.extractPath(currentUrl)
        val candPath = SecurityGuard.extractPath(candidateUrl)
        val curPathNoPage = curPath.replace(paginationPathRegex, "/").trimEnd('/')
        val candPathNoPage = candPath.replace(paginationPathRegex, "/").trimEnd('/')
        if (curPathNoPage.equals(candPathNoPage, ignoreCase = true)) {
            val curQ = runCatching { URI(currentUrl).query.orEmpty() }.getOrDefault(currentUrl.substringAfter('?', "").substringBefore('#'))
            val candQ = runCatching { URI(candidateUrl).query.orEmpty() }.getOrDefault(candidateUrl.substringAfter('?', "").substringBefore('#'))
            if (paginationPathRegex.containsMatchIn(candPath)) return true
            if (paginationQueryRegex.containsMatchIn("?$candQ") &&
                curQ.replace(paginationQueryRegex, "") == candQ.replace(paginationQueryRegex, "")
            ) {
                return true
            }
        }
        // Catch /chapter-5/1 -> /chapter-5/2 and /chapter-5 -> /chapter-5/2 as in-chapter page switches
        val candTrail = trailingPageSegRegex.find(candPath)
        if (candTrail != null) {
            val candChapBase = candTrail.groupValues[1].trimEnd('/')
            val curTrail = trailingPageSegRegex.find(curPath)
            val curChapBase = (curTrail?.groupValues?.get(1) ?: curPath).trimEnd('/')
            if (curChapBase.equals(candChapBase, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun extractChapterLabel(url: String, title: String): String? {
        val vm = volumeChapterRegex.find(url)
        if (vm != null) {
            return "Том ${vm.groupValues[1]} · Глава ${vm.groupValues[2]}"
        }
        val cleanTitle = title.trim()
        val sp = specialTitleRegex.find(cleanTitle)
        if (sp != null) return sp.value.replaceFirstChar { it.uppercase() }
        val numFromTitle = ChapterListParser.extractChapterNumber(cleanTitle, "")
        if (numFromTitle != null) {
            val formatted = if (numFromTitle % 1.0 == 0.0) numFromTitle.toInt().toString() else numFromTitle.toString()
            return "Глава $formatted"
        }
        val numFromUrl = ChapterListParser.extractChapterNumber("", url)
        if (numFromUrl != null) {
            val formatted = if (numFromUrl % 1.0 == 0.0) numFromUrl.toInt().toString() else numFromUrl.toString()
            return "Глава $formatted"
        }
        return null
    }

    /**
     * Derives candidate prev/next URLs by incrementing/decrementing an explicit
     * chapter segment while preserving zero-padding, query params, and trailing slash.
     */
    fun deriveAdjacentUrls(currentUrl: String): Pair<String?, String?> {
        val host = SecurityGuard.extractHost(currentUrl).lowercase()
        // Never blindly increment opaque database IDs on known non-sequential or multi-book sites
        if (host == "webnovel.com" ||
            host.endsWith(".webnovel.com") ||
            host.contains("ficbook.") ||
            host.contains("author.today")
        ) {
            return null to null
        }
        val uri = runCatching { URI(currentUrl) }.getOrNull() ?: return null to null
        val scheme = uri.scheme?.lowercase().orEmpty()
        val authority = uri.rawAuthority.orEmpty()
        if ((scheme != "http" && scheme != "https") || authority.isBlank()) return null to null

        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()

        // Guard against blindly incrementing 6+ digit opaque database IDs at end of URL
        val trailingOpaqueId = Regex("""[_/-](\d{6,})(?:\.html?)?/?$""").containsMatchIn(path)
        if (trailingOpaqueId) return null to null

        val vm = volumeChapterDeriveRegex.find(path) ?: pathChapterRegex.find(path)
        if (vm != null) {
            val prefix = vm.groupValues[1]
            val digits = vm.groupValues[2]
            val suffix = vm.groupValues[3]
            val num = digits.toLongOrNull() ?: return null to null
            val padWidth = if (digits.length > 1 && digits.startsWith("0")) digits.length else 0
            fun build(target: Long): String {
                val formatted = if (padWidth > 0) target.toString().padStart(padWidth, '0') else target.toString()
                val newPath = path.replaceRange(vm.range, "$prefix$formatted$suffix")
                return "$scheme://$authority$newPath$query"
            }
            val prev = if (num > 1) build(num - 1) else null
            val next = build(num + 1)
            return prev to next
        }

        val fullPathQuery = path + query
        val qm = queryChapterRegex.find(fullPathQuery)
        if (qm != null) {
            val prefix = qm.groupValues[1]
            val digits = qm.groupValues[2]
            val suffix = qm.groupValues[3]
            val num = digits.toLongOrNull() ?: return null to null
            val padWidth = if (digits.length > 1 && digits.startsWith("0")) digits.length else 0
            fun build(target: Long): String {
                val formatted = if (padWidth > 0) target.toString().padStart(padWidth, '0') else target.toString()
                val updated = fullPathQuery.replaceRange(qm.range, "$prefix$formatted$suffix")
                return "$scheme://$authority$updated"
            }
            val prev = if (num > 1) build(num - 1) else null
            val next = build(num + 1)
            return prev to next
        }

        return null to null
    }

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        val (candPrev, candNext) = deriveAdjacentUrls(snapshot.url)
        if (candPrev == null && candNext == null) return null

        val knownUrls = HashSet<String>()
        for (l in snapshot.domLinks) knownUrls.add(l.url.substringBefore('#').trimEnd('/').lowercase())
        for (t in snapshot.tocLinks) knownUrls.add(t.url.substringBefore('#').trimEnd('/').lowercase())
        for (s in snapshot.selectOptions) knownUrls.add(s.url.substringBefore('#').trimEnd('/').lowercase())

        val prevInDom = candPrev?.takeIf {
            knownUrls.contains(it.substringBefore('#').trimEnd('/').lowercase()) &&
                PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, it)
        }
        val nextInDom = candNext?.takeIf {
            knownUrls.contains(it.substringBefore('#').trimEnd('/').lowercase()) &&
                PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, it)
        }

        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = prevInDom,
            nextUrl = nextInDom,
            currentChapterLabel = extractChapterLabel(snapshot.url, snapshot.title),
            strategyUsed = kind,
            confidence = if (prevInDom != null || nextInDom != null) 70 else 55,
            unverifiedPrevCandidate = if (prevInDom == null) candPrev else null,
            unverifiedNextCandidate = if (nextInDom == null) candNext else null
        )
    }

    /**
     * Safely verifies that a derived candidate URL actually exists (HTTP 2xx)
     * without HTTPS->HTTP downgrade, external redirects, or cross-domain cookie leaks.
     */
    suspend fun verifyUrlExists(
        url: String,
        referer: String = "",
        userAgent: String = "",
        cookie: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (!SecurityGuard.isSafeWebUrl(url) || PageContentClassifier.isBlockedExternalAppUrl(url)) {
            return@withContext false
        }
        val originHost = SecurityGuard.extractHost(referer.ifBlank { url })
        var current = BrowserSessionController.upgradeHttpToHttpsIfRemote(url) ?: url
        for (hop in 0..3) {
            if (!SecurityGuard.isSafeWebUrl(current) || PageContentClassifier.isBlockedExternalAppUrl(current)) {
                return@withContext false
            }
            val currentScheme = SecurityGuard.extractScheme(current)
            val currentHost = SecurityGuard.extractHost(current)
            if (originHost.isNotBlank() && !SecurityGuard.isSameOrSubdomain(currentHost, originHost)) {
                return@withContext false
            }

            val headReq = buildRequest(current, referer, userAgent, cookie, originHost, head = true)
            val outcome = runCatching {
                verifyClient.newCall(headReq).execute().use { resp ->
                    when {
                        resp.code in 300..399 -> {
                            val loc = resp.header("Location") ?: return@use "FAIL"
                            val resolved = runCatching { URI(current).resolve(loc).toString() }.getOrNull()
                                ?: return@use "FAIL"
                            val nextScheme = runCatching { URI(resolved).scheme?.lowercase() }.getOrNull().orEmpty()
                            if (currentScheme == "https" && nextScheme == "http") return@use "FAIL"
                            "REDIRECT:$resolved"
                        }
                        resp.isSuccessful -> "OK"
                        resp.code == 405 || resp.code == 403 || resp.code == 501 -> "RETRY_GET"
                        else -> "FAIL"
                    }
                }
            }.getOrDefault("FAIL")

            when {
                outcome == "OK" -> return@withContext true
                outcome.startsWith("REDIRECT:") -> {
                    current = outcome.removePrefix("REDIRECT:")
                    continue
                }
                outcome == "RETRY_GET" -> {
                    val getReq = buildRequest(current, referer, userAgent, cookie, originHost, head = false)
                    val ok = runCatching {
                        verifyClient.newCall(getReq).execute().use { resp ->
                            resp.isSuccessful
                        }
                    }.getOrDefault(false)
                    return@withContext ok
                }
                else -> return@withContext false
            }
        }
        false
    }

    private fun buildRequest(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        originHost: String,
        head: Boolean
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        if (head) builder.head() else builder.get().header("Range", "bytes=0-2047")
        if (referer.isNotBlank()) builder.header("Referer", referer)
        if (userAgent.isNotBlank()) builder.header("User-Agent", userAgent)
        val targetHost = SecurityGuard.extractHost(url)
        val hostCookie = runCatching { android.webkit.CookieManager.getInstance()?.getCookie(url) }
            .getOrNull()
            .orEmpty()
            .trim()
        if (hostCookie.isNotBlank()) {
            builder.header("Cookie", hostCookie)
        } else if (cookie.isNotBlank() && originHost.isNotBlank() && SecurityGuard.isSameOrSubdomain(targetHost, originHost)) {
            builder.header("Cookie", cookie)
        }
        return builder.build()
    }
}
