package com.quietleaf.android.engine.chapter

import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.security.SecurityGuard
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Strategy C — Extensible Site-Specific Adapter interface.
 * New adapters can be registered via [ChapterAdapterRegistry.register] without modifying
 * [ChapterNavigationEngine].
 */
interface ChapterSiteAdapter {
    val id: String
    fun matches(url: String): Boolean
    fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult?
    fun extractChapterLabel(url: String, title: String): String? = null
}

/**
 * Matches structural `/v<volume>/c<chapter>` URL paths (common across multi-volume novel readers).
 */
private object VolumeChapterPathAdapter : ChapterSiteAdapter {
    override val id: String = "structural_volume_chapter"
    private val pathRegex = Regex("""^(.*?/v(\d+)/c)(\d+)(\D.*|$)""", RegexOption.IGNORE_CASE)

    override fun matches(url: String): Boolean = pathRegex.containsMatchIn(url)

    override fun extractChapterLabel(url: String, title: String): String? {
        val m = pathRegex.find(url) ?: return null
        return "Том ${m.groupValues[2]} · Глава ${m.groupValues[3]}"
    }

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        val curMatch = pathRegex.find(snapshot.url) ?: return null
        val prefix = curMatch.groupValues[1]
        val curNum = curMatch.groupValues[3].toIntOrNull() ?: return null

        var prev: String? = null
        var next: String? = null
        val allLinks = snapshot.domLinks.map { it.url } +
            snapshot.tocLinks.map { it.url } +
            snapshot.selectOptions.map { it.url }
        for (raw in allLinks) {
            if (!PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, raw)) continue
            val m = pathRegex.find(raw) ?: continue
            if (!m.groupValues[1].equals(prefix, ignoreCase = true)) continue
            val n = m.groupValues[3].toIntOrNull() ?: continue
            if (n == curNum - 1 && prev == null) prev = raw
            if (n == curNum + 1 && next == null) next = raw
        }
        if (prev == null && next == null) return null
        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = prev,
            nextUrl = next,
            currentChapterLabel = extractChapterLabel(snapshot.url, snapshot.title),
            strategyUsed = NavigationStrategyKind.SITE_ADAPTER,
            confidence = 82
        )
    }
}

/**
 * Matches WordPress-based novel reader DOM patterns (nav-previous / nav-next / next_page / prev_page).
 */
private object WordPressChapterStructureAdapter : ChapterSiteAdapter {
    override val id: String = "structural_wp_chapter_nav"
    private val navClassRegex = Regex("""(nav-previous|nav-next|next_page|prev_page|single-chapter)""", RegexOption.IGNORE_CASE)

    override fun matches(url: String): Boolean =
        url.contains("chapter", ignoreCase = true) || url.contains("glava", ignoreCase = true)

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        var prev: String? = null
        var next: String? = null
        for (link in snapshot.domLinks) {
            if (!navClassRegex.containsMatchIn(link.cssMeta)) continue
            if (!PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, link.url)) continue
            val low = link.cssMeta.lowercase()
            if (prev == null && (low.contains("prev") || low.contains("previous"))) prev = link.url
            if (next == null && low.contains("next")) next = link.url
        }
        if (prev == null && next == null) return null
        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = prev,
            nextUrl = next,
            strategyUsed = NavigationStrategyKind.SITE_ADAPTER,
            confidence = 80
        )
    }
}

/**
 * Matches query-parameter episode readers (e.g., `?title_no=123&no=45` or `?id=10&chapter=5`).
 */
private object QueryEpisodeAdapter : ChapterSiteAdapter {
    override val id: String = "structural_query_episode"
    private val queryRegex = Regex("""[?&](no|chapter|ep|episode)=(\d+)""", RegexOption.IGNORE_CASE)

    override fun matches(url: String): Boolean = queryRegex.containsMatchIn(url)

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        val m = queryRegex.find(snapshot.url) ?: return null
        val key = m.groupValues[1]
        val curNum = m.groupValues[2].toIntOrNull() ?: return null
        var prev: String? = null
        var next: String? = null
        val allLinks = snapshot.domLinks.map { it.url } + snapshot.tocLinks.map { it.url }
        for (raw in allLinks) {
            if (!PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, raw)) continue
            val lm = queryRegex.find(raw) ?: continue
            if (!lm.groupValues[1].equals(key, ignoreCase = true)) continue
            val n = lm.groupValues[2].toIntOrNull() ?: continue
            if (n == curNum - 1 && prev == null) prev = raw
            if (n == curNum + 1 && next == null) next = raw
        }
        if (prev == null && next == null) return null
        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = prev,
            nextUrl = next,
            currentChapterLabel = "Глава $curNum",
            strategyUsed = NavigationStrategyKind.SITE_ADAPTER,
            confidence = 80
        )
    }
}

/**
 * Dedicated adapter for WebNovel (`www.webnovel.com` / `m.webnovel.com`).
 * URL structure: `/book/{slug}_{bookId}/{chapterSlug}_{chapterId}` (or `/book/{bookId}/{chapterId}`).
 *
 * Strictly filters all navigation links and TOC entries by `bookId` so recommended
 * novels in sidebars/footers never masquerade as chapters, and refuses to blindly
 * increment opaque 18-digit chapter IDs.
 */
internal object WebNovelSiteAdapter : ChapterSiteAdapter {
    override val id: String = "site_webnovel"

    private val bookPathPrefixRegex = Regex("""^/(?:[a-z]{2}(?:-[a-z]{2})?/)?book/""", RegexOption.IGNORE_CASE)
    private val bookPathRegex = Regex("""^/(?:[a-z]{2}(?:-[a-z]{2})?/)?book/(?:[^/]+_)?(\d{6,})(?:/(?:[^/]+_)?(\d{6,}))?""", RegexOption.IGNORE_CASE)
    private val nextHintRegex = Regex("""(j_next_chapter|next[-_]?chapter|next\s+chapter|след\p{L}*\s+глав)""", RegexOption.IGNORE_CASE)
    private val prevHintRegex = Regex("""(j_prev_chapter|prev[-_]?chapter|prev(?:ious)?\s+chapter|пред\p{L}*\s+глав)""", RegexOption.IGNORE_CASE)
    private val chapterTitleNumRegex = Regex("""(?:chapter|глава|ch\.?)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val chapterSlugNumRegex = Regex("""chapter[-_](\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    fun parseBookAndChapterIds(url: String): Pair<String, String?>? {
        val host = SecurityGuard.extractHost(url).lowercase()
        if (!host.endsWith("webnovel.com")) return null
        val path = SecurityGuard.extractPath(url)
        val m = bookPathRegex.find(path) ?: return null
        val bookId = m.groupValues[1].takeIf { it.isNotBlank() } ?: return null
        val chapId = m.groupValues[2].takeIf { it.isNotBlank() }
        return bookId to chapId
    }

    fun isChapterOfSameBook(url: String, bookId: String): Boolean {
        val parsed = parseBookAndChapterIds(url) ?: return false
        return parsed.first == bookId && !parsed.second.isNullOrBlank()
    }

    override fun matches(url: String): Boolean {
        val host = SecurityGuard.extractHost(url).lowercase()
        val path = SecurityGuard.extractPath(url).lowercase()
        return (host == "webnovel.com" || host == "www.webnovel.com" || host == "m.webnovel.com") &&
            bookPathPrefixRegex.containsMatchIn(path)
    }

    override fun extractChapterLabel(url: String, title: String): String? {
        val tm = chapterTitleNumRegex.find(title)
        if (tm != null) return "Глава ${tm.groupValues[1]}"
        val path = SecurityGuard.extractPath(url)
        val sm = chapterSlugNumRegex.find(path)
        if (sm != null) return "Глава ${sm.groupValues[1]}"
        return null
    }

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        val (bookId, curChapId) = parseBookAndChapterIds(snapshot.url) ?: return null

        val seenIds = LinkedHashSet<String>()
        val sameBookList = mutableListOf<ChapterListItem>()
        fun addListItem(rawUrl: String, rawTitle: String, isCurHint: Boolean) {
            if (!SecurityGuard.isSafeWebUrl(rawUrl) || PageContentClassifier.isBlockedExternalAppUrl(rawUrl)) return
            val ids = parseBookAndChapterIds(rawUrl) ?: return
            if (ids.first != bookId || ids.second.isNullOrBlank()) return
            val cid = ids.second!!
            if (!seenIds.add(cid)) return
            val label = rawTitle.trim().ifBlank { extractChapterLabel(rawUrl, "") ?: "Глава" }
            sameBookList.add(
                ChapterListItem(
                    url = rawUrl.trim(),
                    title = label,
                    number = chapterTitleNumRegex.find(label)?.groupValues?.get(1)?.toDoubleOrNull(),
                    isCurrent = isCurHint || (curChapId != null && cid == curChapId)
                )
            )
        }

        for (item in snapshot.selectOptions) addListItem(item.url, item.title, item.isCurrent)
        for (item in snapshot.tocLinks) addListItem(item.url, item.title, item.isCurrent)

        var prevUrl: String? = null
        var nextUrl: String? = null
        for (link in snapshot.domLinks) {
            if (!isChapterOfSameBook(link.url, bookId)) continue
            if (!PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, link.url)) continue
            val ids = parseBookAndChapterIds(link.url) ?: continue
            if (curChapId != null && ids.second == curChapId) continue

            val rel = link.rel.trim().lowercase()
            val combined = "${link.text} ${link.ariaLabel} ${link.title} ${link.cssMeta}"
            if (prevUrl == null && (rel == "prev" || prevHintRegex.containsMatchIn(combined))) {
                prevUrl = link.url
            }
            if (nextUrl == null && (rel == "next" || nextHintRegex.containsMatchIn(combined))) {
                nextUrl = link.url
            }
        }

        if (sameBookList.size >= 2 && curChapId != null) {
            val curIdx = sameBookList.indexOfFirst { parseBookAndChapterIds(it.url)?.second == curChapId }
            if (curIdx >= 0) {
                val numbered = sameBookList.mapIndexedNotNull { idx, it -> it.number?.let { n -> idx to n } }
                var asc = 0
                var desc = 0
                for (i in 0 until numbered.size - 1) {
                    if (numbered[i + 1].second > numbered[i].second) asc++
                    else if (numbered[i + 1].second < numbered[i].second) desc++
                }
                val isDescending = desc > asc
                val listPrev = sameBookList.getOrNull(if (isDescending) curIdx + 1 else curIdx - 1)?.url
                val listNext = sameBookList.getOrNull(if (isDescending) curIdx - 1 else curIdx + 1)?.url
                if (prevUrl == null && listPrev != null && PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, listPrev)) {
                    prevUrl = listPrev
                }
                if (nextUrl == null && listNext != null && PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, listNext)) {
                    nextUrl = listNext
                }
            }
        }

        if (prevUrl == null && nextUrl == null && sameBookList.isEmpty()) return null
        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = prevUrl,
            nextUrl = nextUrl,
            currentChapterLabel = extractChapterLabel(snapshot.url, snapshot.title),
            chapterList = sameBookList,
            strategyUsed = NavigationStrategyKind.SITE_ADAPTER,
            confidence = if (prevUrl != null || nextUrl != null) 90 else 45
        )
    }
}

object ChapterAdapterRegistry {
    private val registry = CopyOnWriteArrayList<ChapterSiteAdapter>(
        listOf(
            WebNovelSiteAdapter,
            VolumeChapterPathAdapter,
            WordPressChapterStructureAdapter,
            QueryEpisodeAdapter
        )
    )

    val adapters: List<ChapterSiteAdapter> get() = registry

    fun register(adapter: ChapterSiteAdapter) {
        registry.removeAll { it.id == adapter.id }
        registry.add(0, adapter)
    }

    fun unregister(id: String) {
        registry.removeAll { it.id == id }
    }
}
