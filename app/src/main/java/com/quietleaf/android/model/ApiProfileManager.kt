package com.quietleaf.android.model

import com.quietleaf.android.security.SecurityGuard

/**
 * Pure-JVM profile isolation, one-time legacy migration, cross-provider poisoning repair,
 * and combination validation for all API providers.
 *
 * Guarantees that:
 * - Each provider owns its own independent Base URL, API key, and model.
 * - Switching providers never leaks OpenRouter's URL, key, or model into DeepSeek/Gemini/OpenAI/Claude.
 * - Legacy single-slot keys are only migrated once (and never re-applied after migration).
 * - Incompatible provider/URL/model combinations fail with clear guidance.
 */
object ApiProfileManager {

    data class RawProviderSlot(
        val baseUrl: String? = null,
        val apiKey: String? = null,
        val model: String? = null
    )

    private val builtInHostsByProvider: Map<ApiProvider, String> = ApiProvider.entries
        .filter { it != ApiProvider.CUSTOM }
        .associateWith { SecurityGuard.extractHost(it.defaultBaseUrl).lowercase() }

    /**
     * Returns the other built-in provider whose default host matches [candidateUrl],
     * or null when [candidateUrl] belongs to [targetProvider] or is a custom/proxy host.
     */
    fun findConflictingBuiltInProvider(targetProvider: ApiProvider, candidateUrl: String): ApiProvider? {
        if (targetProvider == ApiProvider.CUSTOM) return null
        val host = SecurityGuard.extractHost(candidateUrl).lowercase().removePrefix("www.")
        if (host.isBlank()) return null
        val ownHost = builtInHostsByProvider[targetProvider]?.removePrefix("www.").orEmpty()
        if (host == ownHost || host.endsWith(".$ownHost")) return null
        for ((prov, defHost) in builtInHostsByProvider) {
            if (prov == targetProvider) continue
            val cleanDef = defHost.removePrefix("www.")
            if (host == cleanDef || host.endsWith(".$cleanDef")) {
                return prov
            }
        }
        return null
    }

    fun isOtherBuiltInProviderUrl(targetProvider: ApiProvider, candidateUrl: String): Boolean =
        findConflictingBuiltInProvider(targetProvider, candidateUrl) != null

    /**
     * Detects obvious cross-provider model IDs left over from legacy shared storage
     * (for example, `google/gemini-2.5-flash` stored inside DeepSeek's profile slot).
     */
    fun isCrossProviderModel(targetProvider: ApiProvider, model: String): Boolean {
        val m = model.trim().lowercase()
        if (m.isEmpty()) return false
        return when (targetProvider) {
            ApiProvider.OPENROUTER, ApiProvider.CUSTOM -> false
            ApiProvider.DEEPSEEK -> m.contains('/') ||
                m.startsWith("gpt-") ||
                m.startsWith("claude-") ||
                m.startsWith("gemini-")
            ApiProvider.GEMINI -> m.contains('/') ||
                m.startsWith("deepseek-") ||
                m.startsWith("claude-") ||
                m.startsWith("gpt-")
            ApiProvider.OPENAI -> m.contains('/') ||
                m.startsWith("deepseek-") ||
                m.startsWith("claude-") ||
                m.startsWith("gemini-")
            ApiProvider.CLAUDE -> m.contains('/') ||
                m.startsWith("deepseek-") ||
                m.startsWith("gpt-") ||
                m.startsWith("gemini-")
        }
    }

    /**
     * Repairs cross-provider URL or model poisoning while preserving valid user customizations.
     */
    fun sanitizeProfile(
        provider: ApiProvider,
        rawUrl: String?,
        rawKey: String?,
        rawModel: String?
    ): ApiProfile {
        val trimmedUrl = rawUrl?.trim().orEmpty()
        val cleanUrl = if (trimmedUrl.isEmpty() || isOtherBuiltInProviderUrl(provider, trimmedUrl)) {
            provider.defaultBaseUrl
        } else {
            trimmedUrl
        }
        val trimmedModel = rawModel?.trim().orEmpty()
        val cleanModel = if (trimmedModel.isEmpty() || isCrossProviderModel(provider, trimmedModel)) {
            provider.defaultModel
        } else {
            trimmedModel
        }
        return ApiProfile(
            provider = provider,
            baseUrl = cleanUrl,
            apiKey = rawKey?.trim().orEmpty(),
            model = cleanModel
        )
    }

    private val legacyCustomOllamaUrls: Set<String> = setOf(
        "http://127.0.0.1:11434/v1/chat/completions",
        "http://127.0.0.1:11434/v1",
        "http://127.0.0.1:11434",
        "http://localhost:11434/v1/chat/completions",
        "http://localhost:11434/v1",
        "http://localhost:11434"
    )

    fun isLegacyDefaultCustomOllamaUrl(candidateUrl: String?): Boolean =
        candidateUrl?.trim()?.trimEnd('/')?.lowercase().orEmpty() in legacyCustomOllamaUrls

    fun isLegacyDefaultCustomOllamaModel(candidateModel: String?): Boolean =
        candidateModel?.trim().equals("qwen2.5:7b", ignoreCase = true)

    /**
     * Resolves all provider profiles strictly from isolated per-provider slots.
     * Legacy single-slot keys are consulted ONLY when [legacyMigrated] is false AND
     * ONLY for [activeProvider] when its own slot is empty and unpoisoned.
     */
    fun resolveAllProfiles(
        activeProvider: ApiProvider,
        stored: Map<ApiProvider, RawProviderSlot>,
        legacyMigrated: Boolean,
        legacyUrl: String? = null,
        legacyKey: String? = null,
        legacyModel: String? = null,
        legacyCustomOllamaCleared: Boolean = true,
        allowInsecureLocalHttp: Boolean = false
    ): Map<ApiProvider, ApiProfile> {
        return ApiProvider.entries.associateWith { prov ->
            val slot = stored[prov]
            val useLegacy = !legacyMigrated && prov == activeProvider
            var candidateUrl = slot?.baseUrl?.takeIf { it.isNotBlank() }
                ?: if (useLegacy) legacyUrl?.takeIf { it.isNotBlank() && !isOtherBuiltInProviderUrl(prov, it) } else null
            val candidateKey = slot?.apiKey?.takeIf { it.isNotBlank() }
                ?: if (useLegacy) {
                    val safeLegacyUrl = legacyUrl?.takeIf { it.isNotBlank() }
                    val legacyPoisoned = safeLegacyUrl != null && isOtherBuiltInProviderUrl(prov, safeLegacyUrl)
                    if (!legacyPoisoned) legacyKey else null
                } else {
                    null
                }
            var candidateModel = slot?.model?.takeIf { it.isNotBlank() }
                ?: if (useLegacy) legacyModel?.takeIf { it.isNotBlank() && !isCrossProviderModel(prov, it) } else null
            if (prov == ApiProvider.CUSTOM && !legacyCustomOllamaCleared) {
                if (isLegacyDefaultCustomOllamaUrl(candidateUrl) && (candidateKey.isNullOrBlank() || !allowInsecureLocalHttp)) {
                    candidateUrl = null
                }
                if (isLegacyDefaultCustomOllamaModel(candidateModel) && candidateKey.isNullOrBlank()) {
                    candidateModel = null
                }
            }
            sanitizeProfile(prov, candidateUrl, candidateKey, candidateModel)
        }
    }

    /**
     * Updates ONLY the model of [provider], leaving Base URL, API key, and all other providers intact.
     */
    fun updateProviderModelOnly(
        profiles: Map<ApiProvider, ApiProfile>,
        provider: ApiProvider,
        newModel: String
    ): Map<ApiProvider, ApiProfile> {
        val current = profiles[provider] ?: ApiProfile(provider)
        val trimmed = newModel.trim()
        if (trimmed.isEmpty()) return profiles
        return profiles + (provider to current.copy(model = trimmed))
    }

    /**
     * Validates a provider/URL/model combination before saving or sending a request.
     * Returns a clear Russian error explanation or null if compatible.
     */
    fun validateCombination(
        provider: ApiProvider,
        baseUrl: String,
        model: String
    ): String? {
        val cleanUrl = baseUrl.trim()
        val cleanModel = model.trim()
        if (cleanUrl.isEmpty()) return "Base URL пуст"
        if (cleanModel.isEmpty()) return "Модель не указана"

        val conflict = findConflictingBuiltInProvider(provider, cleanUrl)
        if (conflict != null) {
            return "Base URL принадлежит ${conflict.label}, а выбран ${provider.label}. Нажмите «Сбросить URL по умолчанию» или выберите ${conflict.label}."
        }
        if (isCrossProviderModel(provider, cleanModel)) {
            return "Модель «$cleanModel» не подходит для ${provider.label}. Выберите модель из списка ${provider.label}."
        }
        return null
    }
}
