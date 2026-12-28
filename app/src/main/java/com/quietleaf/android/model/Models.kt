package com.quietleaf.android.model

import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterNavAction
import com.quietleaf.android.engine.chapter.NavigationStrategyKind

enum class AppDestination(val title: String) {
    HOME("Тихий лист"),
    BROWSER("Браузер"),
    NOVEL_READER("Новеллы"),
    SETTINGS("Настройки")
}

enum class ApiProvider(
    val label: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val isAnthropic: Boolean = false,
    val suggestedModels: List<String> = emptyList()
) {
    OPENROUTER(
        label = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "google/gemini-2.5-flash"
    ),
    DEEPSEEK(
        label = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1/chat/completions",
        defaultModel = "deepseek-chat"
    ),
    GEMINI(
        label = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        defaultModel = "gemini-2.5-flash"
    ),
    OPENAI(
        label = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o-mini"
    ),
    CLAUDE(
        label = "Claude",
        defaultBaseUrl = "https://api.anthropic.com/v1/messages",
        defaultModel = "claude-sonnet-4-20250514",
        isAnthropic = true
    ),
    CUSTOM(
        label = "Свой URL",
        defaultBaseUrl = "",
        defaultModel = ""
    )
}

data class ApiProfile(
    val provider: ApiProvider,
    val baseUrl: String = provider.defaultBaseUrl,
    val apiKey: String = "",
    val model: String = provider.defaultModel
)

enum class LibraryKind(val label: String) {
    NOVEL("Новелла")
}

data class LibraryEntry(
    val url: String,
    val title: String,
    val kind: LibraryKind,
    val isFavorite: Boolean = false,
    val isBookmarked: Boolean = false,
    val scrollIndex: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

data class SavedReadingRef(
    val url: String,
    val title: String,
    val kind: LibraryKind,
    val scrollIndex: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

enum class GlossaryCategory(val label: String) {
    CHARACTER("Имя"),
    PLACE("Место"),
    TERM("Термин")
}

data class GlossaryEntry(
    val source: String,
    val target: String,
    val category: GlossaryCategory = GlossaryCategory.TERM
)

enum class AppThemeMode(val label: String) {
    LIGHT("Светлая"),
    DARK("Тёмная"),
    SYSTEM("Система")
}

enum class NovelViewMode(val label: String) {
    TRANSLATED("Перевод"),
    BILINGUAL("Билингва"),
    ORIGINAL("Оригинал")
}

enum class NovelThemeTint(val label: String) {
    AUTO("Авто"),
    DARK("Тёмная"),
    SEPIA("Сепия"),
    LIGHT("Светлая")
}

data class NovelParagraph(
    val index: Int,
    val original: String,
    val translated: String? = null,
    val imageUrl: String? = null
) {
    val isImage: Boolean get() = !imageUrl.isNullOrBlank()
}

data class NovelChapterSession(
    val title: String,
    val translatedTitle: String? = null,
    val sourceUrl: String,
    val siteHost: String,
    val paragraphs: List<NovelParagraph>,
    val prevChapterUrl: String? = null,
    val nextChapterUrl: String? = null,
    val prevAction: ChapterNavAction? = null,
    val nextAction: ChapterNavAction? = null,
    val initialScrollIndex: Int = 0,
    val currentChapterLabel: String? = null,
    val chapterList: List<ChapterListItem> = emptyList(),
    val navigationStrategy: NavigationStrategyKind = NavigationStrategyKind.MANUAL_FALLBACK,
    val translationLanguage: String? = null
) {
    fun forTranslationLanguage(language: String): NovelChapterSession {
        if (translationLanguage == language) return this
        return copy(
            translationLanguage = language,
            translatedTitle = null,
            paragraphs = paragraphs.map { it.copy(translated = null) }
        )
    }
}

data class ChatSession(
    val id: String,
    val title: String,
    val url: String = "",
    val kind: String = "web",
    val updatedAt: Long = System.currentTimeMillis(),
    val scrollX: Int = 0,
    val scrollY: Int = 0,
    val readingIndex: Int = -1,
    val history: String = "",
    val browserPage: String = ""
)

data class AppSettings(
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val apiProvider: ApiProvider = ApiProvider.OPENROUTER,
    val apiBaseUrl: String = ApiProvider.OPENROUTER.defaultBaseUrl,
    val apiKey: String = "",
    val apiModel: String = ApiProvider.OPENROUTER.defaultModel,
    val apiProfiles: Map<ApiProvider, ApiProfile> = emptyMap(),
    val sourceLang: String = "Авто",
    val targetLang: String = "Русский",
    val glossaryText: String = "",
    val novelFontSizeSp: Int = 18,
    val novelLineHeightMul: Float = 1.65f,
    val novelViewMode: NovelViewMode = NovelViewMode.TRANSLATED,
    val novelTint: NovelThemeTint = NovelThemeTint.AUTO,
    val autoCleanCacheMb: Int = 120,
    val screenSecurityEnabled: Boolean = false,
    val allowInsecureLocalHttp: Boolean = false,
    val lastUrl: String = "https://www.google.com"
) {
    fun profileFor(provider: ApiProvider): ApiProfile =
        apiProfiles[provider] ?: if (provider == apiProvider && apiKey.isNotBlank()) {
            ApiProfile(
                provider = provider,
                baseUrl = apiBaseUrl.ifBlank { provider.defaultBaseUrl },
                apiKey = apiKey,
                model = apiModel.ifBlank { provider.defaultModel }
            )
        } else {
            ApiProfile(provider)
        }

    fun effectiveTextProfile(): ApiProfile = profileFor(apiProvider)
}
