package com.quietleaf.android.engine.chapter

import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.security.SecurityGuard
import java.net.URI
import java.util.LinkedHashMap

/**
 * Adaptive Universal Chapter Navigation Engine with bounded (url, domVersion) cache.
 *
 * Unifies multiple universal strategies into a single [ChapterNavigationResult] for Novel Reader:
 *  1. Universal DOM Links & JS/SPA navigation buttons (`ExplicitDomLinkStrategy`)
 *  2. Universal Chapter List / `<select>` dropdown / windowed TOC (`ChapterListParser`)
 *  3. Structural / site-specific adapters (supplementary compatibility & scope guard)
 *  4. URL pattern candidates (verified via HTTP before promotion)
 *  5. Manual fallback (user picks from list or pastes chapter URL)
 */
object ChapterNavigationEngine {
    private const val MAX_CACHE_ENTRIES = 40

    private val cache = object : LinkedHashMap<String, ChapterNavigationResult>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChapterNavigationResult>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private fun cacheKey(snapshot: PageNavSnapshot): String =
        "${snapshot.url.trim()}#${snapshot.domVersion}"

    fun clearCache() {
        synchronized(cache) {
            cache.clear()
        }
    }

    private fun ensureActions(result: ChapterNavigationResult): ChapterNavigationResult {
        val prevAct = result.prevAction ?: result.prevUrl?.takeIf { it.isNotBlank() }?.let { ChapterNavAction(url = it) }
        val nextAct = result.nextAction ?: result.nextUrl?.takeIf { it.isNotBlank() }?.let { ChapterNavAction(url = it) }
        return result.copy(prevAction = prevAct, nextAction = nextAct)
    }

    fun analyze(snapshot: PageNavSnapshot): ChapterNavigationResult {
        if (snapshot.url.isBlank()) {
            return ChapterNavigationResult(currentUrl = "")
        }
        val key = cacheKey(snapshot)
        synchronized(cache) {
            cache[key]?.let { return it }
        }

        val cleanList = ChapterListParser.extractCleanList(snapshot)
        val totalCount = maxOf(snapshot.totalChapterCount, cleanList.size)
        val matchedAdapter = ChapterAdapterRegistry.adapters.firstOrNull { it.matches(snapshot.url) }
        val fallbackLabel = matchedAdapter?.extractChapterLabel(snapshot.url, snapshot.title)
            ?: ChapterUrlResolver.extractChapterLabel(snapshot.url, snapshot.title)

        // Compute universal strategies first so they can enrich or serve any site without an adapter.
        val fromList = ChapterListParser.resolve(snapshot)
        val fromDom = ExplicitDomLinkStrategy.resolve(snapshot)
        val fromUrl = ChapterUrlResolver.resolve(snapshot)

        // Supplementary site_* compatibility adapters (scope-guard same-book/same-slug filtering).
        for (adapter in ChapterAdapterRegistry.adapters) {
            if (!adapter.id.startsWith("site_") || !adapter.matches(snapshot.url)) continue
            val fromSite = adapter.resolve(snapshot) ?: continue
            val isExplicitReject = fromSite.strategyUsed == NavigationStrategyKind.MANUAL_FALLBACK &&
                fromSite.confidence == 0 &&
                fromSite.prevUrl == null &&
                fromSite.nextUrl == null &&
                fromSite.chapterList.isEmpty()
            if (isExplicitReject) {
                return store(key, ensureActions(fromSite.copy(currentChapterLabel = fromSite.currentChapterLabel ?: fallbackLabel)))
            }
            val sitePrevAct = fromSite.prevAction
                ?: fromSite.prevUrl?.let { ChapterNavAction(url = it) }
                ?: fromDom?.prevAction?.takeIf { it.url.isNullOrBlank() && it.isActionable }
                ?: fromList?.prevAction?.takeIf { it.url.isNullOrBlank() && it.isActionable }
            val siteNextAct = fromSite.nextAction
                ?: fromSite.nextUrl?.let { ChapterNavAction(url = it) }
                ?: fromDom?.nextAction?.takeIf { it.url.isNullOrBlank() && it.isActionable }
                ?: fromList?.nextAction?.takeIf { it.url.isNullOrBlank() && it.isActionable }
            val enriched = fromSite.copy(
                chapterList = fromSite.chapterList.ifEmpty { cleanList },
                currentChapterLabel = fromSite.currentChapterLabel ?: fallbackLabel,
                prevAction = sitePrevAct,
                nextAction = siteNextAct,
                mechanism = if (fromSite.prevUrl != null || fromSite.nextUrl != null) {
                    ChapterNavMechanism.SITE_ADAPTER
                } else {
                    fromList?.mechanism ?: fromDom?.mechanism ?: ChapterNavMechanism.SITE_ADAPTER
                },
                totalChapterCount = maxOf(totalCount, fromSite.chapterList.size)
            )
            return store(key, enriched)
        }

        val hasDom = fromDom != null && (fromDom.prevUrl != null || fromDom.nextUrl != null || fromDom.prevAction?.isActionable == true || fromDom.nextAction?.isActionable == true)
        val hasList = fromList != null && (fromList.prevUrl != null || fromList.nextUrl != null || fromList.prevAction?.isActionable == true || fromList.nextAction?.isActionable == true)

        // 1. Confirmed explicit DOM Next/Prev links or JS/SPA buttons (merged with chapter list & structural adapters)
        if (hasDom) {
            var resolvedPrev = fromDom!!.prevUrl ?: fromList?.prevUrl
            var resolvedNext = fromDom.nextUrl ?: fromList?.nextUrl
            var resolvedPrevAct = fromDom.prevAction ?: fromList?.prevAction
            var resolvedNextAct = fromDom.nextAction ?: fromList?.nextAction

            if (resolvedPrev == null || resolvedNext == null) {
                for (adapter in ChapterAdapterRegistry.adapters) {
                    if (adapter.id.startsWith("site_") || !adapter.matches(snapshot.url)) continue
                    val fromAdapter = adapter.resolve(snapshot) ?: continue
                    if (resolvedPrev == null && fromAdapter.prevUrl != null) {
                        resolvedPrev = fromAdapter.prevUrl
                        if (resolvedPrevAct == null || resolvedPrevAct.url.isNullOrBlank()) {
                            resolvedPrevAct = ChapterNavAction(url = resolvedPrev)
                        }
                    }
                    if (resolvedNext == null && fromAdapter.nextUrl != null) {
                        resolvedNext = fromAdapter.nextUrl
                        if (resolvedNextAct == null || resolvedNextAct.url.isNullOrBlank()) {
                            resolvedNextAct = ChapterNavAction(url = resolvedNext)
                        }
                    }
                    if (resolvedPrev != null && resolvedNext != null) break
                }
            }
            val enriched = fromDom.copy(
                prevUrl = resolvedPrev,
                nextUrl = resolvedNext,
                prevAction = resolvedPrevAct ?: resolvedPrev?.let { ChapterNavAction(url = it) },
                nextAction = resolvedNextAct ?: resolvedNext?.let { ChapterNavAction(url = it) },
                chapterList = cleanList,
                currentChapterLabel = fromDom.currentChapterLabel ?: fromList?.currentChapterLabel ?: fallbackLabel,
                unverifiedPrevCandidate = if (resolvedPrev == null && resolvedPrevAct?.isActionable != true) fromUrl?.unverifiedPrevCandidate else null,
                unverifiedNextCandidate = if (resolvedNext == null && resolvedNextAct?.isActionable != true) fromUrl?.unverifiedNextCandidate else null,
                totalChapterCount = totalCount
            )
            return store(key, ensureActions(enriched))
        }

        // 2. Verified chapter list / <select> (including numeric IDs) / windowed TOC
        if (hasList) {
            var resolvedPrev = fromList!!.prevUrl
            var resolvedNext = fromList.nextUrl
            var resolvedPrevAct = fromList.prevAction
            var resolvedNextAct = fromList.nextAction
            if (resolvedPrev == null || resolvedNext == null) {
                for (adapter in ChapterAdapterRegistry.adapters) {
                    if (adapter.id.startsWith("site_") || !adapter.matches(snapshot.url)) continue
                    val fromAdapter = adapter.resolve(snapshot) ?: continue
                    if (resolvedPrev == null && fromAdapter.prevUrl != null) {
                        resolvedPrev = fromAdapter.prevUrl
                        if (resolvedPrevAct == null) resolvedPrevAct = ChapterNavAction(url = resolvedPrev)
                    }
                    if (resolvedNext == null && fromAdapter.nextUrl != null) {
                        resolvedNext = fromAdapter.nextUrl
                        if (resolvedNextAct == null) resolvedNextAct = ChapterNavAction(url = resolvedNext)
                    }
                    if (resolvedPrev != null && resolvedNext != null) break
                }
            }
            val enriched = fromList.copy(
                prevUrl = resolvedPrev,
                nextUrl = resolvedNext,
                prevAction = resolvedPrevAct ?: resolvedPrev?.let { ChapterNavAction(url = it) },
                nextAction = resolvedNextAct ?: resolvedNext?.let { ChapterNavAction(url = it) },
                currentChapterLabel = fromList.currentChapterLabel ?: fallbackLabel,
                unverifiedPrevCandidate = if (resolvedPrev == null && resolvedPrevAct?.isActionable != true) fromUrl?.unverifiedPrevCandidate else null,
                unverifiedNextCandidate = if (resolvedNext == null && resolvedNextAct?.isActionable != true) fromUrl?.unverifiedNextCandidate else null,
                totalChapterCount = totalCount
            )
            return store(key, ensureActions(enriched))
        }

        // 3. Structural adapters
        for (adapter in ChapterAdapterRegistry.adapters) {
            if (!adapter.matches(snapshot.url)) continue
            val fromAdapter = adapter.resolve(snapshot)
            if (fromAdapter != null && (fromAdapter.prevUrl != null || fromAdapter.nextUrl != null)) {
                val enriched = fromAdapter.copy(
                    chapterList = cleanList,
                    currentChapterLabel = fromAdapter.currentChapterLabel ?: fallbackLabel,
                    unverifiedPrevCandidate = if (fromAdapter.prevUrl == null) fromUrl?.unverifiedPrevCandidate else null,
                    unverifiedNextCandidate = if (fromAdapter.nextUrl == null) fromUrl?.unverifiedNextCandidate else null,
                    mechanism = ChapterNavMechanism.SITE_ADAPTER,
                    totalChapterCount = totalCount
                )
                return store(key, ensureActions(enriched))
            }
        }

        // 4. URL pattern candidates (unverified until async HTTP check)
        if (fromUrl != null) {
            val enriched = fromUrl.copy(
                chapterList = cleanList,
                currentChapterLabel = fromUrl.currentChapterLabel ?: fallbackLabel,
                mechanism = ChapterNavMechanism.URL_PATTERN,
                totalChapterCount = totalCount
            )
            return store(key, ensureActions(enriched))
        }

        // 5. Manual fallback
        val fallback = ChapterNavigationResult(
            currentUrl = snapshot.url,
            currentChapterLabel = fallbackLabel,
            chapterList = cleanList,
            strategyUsed = NavigationStrategyKind.MANUAL_FALLBACK,
            confidence = 0,
            mechanism = ChapterNavMechanism.MANUAL,
            totalChapterCount = totalCount
        )
        return store(key, fallback)
    }

    /**
     * Runs [analyze] and asynchronously verifies any unverified URL-pattern candidates
     * before promoting them to actionable prevUrl/nextUrl links.
     */
    suspend fun analyzeAndVerify(
        snapshot: PageNavSnapshot,
        verifyUrl: suspend (String) -> Boolean
    ): ChapterNavigationResult {
        val base = analyze(snapshot)
        var resolvedPrev = base.prevUrl
        var resolvedNext = base.nextUrl
        var changed = false

        if (resolvedPrev == null && base.prevAction?.isActionable != true && !base.unverifiedPrevCandidate.isNullOrBlank()) {
            if (verifyUrl(base.unverifiedPrevCandidate)) {
                resolvedPrev = base.unverifiedPrevCandidate
                changed = true
            }
        }
        if (resolvedNext == null && base.nextAction?.isActionable != true && !base.unverifiedNextCandidate.isNullOrBlank()) {
            if (verifyUrl(base.unverifiedNextCandidate)) {
                resolvedNext = base.unverifiedNextCandidate
                changed = true
            }
        }

        if (!changed) return base
        val verified = ensureActions(
            base.copy(
                prevUrl = resolvedPrev,
                nextUrl = resolvedNext,
                confidence = maxOf(base.confidence, 72),
                unverifiedPrevCandidate = if (resolvedPrev != null) null else base.unverifiedPrevCandidate,
                unverifiedNextCandidate = if (resolvedNext != null) null else base.unverifiedNextCandidate
            )
        )
        return store(cacheKey(snapshot), verified)
    }

    private fun normalizePathQueryForMatch(raw: String): String {
        val trimmed = raw.trim().substringBefore('#')
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed.trimEnd('/').lowercase()
        val path = uri.rawPath.orEmpty().trimEnd('/').lowercase()
        val query = uri.rawQuery?.let { "?${it.lowercase()}" }.orEmpty()
        return path + query
    }

    private fun matchesChapterItemUrl(currentUrl: String, item: ChapterListItem): Boolean {
        val curHost = SecurityGuard.extractHost(currentUrl)
        val itemUrl = item.url.trim()
        if (itemUrl.isNotBlank() && curHost.isNotBlank()) {
            val itemHost = SecurityGuard.extractHost(itemUrl)
            if (itemHost.isNotBlank() && PageContentClassifier.isSameSiteHost(itemHost, curHost)) {
                if (normalizePathQueryForMatch(itemUrl) == normalizePathQueryForMatch(currentUrl)) {
                    return true
                }
            }
        }
        val cid = item.chapterId?.trim().orEmpty()
        if (cid.length >= 3 && cid.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            val tokenRe = Regex("""(?:^|[/?=&#_-])${Regex.escape(cid)}(?:$|[/?&#])""", RegexOption.IGNORE_CASE)
            if (tokenRe.containsMatchIn(currentUrl)) return true
        }
        return false
    }

    /**
     * Preserves a previously fetched chapter list for the same book when switching chapters
     * onto a page whose DOM omits the TOC (e.g. WebNovel infinite scroll / lazy sidebar),
     * and recomputes prev/next from that list when missing.
     */
    fun mergeWithKnownChapterList(
        currentUrl: String,
        nav: ChapterNavigationResult,
        knownChapters: List<ChapterListItem>
    ): ChapterNavigationResult {
        if (currentUrl.isBlank() || knownChapters.size < 2 || nav.chapterList.size >= knownChapters.size) {
            return nav
        }

        val scopedList: List<ChapterListItem>
        val curIdx: Int
        if (WebNovelSiteAdapter.matches(currentUrl)) {
            val (curBookId, curChapId) = WebNovelSiteAdapter.parseBookAndChapterIds(currentUrl) ?: return nav
            val sameBook = knownChapters.filter { item ->
                val ids = WebNovelSiteAdapter.parseBookAndChapterIds(item.url)
                ids != null && ids.first == curBookId && !ids.second.isNullOrBlank()
            }
            if (sameBook.size < 2 || curChapId.isNullOrBlank()) return nav
            curIdx = sameBook.indexOfFirst { WebNovelSiteAdapter.parseBookAndChapterIds(it.url)?.second == curChapId }
            if (curIdx < 0) return nav
            scopedList = sameBook
        } else {
            val curHost = SecurityGuard.extractHost(currentUrl)
            if (curHost.isBlank()) return nav
            val sameSite = knownChapters.filter { item ->
                val itemUrl = item.url.trim()
                if (itemUrl.isBlank()) item.chapterId?.isNotBlank() == true
                else PageContentClassifier.isSameSiteHost(SecurityGuard.extractHost(itemUrl), curHost)
            }
            if (sameSite.size < 2) return nav
            curIdx = sameSite.indexOfFirst { matchesChapterItemUrl(currentUrl, it) }
            if (curIdx < 0) return nav
            scopedList = sameSite
        }

        val updatedList = scopedList.mapIndexed { idx, item ->
            item.copy(isCurrent = idx == curIdx)
        }
        val syntheticSnapshot = PageNavSnapshot(
            url = currentUrl,
            title = nav.currentChapterLabel.orEmpty(),
            tocLinks = updatedList,
            totalChapterCount = maxOf(nav.totalChapterCount, updatedList.size)
        )
        val fromKnown = if (WebNovelSiteAdapter.matches(currentUrl)) {
            WebNovelSiteAdapter.resolve(syntheticSnapshot) ?: ChapterListParser.resolve(syntheticSnapshot)
        } else {
            ChapterListParser.resolve(syntheticSnapshot)
        }

        val resolvedPrev = nav.prevUrl ?: fromKnown?.prevUrl
        val resolvedNext = nav.nextUrl ?: fromKnown?.nextUrl
        val resolvedPrevAct = nav.prevAction?.takeIf { it.isActionable }
            ?: fromKnown?.prevAction?.takeIf { it.isActionable }
            ?: resolvedPrev?.let { ChapterNavAction(url = it) }
        val resolvedNextAct = nav.nextAction?.takeIf { it.isActionable }
            ?: fromKnown?.nextAction?.takeIf { it.isActionable }
            ?: resolvedNext?.let { ChapterNavAction(url = it) }

        return ensureActions(
            nav.copy(
                prevUrl = resolvedPrev,
                nextUrl = resolvedNext,
                prevAction = resolvedPrevAct,
                nextAction = resolvedNextAct,
                currentChapterLabel = nav.currentChapterLabel ?: fromKnown?.currentChapterLabel,
                chapterList = updatedList,
                confidence = maxOf(nav.confidence, fromKnown?.confidence ?: 0),
                totalChapterCount = maxOf(nav.totalChapterCount, updatedList.size)
            )
        )
    }

    private fun store(key: String, result: ChapterNavigationResult): ChapterNavigationResult {
        synchronized(cache) {
            cache[key] = result
        }
        return result
    }
}
