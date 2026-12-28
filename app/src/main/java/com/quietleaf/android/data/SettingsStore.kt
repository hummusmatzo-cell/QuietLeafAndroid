package com.quietleaf.android.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.model.ApiProfile
import com.quietleaf.android.model.ApiProfileManager
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.AppThemeMode
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryEntry
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.NovelThemeTint
import com.quietleaf.android.model.NovelViewMode
import com.quietleaf.android.model.SavedReadingRef
import com.quietleaf.android.security.SecureKeyStore
import com.quietleaf.android.security.SecurityGuard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.qlDataStore by preferencesDataStore(name = "quiet_leaf_settings")

class SettingsStore(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val API_PROVIDER = stringPreferencesKey("api_provider")
        val LEGACY_PROFILES_MIGRATED_V2 = booleanPreferencesKey("legacy_profiles_migrated_v2")
        val LEGACY_CUSTOM_OLLAMA_CLEARED_V3 = booleanPreferencesKey("legacy_custom_ollama_cleared_v3")
        val API_BASE_URL = stringPreferencesKey("api_base_url")
        val API_KEY = stringPreferencesKey("api_key")
        val API_MODEL = stringPreferencesKey("api_model")
        val SOURCE_LANG = stringPreferencesKey("source_lang")
        val TARGET_LANG = stringPreferencesKey("target_lang")
        val GLOSSARY_TEXT = stringPreferencesKey("glossary_text")
        val NOVEL_FONT_SIZE = intPreferencesKey("novel_font_size")
        val NOVEL_VIEW_MODE = stringPreferencesKey("novel_view_mode")
        val NOVEL_TINT = stringPreferencesKey("novel_tint")
        val AUTO_CACHE_MB = intPreferencesKey("auto_cache_mb")
        val SCREEN_SECURITY = booleanPreferencesKey("screen_security")
        val ALLOW_INSECURE_LOCAL_HTTP = booleanPreferencesKey("allow_insecure_local_http")
        val READING_PROGRESS = stringPreferencesKey("reading_progress_v1")
        val LAST_NOVEL_SESSION = stringPreferencesKey("last_novel_session_v1")
        val LEGACY_LAST_MANGA_SESSION = stringPreferencesKey("last_manga_session_v1")
        val LIBRARY_V1 = stringPreferencesKey("library_v1")
        val LAST_URL = stringPreferencesKey("last_url")
        val RECENT_URLS = stringPreferencesKey("recent_urls")
        val CHAT_SESSIONS = stringPreferencesKey("chat_sessions_v1")

        fun profileUrl(p: ApiProvider) = stringPreferencesKey("profile_url_${p.name.lowercase()}")
        fun profileKey(p: ApiProvider) = stringPreferencesKey("profile_key_${p.name.lowercase()}")
        fun profileModel(p: ApiProvider) = stringPreferencesKey("profile_model_${p.name.lowercase()}")
    }

    val settingsFlow: Flow<AppSettings> = context.qlDataStore.data.map { prefs ->
        val rawThemeMode = prefs[Keys.THEME_MODE]
        val themeMode = if (!rawThemeMode.isNullOrBlank()) {
            runCatching { AppThemeMode.valueOf(rawThemeMode) }.getOrDefault(AppThemeMode.DARK)
        } else {
            if (prefs[Keys.DARK_THEME] ?: true) AppThemeMode.DARK else AppThemeMode.LIGHT
        }
        val providerName = prefs[Keys.API_PROVIDER] ?: ApiProvider.OPENROUTER.name
        val provider = runCatching { ApiProvider.valueOf(providerName) }.getOrDefault(ApiProvider.OPENROUTER)
        val viewModeName = prefs[Keys.NOVEL_VIEW_MODE] ?: NovelViewMode.TRANSLATED.name
        val viewMode = runCatching { NovelViewMode.valueOf(viewModeName) }.getOrDefault(NovelViewMode.TRANSLATED)
        val tintName = prefs[Keys.NOVEL_TINT] ?: NovelThemeTint.AUTO.name
        val tint = runCatching { NovelThemeTint.valueOf(tintName) }.getOrDefault(NovelThemeTint.AUTO)
        val savedLastUrl = "https://www.google.com"
        val legacyMigrated = prefs[Keys.LEGACY_PROFILES_MIGRATED_V2] == true
        val legacyCustomOllamaCleared = prefs[Keys.LEGACY_CUSTOM_OLLAMA_CLEARED_V3] == true
        val allowInsecureLocalHttp = prefs[Keys.ALLOW_INSECURE_LOCAL_HTTP] ?: false
        val rawSlots = ApiProvider.entries.associateWith { prov ->
            ApiProfileManager.RawProviderSlot(
                baseUrl = prefs[Keys.profileUrl(prov)],
                apiKey = SecureKeyStore.decrypt(prefs[Keys.profileKey(prov)].orEmpty()),
                model = prefs[Keys.profileModel(prov)]
            )
        }
        val legacyKeyPlain = if (!legacyMigrated) {
            SecureKeyStore.decrypt(prefs[Keys.API_KEY].orEmpty())
        } else {
            null
        }
        val profiles = ApiProfileManager.resolveAllProfiles(
            activeProvider = provider,
            stored = rawSlots,
            legacyMigrated = legacyMigrated,
            legacyUrl = if (!legacyMigrated) prefs[Keys.API_BASE_URL] else null,
            legacyKey = legacyKeyPlain,
            legacyModel = if (!legacyMigrated) prefs[Keys.API_MODEL] else null,
            legacyCustomOllamaCleared = legacyCustomOllamaCleared,
            allowInsecureLocalHttp = allowInsecureLocalHttp
        )
        val activeProfile = profiles[provider] ?: ApiProfile(provider)
        AppSettings(
            themeMode = themeMode,
            apiProvider = provider,
            apiBaseUrl = activeProfile.baseUrl,
            apiKey = activeProfile.apiKey,
            apiModel = activeProfile.model,
            apiProfiles = profiles,
            sourceLang = prefs[Keys.SOURCE_LANG]?.takeIf { it.isNotBlank() } ?: "Авто",
            targetLang = prefs[Keys.TARGET_LANG]?.takeIf { it.isNotBlank() } ?: "Русский",
            glossaryText = prefs[Keys.GLOSSARY_TEXT].orEmpty(),
            novelFontSizeSp = (prefs[Keys.NOVEL_FONT_SIZE] ?: 18).coerceIn(14, 26),
            novelViewMode = viewMode,
            novelTint = tint,
            autoCleanCacheMb = (prefs[Keys.AUTO_CACHE_MB] ?: 120).coerceIn(30, 1000),
            screenSecurityEnabled = prefs[Keys.SCREEN_SECURITY] ?: false,
            allowInsecureLocalHttp = allowInsecureLocalHttp,
            lastUrl = savedLastUrl
        )
    }

    val chatSessionsFlow: Flow<List<ChatSession>> = context.qlDataStore.data.map { prefs ->
        parseSessions(prefs[Keys.CHAT_SESSIONS].orEmpty(), prefs[Keys.RECENT_URLS].orEmpty())
    }

    val libraryFlow: Flow<List<LibraryEntry>> = context.qlDataStore.data.map { prefs ->
        parseLibrary(prefs[Keys.LIBRARY_V1].orEmpty())
    }

    val lastNovelSessionFlow: Flow<SavedReadingRef?> = context.qlDataStore.data.map { prefs ->
        parseSavedRef(prefs[Keys.LAST_NOVEL_SESSION].orEmpty())
    }

    suspend fun saveLastReadingSession(ref: SavedReadingRef) {
        val cleanUrl = ref.url.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty() || ref.kind != LibraryKind.NOVEL) return
        context.qlDataStore.edit { prefs ->
            prefs[Keys.LAST_NOVEL_SESSION] = encodeSavedRef(ref.copy(url = cleanUrl))
        }
    }

    suspend fun updateLastReadingProgress(sourceUrl: String, index: Int) {
        val cleanUrl = sourceUrl.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty() || index < 0) return
        context.qlDataStore.edit { prefs ->
            parseSavedRef(prefs[Keys.LAST_NOVEL_SESSION].orEmpty())?.let { ref ->
                if (ref.url == cleanUrl) {
                    prefs[Keys.LAST_NOVEL_SESSION] = encodeSavedRef(ref.copy(scrollIndex = index))
                }
            }
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.qlDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
            prefs[Keys.DARK_THEME] = (mode != AppThemeMode.LIGHT)
        }
    }

    suspend fun migratePlaintextApiKeyIfNeeded() {
        context.qlDataStore.edit { prefs ->
            val activeName = prefs[Keys.API_PROVIDER] ?: ApiProvider.OPENROUTER.name
            val activeProvider = runCatching { ApiProvider.valueOf(activeName) }.getOrDefault(ApiProvider.OPENROUTER)
            val alreadyMigrated = prefs[Keys.LEGACY_PROFILES_MIGRATED_V2] == true
            var legacyKeyMigrationFailed = false

            if (!alreadyMigrated) {
                val legacyUrl = prefs[Keys.API_BASE_URL]?.trim().orEmpty()
                val legacyUrlPoisoned = legacyUrl.isNotEmpty() &&
                    ApiProfileManager.isOtherBuiltInProviderUrl(activeProvider, legacyUrl)
                val legacyRaw = prefs[Keys.API_KEY].orEmpty()
                val activeKeySlot = Keys.profileKey(activeProvider)
                if (!legacyUrlPoisoned && legacyRaw.isNotBlank() && prefs[activeKeySlot].isNullOrBlank()) {
                    val plain = SecureKeyStore.decrypt(legacyRaw)
                    if (plain.isNotBlank()) {
                        SecureKeyStore.encryptResult(plain)
                            .onSuccess { enc -> prefs[activeKeySlot] = enc }
                            .onFailure { legacyKeyMigrationFailed = true }
                    }
                }
                val skipLegacyOllamaUrl = activeProvider == ApiProvider.CUSTOM &&
                    ApiProfileManager.isLegacyDefaultCustomOllamaUrl(legacyUrl)
                if (!legacyUrlPoisoned && !skipLegacyOllamaUrl && legacyUrl.isNotBlank() && prefs[Keys.profileUrl(activeProvider)].isNullOrBlank()) {
                    prefs[Keys.profileUrl(activeProvider)] = legacyUrl
                }
                val legacyModel = prefs[Keys.API_MODEL]?.trim().orEmpty()
                if (legacyModel.isNotBlank() &&
                    !ApiProfileManager.isCrossProviderModel(activeProvider, legacyModel) &&
                    prefs[Keys.profileModel(activeProvider)].isNullOrBlank()
                ) {
                    prefs[Keys.profileModel(activeProvider)] = legacyModel
                }
            }

            // Self-heal any poisoned URL/model slots and upgrade plaintext / enc_v1 -> enc_v2
            for (prov in ApiProvider.entries) {
                val urlSlot = Keys.profileUrl(prov)
                val storedUrl = prefs[urlSlot]?.trim().orEmpty()
                if (storedUrl.isNotEmpty() && ApiProfileManager.isOtherBuiltInProviderUrl(prov, storedUrl)) {
                    prefs[urlSlot] = prov.defaultBaseUrl
                }
                val modelSlot = Keys.profileModel(prov)
                val storedModel = prefs[modelSlot]?.trim().orEmpty()
                if (storedModel.isNotEmpty() && ApiProfileManager.isCrossProviderModel(prov, storedModel)) {
                    prefs[modelSlot] = prov.defaultModel
                }
                val keySlot = Keys.profileKey(prov)
                val raw = prefs[keySlot].orEmpty()
                if (raw.isNotBlank() && !SecureKeyStore.isCurrentFormat(raw)) {
                    val plain = SecureKeyStore.decrypt(raw)
                    if (plain.isNotBlank()) {
                        SecureKeyStore.encryptResult(plain).onSuccess { enc ->
                            prefs[keySlot] = enc
                        }
                    }
                }
            }

            // Only drop legacy key and mark migration complete when encryption succeeded,
            // so a transient Keystore failure never causes permanent API key loss.
            if (!legacyKeyMigrationFailed) {
                prefs.remove(Keys.API_KEY)
                prefs.remove(Keys.API_BASE_URL)
                prefs.remove(Keys.API_MODEL)
                prefs[Keys.LEGACY_PROFILES_MIGRATED_V2] = true
            }

            if (prefs[Keys.LEGACY_CUSTOM_OLLAMA_CLEARED_V3] != true) {
                val customKeyRaw = prefs[Keys.profileKey(ApiProvider.CUSTOM)].orEmpty()
                val customKeyPlain = if (customKeyRaw.isNotBlank()) SecureKeyStore.decrypt(customKeyRaw) else ""
                val allowLocal = prefs[Keys.ALLOW_INSECURE_LOCAL_HTTP] ?: false
                if (ApiProfileManager.isLegacyDefaultCustomOllamaUrl(prefs[Keys.profileUrl(ApiProvider.CUSTOM)]) &&
                    (customKeyPlain.isBlank() || !allowLocal)
                ) {
                    prefs.remove(Keys.profileUrl(ApiProvider.CUSTOM))
                }
                if (ApiProfileManager.isLegacyDefaultCustomOllamaModel(prefs[Keys.profileModel(ApiProvider.CUSTOM)]) &&
                    customKeyPlain.isBlank()
                ) {
                    prefs.remove(Keys.profileModel(ApiProvider.CUSTOM))
                }
                prefs[Keys.LEGACY_CUSTOM_OLLAMA_CLEARED_V3] = true
            }
        }
    }

    suspend fun setScreenSecurity(enabled: Boolean) {
        context.qlDataStore.edit { it[Keys.SCREEN_SECURITY] = enabled }
    }

    suspend fun setAllowInsecureLocalHttp(enabled: Boolean) {
        context.qlDataStore.edit { it[Keys.ALLOW_INSECURE_LOCAL_HTTP] = enabled }
    }

    suspend fun setAutoCleanCacheMb(mb: Int) {
        context.qlDataStore.edit { it[Keys.AUTO_CACHE_MB] = mb.coerceIn(30, 1000) }
    }

    suspend fun saveReadingProgress(sourceUrl: String, index: Int) {
        val cleanUrl = sourceUrl.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty() || index < 0) return
        context.qlDataStore.edit { prefs ->
            val current = parseProgressMap(prefs[Keys.READING_PROGRESS].orEmpty())
            val next = LinkedHashMap<String, Int>()
            next[cleanUrl] = index
            for ((k, v) in current) {
                if (k != cleanUrl && next.size < 30) next[k] = v
            }
            prefs[Keys.READING_PROGRESS] = next.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        }
    }

    suspend fun persistReadingProgressAtomic(sourceUrl: String, index: Int) {
        val cleanUrl = sourceUrl.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty() || index < 0) return
        context.qlDataStore.edit { prefs ->
            val current = parseProgressMap(prefs[Keys.READING_PROGRESS].orEmpty())
            val next = LinkedHashMap<String, Int>()
            next[cleanUrl] = index
            for ((k, v) in current) {
                if (k != cleanUrl && next.size < 30) next[k] = v
            }
            prefs[Keys.READING_PROGRESS] = next.entries.joinToString("\n") { "${it.key}\t${it.value}" }

            parseSavedRef(prefs[Keys.LAST_NOVEL_SESSION].orEmpty())?.let { ref ->
                if (ref.url == cleanUrl) {
                    prefs[Keys.LAST_NOVEL_SESSION] = encodeSavedRef(ref.copy(scrollIndex = index))
                }
            }

            val libCurrent = parseLibrary(prefs[Keys.LIBRARY_V1].orEmpty())
            if (libCurrent.any { it.url == cleanUrl }) {
                val now = System.currentTimeMillis()
                val updated = libCurrent.map { entry ->
                    if (entry.url == cleanUrl) entry.copy(scrollIndex = index, updatedAt = now) else entry
                }
                prefs[Keys.LIBRARY_V1] = encodeLibrary(updated)
            }
        }
    }

    suspend fun getReadingProgress(sourceUrl: String): Int {
        val cleanUrl = sourceUrl.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty()) return 0
        val raw = runCatching { context.qlDataStore.data.first()[Keys.READING_PROGRESS].orEmpty() }.getOrDefault("")
        return parseProgressMap(raw)[cleanUrl] ?: 0
    }

    private fun parseProgressMap(raw: String): Map<String, Int> {
        if (raw.isBlank()) return emptyMap()
        val out = linkedMapOf<String, Int>()
        for (line in raw.lines()) {
            val sep = line.lastIndexOf('\t')
            if (sep <= 0) continue
            val url = line.substring(0, sep)
            val idx = line.substring(sep + 1).toIntOrNull() ?: continue
            if (idx >= 0) out[url] = idx
        }
        return out
    }

    suspend fun clearHistoryOnly() {
        context.qlDataStore.edit { prefs ->
            prefs.remove(Keys.CHAT_SESSIONS)
            prefs.remove(Keys.RECENT_URLS)
        }
    }

    suspend fun clearAllChats() {
        context.qlDataStore.edit { prefs ->
            prefs.remove(Keys.CHAT_SESSIONS)
            prefs.remove(Keys.RECENT_URLS)
            prefs.remove(Keys.READING_PROGRESS)
            prefs.remove(Keys.LAST_NOVEL_SESSION)
            prefs.remove(Keys.LEGACY_LAST_MANGA_SESSION)
            prefs[Keys.LAST_URL] = "https://www.google.com"
        }
    }

    suspend fun setApiProvider(provider: ApiProvider) {
        context.qlDataStore.edit { prefs ->
            prefs[Keys.API_PROVIDER] = provider.name
            prefs[Keys.LEGACY_PROFILES_MIGRATED_V2] = true
        }
    }

    suspend fun setApiConfig(
        provider: ApiProvider,
        baseUrl: String,
        apiKey: String,
        model: String
    ): Result<Unit> {
        val cleanUrl = baseUrl.trim()
        val cleanModel = model.trim()
        ApiProfileManager.validateCombination(provider, cleanUrl, cleanModel)?.let { errMsg ->
            return Result.failure(IllegalArgumentException(errMsg))
        }
        val encRes = SecureKeyStore.encryptResult(apiKey.trim())
        if (encRes.isFailure) {
            return Result.failure(encRes.exceptionOrNull() ?: IllegalStateException("Ошибка шифрования API-ключа"))
        }
        val encryptedKey = encRes.getOrThrow()
        context.qlDataStore.edit { prefs ->
            // Write strictly to the target provider's isolated slot (never to legacy shared keys)
            prefs[Keys.profileUrl(provider)] = cleanUrl
            prefs[Keys.profileKey(provider)] = encryptedKey
            prefs[Keys.profileModel(provider)] = cleanModel
            prefs.remove(Keys.API_BASE_URL)
            prefs.remove(Keys.API_KEY)
            prefs.remove(Keys.API_MODEL)
            prefs[Keys.LEGACY_PROFILES_MIGRATED_V2] = true
            if (provider == ApiProvider.CUSTOM) {
                prefs[Keys.LEGACY_CUSTOM_OLLAMA_CLEARED_V3] = true
            }
        }
        return Result.success(Unit)
    }

    suspend fun upsertLibraryEntry(entry: LibraryEntry) {
        val cleanUrl = entry.url.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty()) return
        val cleanTitle = entry.title.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { cleanUrl }
        context.qlDataStore.edit { prefs ->
            val current = parseLibrary(prefs[Keys.LIBRARY_V1].orEmpty())
            val prev = current.firstOrNull { it.url == cleanUrl }
            val merged = LibraryEntry(
                url = cleanUrl,
                title = cleanTitle,
                kind = entry.kind,
                isFavorite = entry.isFavorite || (prev?.isFavorite == true),
                isBookmarked = entry.isBookmarked || (prev?.isBookmarked == true),
                scrollIndex = if (entry.scrollIndex > 0) entry.scrollIndex else (prev?.scrollIndex ?: 0),
                updatedAt = System.currentTimeMillis()
            )
            val updated = (listOf(merged) + current.filterNot { it.url == cleanUrl }).take(60)
            prefs[Keys.LIBRARY_V1] = encodeLibrary(updated)
        }
    }

    suspend fun toggleLibraryFavorite(url: String, title: String, kind: LibraryKind) {
        val cleanUrl = url.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty()) return
        val cleanTitle = title.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { cleanUrl }
        context.qlDataStore.edit { prefs ->
            val current = parseLibrary(prefs[Keys.LIBRARY_V1].orEmpty())
            val prev = current.firstOrNull { it.url == cleanUrl }
            val next = LibraryEntry(
                url = cleanUrl,
                title = cleanTitle,
                kind = kind,
                isFavorite = !(prev?.isFavorite ?: false),
                isBookmarked = prev?.isBookmarked ?: false,
                scrollIndex = prev?.scrollIndex ?: 0,
                updatedAt = System.currentTimeMillis()
            )
            val updated = (listOf(next) + current.filterNot { it.url == cleanUrl }).take(60)
            prefs[Keys.LIBRARY_V1] = encodeLibrary(updated)
        }
    }

    suspend fun toggleLibraryBookmark(url: String, title: String, kind: LibraryKind) {
        val cleanUrl = url.replace('\t', ' ').replace('\n', ' ').trim()
        if (cleanUrl.isEmpty()) return
        val cleanTitle = title.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { cleanUrl }
        context.qlDataStore.edit { prefs ->
            val current = parseLibrary(prefs[Keys.LIBRARY_V1].orEmpty())
            val prev = current.firstOrNull { it.url == cleanUrl }
            val next = LibraryEntry(
                url = cleanUrl,
                title = cleanTitle,
                kind = kind,
                isFavorite = prev?.isFavorite ?: false,
                isBookmarked = !(prev?.isBookmarked ?: false),
                scrollIndex = prev?.scrollIndex ?: 0,
                updatedAt = System.currentTimeMillis()
            )
            val updated = (listOf(next) + current.filterNot { it.url == cleanUrl }).take(60)
            prefs[Keys.LIBRARY_V1] = encodeLibrary(updated)
        }
    }

    suspend fun removeLibraryEntry(url: String) {
        context.qlDataStore.edit { prefs ->
            val current = parseLibrary(prefs[Keys.LIBRARY_V1].orEmpty())
            prefs[Keys.LIBRARY_V1] = encodeLibrary(current.filterNot { it.url == url })
        }
    }

    private fun parseLibrary(raw: String): List<LibraryEntry> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 6) return@mapNotNull null
            val url = parts[0].trim()
            if (url.isEmpty()) return@mapNotNull null
            if (parts[2] == "MANGA") return@mapNotNull null
            val kind = runCatching { LibraryKind.valueOf(parts[2]) }.getOrDefault(LibraryKind.NOVEL)
            LibraryEntry(
                url = url,
                title = parts[1].ifBlank { url },
                kind = kind,
                isFavorite = parts[3] == "1",
                isBookmarked = parts[4] == "1",
                scrollIndex = parts[5].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                updatedAt = parts.getOrNull(6)?.toLongOrNull() ?: 0L
            )
        }
    }

    private fun encodeLibrary(entries: List<LibraryEntry>): String {
        return entries.joinToString("\n") { e ->
            val cleanUrl = e.url.replace('\t', ' ').replace('\n', ' ')
            val cleanTitle = e.title.replace('\t', ' ').replace('\n', ' ')
            "$cleanUrl\t$cleanTitle\t${e.kind.name}\t${if (e.isFavorite) "1" else "0"}\t${if (e.isBookmarked) "1" else "0"}\t${e.scrollIndex}\t${e.updatedAt}"
        }
    }

    suspend fun setSourceLang(lang: String) {
        context.qlDataStore.edit { it[Keys.SOURCE_LANG] = lang.trim().ifBlank { "Авто" } }
    }

    suspend fun setTargetLang(lang: String) {
        context.qlDataStore.edit { it[Keys.TARGET_LANG] = lang.trim().ifBlank { "Русский" } }
    }

    suspend fun setGlossaryText(text: String) {
        context.qlDataStore.edit { it[Keys.GLOSSARY_TEXT] = text }
    }

    suspend fun setNovelFontSize(sp: Int) {
        context.qlDataStore.edit { it[Keys.NOVEL_FONT_SIZE] = sp.coerceIn(14, 26) }
    }

    suspend fun setNovelViewMode(mode: NovelViewMode) {
        context.qlDataStore.edit { it[Keys.NOVEL_VIEW_MODE] = mode.name }
    }

    suspend fun setNovelTint(tint: NovelThemeTint) {
        context.qlDataStore.edit { it[Keys.NOVEL_TINT] = tint.name }
    }

    suspend fun upsertChat(chat: ChatSession) {
        val safeId = chat.id.replace('\t', '_').replace('\n', '_').trim()
        if (safeId.isEmpty()) return
        val safeTitle = chat.title.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { "Новый чат" }
        val safeUrl = chat.url.replace('\t', ' ').replace('\n', ' ').trim()
        val safeKind = chat.kind.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { "web" }
        val sanitized = chat.copy(
            id = safeId,
            title = safeTitle,
            url = safeUrl,
            kind = safeKind,
            browserPage = chat.browserPage.filterNot { it.isISOControl() },
            updatedAt = chat.updatedAt
        )
        context.qlDataStore.edit { prefs ->
            // History ("Недавние") MUST NOT overwrite the default browser URL or trigger navigation.
            val current = parseSessions(prefs[Keys.CHAT_SESSIONS].orEmpty(), prefs[Keys.RECENT_URLS].orEmpty())
            val updated = deduplicateChats(current, sanitized, maxSize = 30, independent = true)
            prefs[Keys.CHAT_SESSIONS] = encodeSessions(updated)
            prefs.remove(Keys.RECENT_URLS)
        }
    }

    suspend fun removeChats(idsToRemove: Set<String>) {
        if (idsToRemove.isEmpty()) return
        context.qlDataStore.edit { prefs ->
            val current = parseSessions(prefs[Keys.CHAT_SESSIONS].orEmpty(), prefs[Keys.RECENT_URLS].orEmpty())
            val kept = current.filterNot { it.id in idsToRemove }
            prefs[Keys.CHAT_SESSIONS] = encodeSessions(kept)
            prefs.remove(Keys.RECENT_URLS)
        }
    }

    private fun parseSessions(rawSessions: String, rawLegacy: String): List<ChatSession> {
        if (rawSessions.isNotBlank()) {
            return rawSessions.split("\n").mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val parts = line.split('\t')
                if (parts.size < 4) return@mapNotNull null
                val id = parts[0].trim()
                if (id.isEmpty()) return@mapNotNull null
                if (parts.size >= 5) {
                    val rawKind = parts[3].ifBlank { "web" }
                    ChatSession(
                        id = id,
                        title = parts[1].ifBlank { "Новый чат" },
                        url = parts[2],
                        kind = if (rawKind == "manga") "web" else rawKind,
                        updatedAt = parts[4].toLongOrNull() ?: 0L,
                        scrollX = parts.getOrNull(5)?.toIntOrNull() ?: 0,
                        scrollY = parts.getOrNull(6)?.toIntOrNull() ?: 0,
                        readingIndex = parts.getOrNull(7)?.toIntOrNull() ?: -1,
                        history = parts.getOrNull(8).orEmpty(),
                        browserPage = parts.getOrNull(9).orEmpty()
                    )
                } else {
                    ChatSession(
                        id = id,
                        title = parts[1].ifBlank { "Новый чат" },
                        url = parts[2],
                        kind = "web",
                        updatedAt = parts[3].toLongOrNull() ?: 0L
                    )
                }
            }
        }
        if (rawLegacy.isNotBlank()) {
            return rawLegacy.split("\n").mapNotNull { line ->
                val sep = line.indexOf('\t')
                if (sep <= 0) null
                else {
                    val title = line.substring(0, sep)
                    val url = line.substring(sep + 1)
                    ChatSession(
                        id = "legacy_${url.hashCode()}",
                        title = title,
                        url = url,
                        kind = "web",
                        updatedAt = 0L
                    )
                }
            }
        }
        return emptyList()
    }

    private fun encodeSessions(sessions: List<ChatSession>): String {
        return sessions.joinToString("\n") { s ->
            val cleanTitle = s.title.replace('\t', ' ').replace('\n', ' ')
            val cleanUrl = s.url.replace('\t', ' ').replace('\n', ' ')
            val cleanKind = s.kind.replace('\t', ' ').replace('\n', ' ')
            "${s.id}\t$cleanTitle\t$cleanUrl\t$cleanKind\t${s.updatedAt}\t${s.scrollX}\t${s.scrollY}\t${s.readingIndex}\t${s.history}\t${s.browserPage}"
        }
    }

    companion object {
        private val junkHistoryTitleRegex = Regex(
            """(код ошибки|error\s+\d{3}|access denied|not found|страница не найдена|\b404\b|403 forbidden|502 bad gateway|503 service|поиск в google)""",
            RegexOption.IGNORE_CASE
        )

        private val trackingParamRegex = Regex("""^(utm_[^=]*|fbclid|gclid|yclid)=""", RegexOption.IGNORE_CASE)

        internal fun shouldSkipHistoryEntry(title: String, url: String): Boolean {
            val trimmedUrl = url.trim()
            if (trimmedUrl.isEmpty()) return true
            if (PageContentClassifier.isSearchOrConsentUrl(trimmedUrl)) return true
            if (trimmedUrl.contains("/goto?", ignoreCase = true)) return true
            if (BrowserSessionController.detectChallengePage(trimmedUrl, title)) return true
            val trimmedTitle = title.trim()
            if (trimmedTitle.isNotEmpty() && junkHistoryTitleRegex.containsMatchIn(trimmedTitle)) return true
            return false
        }

        internal fun normalizeHistoryUrl(raw: String): String {
            val noHash = raw.trim().substringBefore('#')
            val qIdx = noHash.indexOf('?')
            val cleaned = if (qIdx < 0) {
                noHash
            } else {
                val base = noHash.substring(0, qIdx)
                val keptParams = noHash.substring(qIdx + 1)
                    .split('&')
                    .filter { it.isNotBlank() && !trackingParamRegex.containsMatchIn(it) }
                if (keptParams.isEmpty()) base else "$base?${keptParams.joinToString("&")}"
            }
            return cleaned.trimEnd('/').lowercase()
        }

        internal fun deduplicateChats(
            sessions: List<ChatSession>,
            incoming: ChatSession,
            maxSize: Int = 30,
            independent: Boolean = false
        ): List<ChatSession> {
            val incNormUrl = normalizeHistoryUrl(incoming.url)
            val incTitle = incoming.title.trim()
            val incHost = SecurityGuard.extractHost(incoming.url)
            val kept = sessions.filterNot { existing ->
                val sameId = existing.id == incoming.id
                val sameUrl = incNormUrl.isNotEmpty() && normalizeHistoryUrl(existing.url) == incNormUrl
                val sameSiteTitle = incoming.kind == existing.kind &&
                    incTitle.isNotEmpty() &&
                    !incTitle.equals("Новый чат", ignoreCase = true) &&
                    incTitle.equals(existing.title.trim(), ignoreCase = true) &&
                    incHost.isNotBlank() &&
                    PageContentClassifier.isSameSiteHost(incHost, SecurityGuard.extractHost(existing.url))
                sameId || (!independent && (sameUrl || sameSiteTitle))
            }
            return (listOf(incoming) + kept).take(maxSize)
        }

        internal fun encodeSavedRef(ref: SavedReadingRef): String {
            val cleanUrl = ref.url.replace('\t', ' ').replace('\n', ' ').trim()
            val cleanTitle = ref.title.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { cleanUrl }
            return "$cleanUrl\t$cleanTitle\t${ref.kind.name}\t${ref.scrollIndex.coerceAtLeast(0)}\t${ref.updatedAt}"
        }

        internal fun parseSavedRef(raw: String): SavedReadingRef? {
            if (raw.isBlank()) return null
            val parts = raw.split('\t')
            if (parts.size < 4) return null
            val url = parts[0].trim()
            if (url.isEmpty()) return null
            if (parts[2] == "MANGA") return null
            val kind = runCatching { LibraryKind.valueOf(parts[2]) }.getOrDefault(LibraryKind.NOVEL)
            return SavedReadingRef(
                url = url,
                title = parts[1].ifBlank { url },
                kind = kind,
                scrollIndex = parts[3].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                updatedAt = parts.getOrNull(4)?.toLongOrNull() ?: 0L
            )
        }
    }
}
