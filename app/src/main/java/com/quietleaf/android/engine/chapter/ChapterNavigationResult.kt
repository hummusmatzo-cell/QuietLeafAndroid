package com.quietleaf.android.engine.chapter

enum class NavigationStrategyKind(val label: String) {
    CHAPTER_LIST("Список глав"),
    EXPLICIT_DOM_LINKS("Ссылки на странице"),
    SITE_ADAPTER("Адаптер сайта"),
    URL_PATTERN("Шаблон URL"),
    MANUAL_FALLBACK("Ручной выбор")
}

enum class ChapterNavMechanism(val label: String) {
    URL_LINK("Ссылки"),
    SELECT_DROPDOWN("Выпадающий список"),
    TOC_LIST("Оглавление"),
    JS_CLICK_ACTION("JS / SPA кнопка"),
    URL_PATTERN("Шаблон URL"),
    SITE_ADAPTER("Адаптер сайта"),
    MANUAL("Ручной выбор")
}

/**
 * Unified actionable chapter switch command for Novel Reader.
 * Supports direct HTTP(S) URLs, native `<select>` option values (including numeric IDs),
 * and JS/SPA click selectors without inventing unverified URLs.
 */
data class ChapterNavAction(
    val url: String? = null,
    val selectSelector: String? = null,
    val selectValue: String? = null,
    val clickSelector: String? = null,
    val chapterId: String? = null,
    val label: String? = null
) {
    val isActionable: Boolean
        get() = !url.isNullOrBlank() ||
            (!selectSelector.isNullOrBlank() && !selectValue.isNullOrBlank()) ||
            !clickSelector.isNullOrBlank()
}

data class ChapterListItem(
    val url: String,
    val title: String,
    val number: Double? = null,
    val isCurrent: Boolean = false,
    val volume: Int? = null,
    val chapterId: String? = null,
    val selectValue: String? = null,
    val selectSelector: String? = null,
    val clickSelector: String? = null,
    val isSpecial: Boolean = false
) {
    fun toNavAction(): ChapterNavAction = ChapterNavAction(
        url = url.trim().takeIf { it.isNotBlank() },
        selectSelector = selectSelector?.takeIf { it.isNotBlank() },
        selectValue = selectValue?.takeIf { it.isNotBlank() },
        clickSelector = clickSelector?.takeIf { it.isNotBlank() },
        chapterId = chapterId?.takeIf { it.isNotBlank() },
        label = title.takeIf { it.isNotBlank() }
    )

    fun stableKey(): String = when {
        url.isNotBlank() -> "u:$url"
        !selectSelector.isNullOrBlank() && !selectValue.isNullOrBlank() -> "s:$selectSelector:$selectValue"
        !chapterId.isNullOrBlank() -> "id:$chapterId:$title"
        !clickSelector.isNullOrBlank() -> "c:$clickSelector"
        else -> "t:$volume:$number:$title"
    }
}

data class DomLinkCandidate(
    val url: String,
    val text: String = "",
    val rel: String = "",
    val ariaLabel: String = "",
    val title: String = "",
    val cssMeta: String = "",
    val clickSelector: String = "",
    val chapterId: String = ""
)

data class PageNavSnapshot(
    val url: String,
    val title: String = "",
    val domLinks: List<DomLinkCandidate> = emptyList(),
    val selectOptions: List<ChapterListItem> = emptyList(),
    val tocLinks: List<ChapterListItem> = emptyList(),
    val domVersion: Long = 0L,
    val totalChapterCount: Int = 0
)

data class ChapterNavigationResult(
    val currentUrl: String,
    val prevUrl: String? = null,
    val nextUrl: String? = null,
    val currentChapterLabel: String? = null,
    val chapterList: List<ChapterListItem> = emptyList(),
    val strategyUsed: NavigationStrategyKind = NavigationStrategyKind.MANUAL_FALLBACK,
    val confidence: Int = 0,
    val unverifiedPrevCandidate: String? = null,
    val unverifiedNextCandidate: String? = null,
    val prevAction: ChapterNavAction? = null,
    val nextAction: ChapterNavAction? = null,
    val mechanism: ChapterNavMechanism = ChapterNavMechanism.MANUAL,
    val totalChapterCount: Int = 0
)
