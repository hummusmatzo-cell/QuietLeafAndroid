package com.quietleaf.android.engine.chapter

import com.quietleaf.android.engine.PageContentClassifier

interface ChapterNavigationStrategy {
    val kind: NavigationStrategyKind
    fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult?
}

/**
 * Strategy A — Universal HTML DOM & JS/SPA Button Analysis.
 * Evaluates explicit rel/aria/title/text/class signals across anchors AND JS/SPA
 * navigation buttons (`clickSelector`), rejecting cross-origin links, messenger
 * links, and in-chapter page pagination.
 */
object ExplicitDomLinkStrategy : ChapterNavigationStrategy {
    override val kind: NavigationStrategyKind = NavigationStrategyKind.EXPLICIT_DOM_LINKS

    private val strongPrevRegex = Regex(
        """(previous\s+chapter|prev\s+chapter|chapter\s+prev|предыдущ\p{L}*\s+глав\p{L}*|пред\.?\s*глав\p{L}*|prev[-_]?chap|chap[-_]?prev|prev[-_]?ch(?:\b|[^a-z])|ch[-_]?prev|j_prev_chapter|prevchapter|이전화|前話|前へ|上一[章话話回])""",
        RegexOption.IGNORE_CASE
    )
    private val strongNextRegex = Regex(
        """(next\s+chapter|chapter\s+next|следующ\p{L}*\s+глав\p{L}*|след\.?\s*глав\p{L}*|next[-_]?chap|chap[-_]?next|next[-_]?ch(?:\b|[^a-z])|ch[-_]?next|j_next_chapter|nextchapter|다음화|次話|次へ|下一[章话話回])""",
        RegexOption.IGNORE_CASE
    )
    private val generalPrevRegex = Regex(
        """(?:^|[^a-zA-Z])prev(?:ious|btn|link|chap|ch|ep|nav|item|_|-|$|(?=[A-Z]))|(?:go|btn|nav|reader|icon)[-_]?prev|предыдущ\p{L}*|(?:^|[^\p{L}])пред\.?(?:$|[^\p{L}])|назад|이전|(?:chevron|arrow|angle|caret|icon)[-_]?left|(?:^|\s)(?:←|«|‹|❮)(?:\s|$)""",
        RegexOption.IGNORE_CASE
    )
    private val generalNextRegex = Regex(
        """(?:^|[^a-zA-Z])next(?:btn|link|chap|ch|ep|nav|item|_|-|$|(?=[A-Z]))|(?:go|btn|nav|reader|icon)[-_]?next|следующ\p{L}*|(?:^|[^\p{L}])след\.?(?:$|[^\p{L}])|впер[её]д|дальше|далее|다음|(?:chevron|arrow|angle|caret|icon)[-_]?right|(?:^|\s)(?:→|»|›|❯)(?:\s|$)""",
        RegexOption.IGNORE_CASE
    )

    override fun resolve(snapshot: PageNavSnapshot): ChapterNavigationResult? {
        if (snapshot.domLinks.isEmpty()) return null

        var bestPrev: ChapterNavAction? = null
        var bestPrevScore = 0
        var bestNext: ChapterNavAction? = null
        var bestNextScore = 0

        for (link in snapshot.domLinks) {
            val hasUrl = link.url.isNotBlank()
            val hasJsClick = link.clickSelector.isNotBlank()
            if (!hasUrl && !hasJsClick) continue

            if (hasUrl && !PageContentClassifier.isSameOriginChapterCandidate(snapshot.url, link.url)) continue
            if (ChapterUrlResolver.isInChapterPaginationLink(snapshot.url, link.url, link.text, link.cssMeta)) continue

            val rel = link.rel.trim().lowercase()
            val textTrim = link.text.trim()
            val combined = buildString {
                append(link.text).append(' ')
                append(link.ariaLabel).append(' ')
                append(link.title).append(' ')
                append(link.cssMeta)
            }.trim()
            if (combined.length > 260 && rel != "prev" && rel != "next") continue

            var prevScore = scoreLink(rel, "prev", combined, strongPrevRegex, generalPrevRegex)
            var nextScore = scoreLink(rel, "next", combined, strongNextRegex, generalNextRegex)
            if (textTrim == "<") prevScore = maxOf(prevScore, 40)
            if (textTrim == ">") nextScore = maxOf(nextScore, 40)
            if (hasUrl && prevScore > 0) prevScore += 10
            if (hasUrl && nextScore > 0) nextScore += 10

            val action = if (hasUrl) {
                ChapterNavAction(
                    url = link.url,
                    chapterId = link.chapterId.ifBlank { null },
                    label = link.text.ifBlank { link.ariaLabel.ifBlank { null } }
                )
            } else {
                ChapterNavAction(
                    clickSelector = link.clickSelector,
                    chapterId = link.chapterId.ifBlank { null },
                    label = link.text.ifBlank { link.ariaLabel.ifBlank { null } }
                )
            }

            if (prevScore > bestPrevScore && prevScore >= nextScore) {
                bestPrevScore = prevScore
                bestPrev = action
            }
            if (nextScore > bestNextScore && nextScore >= prevScore) {
                bestNextScore = nextScore
                bestNext = action
            }
        }

        if (bestPrev == null && bestNext == null) return null
        val usesJs = (bestPrev != null && bestPrev.url.isNullOrBlank()) ||
            (bestNext != null && bestNext.url.isNullOrBlank())
        val confidence = if (maxOf(bestPrevScore, bestNextScore) >= 80) 90 else 80
        return ChapterNavigationResult(
            currentUrl = snapshot.url,
            prevUrl = bestPrev?.url,
            nextUrl = bestNext?.url,
            strategyUsed = kind,
            confidence = confidence,
            prevAction = bestPrev,
            nextAction = bestNext,
            mechanism = if (usesJs) ChapterNavMechanism.JS_CLICK_ACTION else ChapterNavMechanism.URL_LINK
        )
    }

    private fun scoreLink(
        rel: String,
        targetRel: String,
        combined: String,
        strongRegex: Regex,
        generalRegex: Regex
    ): Int {
        var score = 0
        if (rel == targetRel) score += 90
        if (strongRegex.containsMatchIn(combined)) score += 85
        else if (generalRegex.containsMatchIn(combined)) score += 50
        if (combined.contains("chapter", ignoreCase = true) ||
            combined.contains("глав", ignoreCase = true) ||
            combined.contains("episode", ignoreCase = true) ||
            combined.contains("chap", ignoreCase = true)
        ) {
            score += 15
        }
        return score
    }
}
