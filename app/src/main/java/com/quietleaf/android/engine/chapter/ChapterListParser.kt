package com.quietleaf.android.engine.chapter

import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.security.SecurityGuard
import java.net.URI

/**
 * Strategy D — Unified Chapter List / <select> Dropdown / TOC Extraction.
 * Handles:
 * - Standard URL lists and mirror subdomains
 * - Non-URL `<select>` dropdowns with numeric/ID values
 * - JS/SPA TOC items with `clickSelector`
 * - Ascending and descending orders across volume boundaries (e.g. Vol 1 Ch 10 -> Vol 2 Ch 1)
 * - Decimal numbers (10.5) and special non-numeric chapters (Prologue, Special, Side Story, Bonus)
 */
object ChapterListParser : ChapterNavigationStrategy {
    override val kind: NavigationStrategyKind = NavigationStrategyKind.CHAPTER_LIST

    data class ParsedChapterMeta(
        val volume: Int? = null,
        val number: Double? = null,
        val isSpecial: Boolean = false
    )

    private val titleVolumeRegex = Regex(
        """(?:volume|vol\.?|том|т\.|книга|book)\s*[-#:.№]?\s*(\d+)""",
        RegexOption.IGNORE_CASE
    )
    private val urlVolumeRegex = Regex(
        """(?:/v(\d+)/|/vol(\d+)[/_]|[?&]vol(?:ume)?=(\d+))""",
        RegexOption.IGNORE_CASE
    )
    private val titleNumberRegex = Regex(
        """(?:chapter|chap|ch|glava|глава|episode|ep|серия|часть|part)?\s*[-#:.№]?\s*(\d+(?:[.,]\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val urlNumberRegex = Regex(
        """(?:chapter|chap|glava|episode|ep|ch|c|part|no)[-_=/?]*(\d+(?:\.\d+)?)(?!.*\d)""",
        RegexOption.IGNORE_CASE
    )
    private val specialKeywordRegex = Regex(
        """(prologue|пролог|epilogue|эпилог|special|спешл|экстра|extra|side\s*story|бонус|bonus|oneshot|интерлюдия|interlude)""",
        RegexOption.IGNORE_CASE
    )

    fun parseChapterMeta(title: String, url: String = ""): ParsedChapterMeta {
        val cleanTitle = title.trim()
        val isSpecial = cleanTitle.isNotEmpty() && specialKeywordRegex.containsMatchIn(cleanTitle)

        var volume: Int? = null
        var titleForNum = cleanTitle
        if (cleanTitle.isNotEmpty()) {
            val vm = titleVolumeRegex.find(cleanTitle)
            if (vm != null) {
                volume = vm.groupValues[1].toIntOrNull()
                titleForNum = cleanTitle.removeRange(vm.range).trim()
            }
        }
        if (volume == null && url.isNotEmpty()) {
            val uvm = urlVolumeRegex.find(url)
            if (uvm != null) {
                volume = uvm.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.toIntOrNull()
            }
        }

        var num: Double? = null
        if (titleForNum.isNotEmpty() && !isSpecial) {
            val tm = titleNumberRegex.find(titleForNum)
            if (tm != null) {
                num = tm.groupValues[1].replace(',', '.').toDoubleOrNull()
            }
        }
        if (num == null && !isSpecial && url.isNotEmpty()) {
            val path = runCatching {
                val u = URI(url)
                u.path.orEmpty() + (u.query?.let { "?$it" }.orEmpty())
            }.getOrDefault(url)
            val um = urlNumberRegex.find(path)
            if (um != null) num = um.groupValues[1].toDoubleOrNull()
        }
        return ParsedChapterMeta(volume = volume, number = num, isSpecial = isSpecial)
    }

    fun extractChapterNumber(title: String, url: String = ""): Double? =
        parseChapterMeta(title, url).number

    private val trackingParamRegex = Regex("""^(utm_[^=]*|fbclid|gclid|yclid|mtr|page|p|pg)=""", RegexOption.IGNORE_CASE)

    private fun normalizeCompareUrl(raw: String): String {
        val trimmed = raw.trim().substringBefore('#')
        val qIdx = trimmed.indexOf('?')
        val cleaned = if (qIdx < 0) {
            trimmed
        } else {
            val base = trimmed.substring(0, qIdx)
            val kept = trimmed.substring(qIdx + 1)
                .split('&')
                .filter { it.isNotBlank() && !trackingParamRegex.containsMatchIn(it) }
            if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
        }
        return cleaned.trimEnd('/').lowercase()
    }

    private fun normalizePathQuery(raw: String): String {
        val norm = normalizeCompareUrl(raw)
        val uri = runCatching { URI(norm) }.getOrNull() ?: return norm
        return (uri.rawPath.orEmpty().trimEnd('/')) + (uri.rawQuery?.let { "?$it" }.orEmpty())
    }

    private fun isSafeListEntry(currentUrl: String, item: ChapterListItem): Boolean {
        val trimmed = item.url.trim()
        if (trimmed.isEmpty()) {
            // Non-URL entry is valid only when it carries a native actionable selector/value.
            return (!item.selectSelector.isNullOrBlank() && !item.selectValue.isNullOrBlank()) ||
                !item.clickSelector.isNullOrBlank()
        }
        if (!SecurityGuard.isSafeWebUrl(trimmed)) return false
        if (PageContentClassifier.isBlockedExternalAppUrl(trimmed)) return false
        val curHost = SecurityGuard.extractHost(currentUrl)
        val candHost = SecurityGuard.extractHost(trimmed)
        if (curHost.isBlank() || candHost.isBlank()) return false
        return PageContentClassifier.isSameSiteHost(candHost, curHost)
    }

    private fun matchesChapterIdInUrl(url: String, chapterId: String?): Boolean {
        val cid = chapterId?.trim().orEmpty()
        if (cid.length < 3 || !cid.all { it.isLetterOrDigit() || it == '_' || it == '-' }) return false
        val tokenRe = Regex("""(?:^|[/?=&#_-])${Regex.escape(cid)}(?:$|[/?&#])""", RegexOption.IGNORE_CASE)
        return tokenRe.containsMatchIn(url)
    }

    private fun pickSourceList(snapshot: PageNavSnapshot): Pair<List<ChapterListItem>, Boolean> = when {
        snapshot.selectOptions.size >= 2 -> snapshot.selectOptions to true
        snapshot.tocLinks.size >= 2 -> snapshot.tocLinks to false
        snapshot.selectOptions.isNotEmpty() -> snapshot.selectOptions to true
        else -> snapshot.tocLinks to false
    }

    fun extractCleanList(snapshot: PageNavSnapshot): List<ChapterListItem> {
        val (raw, _) = pickSourceList(snapshot)
        if (raw.isEmpty()) return emptyList()

        val currentNorm = normalizeCompareUrl(snapshot.url)
        val currentPq = normalizePathQuery(snapshot.url)
        val curHost = SecurityGuard.extractHost(snapshot.url)
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<ChapterListItem>()
        for (item in raw) {
            if (!isSafeListEntry(snapshot.url, item)) continue
            val hasUrl = item.url.isNotBlank()
            val dedupKey = if (hasUrl) {
                val host = SecurityGuard.extractHost(item.url)
                if (curHost.isNotBlank() && PageContentClassifier.isSameSiteHost(host, curHost)) {
                    "pq:${normalizePathQuery(item.url)}"
                } else {
                    "u:${normalizeCompareUrl(item.url)}"
                }
            } else {
                item.stableKey()
            }
            if (!seen.add(dedupKey)) continue

            val meta = parseChapterMeta(item.title, item.url)
            val isSameUrl = hasUrl && (
                normalizeCompareUrl(item.url) == currentNorm ||
                    (curHost.isNotBlank() &&
                        PageContentClassifier.isSameSiteHost(SecurityGuard.extractHost(item.url), curHost) &&
                        normalizePathQuery(item.url) == currentPq)
                )
            val isCur = item.isCurrent || isSameUrl || (!hasUrl && matchesChapterIdInUrl(snapshot.url, item.chapterId))
            result.add(
                item.copy(
                    url = item.url.trim(),
                    title = item.title.trim().ifBlank {
                        if (hasUrl) ChapterUrlResolver.extractChapterLabel(item.url, "") ?: item.url
                        else item.chapterId?.let { "Глава $it" } ?: item.selectValue.orEmpty()
                    },
                    number = item.number ?: meta.number,
                    volume = item.volume ?: meta.volume,
                    isSpecial = item.isSpecial || meta.isSpecial,
                    isCurrent = isCur
                )
            )
        }
        return result
    }

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        val (_, usedSelect) = pickSourceList(snapshot)
        val clean = extractCleanList(snapshot)
        if (clean.size < 2) return null

        val curIdx = clean.indexOfFirst { it.isCurrent }
        if (curIdx < 0) return null

        // Determine ascending vs descending order lexicographically across (volume, chapterNumber)
        val numbered = clean.mapIndexedNotNull { idx, it -> it.number?.let { n -> Triple(idx, it.volume ?: 0, n) } }
        var ascendingVotes = 0
        var descendingVotes = 0
        for (i in 0 until numbered.size - 1) {
            val (_, vA, nA) = numbered[i]
            val (_, vB, nB) = numbered[i + 1]
            val cmp = when {
                vB != vA -> vB.compareTo(vA)
                else -> nB.compareTo(nA)
            }
            if (cmp > 0) ascendingVotes++ else if (cmp < 0) descendingVotes++
        }
        val isDescending = descendingVotes > ascendingVotes

        val prevItem = clean.getOrNull(if (isDescending) curIdx + 1 else curIdx - 1)
        val nextItem = clean.getOrNull(if (isDescending) curIdx - 1 else curIdx + 1)

        val prevUrl = prevItem?.url
            ?.takeIf { it.isNotBlank() && PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, it) }
        val nextUrl = nextItem?.url
            ?.takeIf { it.isNotBlank() && PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, it) }

        val prevAction = prevUrl?.let { ChapterNavAction(url = it, chapterId = prevItem.chapterId, label = prevItem.title) }
            ?: prevItem?.toNavAction()?.takeIf { it.isActionable }
        val nextAction = nextUrl?.let { ChapterNavAction(url = it, chapterId = nextItem.chapterId, label = nextItem.title) }
            ?: nextItem?.toNavAction()?.takeIf { it.isActionable }

        if (prevAction == null && nextAction == null) return null

        val currentLabel = clean[curIdx].title.takeIf { it.isNotBlank() }
        val mech = if (usedSelect) ChapterNavMechanism.SELECT_DROPDOWN else ChapterNavMechanism.TOC_LIST
        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = prevUrl,
            nextUrl = nextUrl,
            currentChapterLabel = currentLabel,
            chapterList = clean,
            strategyUsed = kind,
            confidence = 95,
            prevAction = prevAction,
            nextAction = nextAction,
            mechanism = mech,
            totalChapterCount = maxOf(snapshot.totalChapterCount, clean.size)
        )
    }
}
