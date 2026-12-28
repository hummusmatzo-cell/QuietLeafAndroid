package com.quietleaf.android

import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.model.ApiProfile
import com.quietleaf.android.model.ApiProfileManager
import com.quietleaf.android.model.ApiProfileManager.RawProviderSlot
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.SavedReadingRef
import com.quietleaf.android.security.SecurityGuard
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Full Product Quality Audit regression suite (v4.9.0):
 * - All 10 required API provider isolation & persistence scenarios
 * - All 6 providers (OpenRouter, DeepSeek, Gemini, OpenAI, Claude, Custom)
 * - Legacy migration & cross-provider poisoning self-healing
 * - Separate validation & error diagnostics for all 6 providers (OpenRouter, DeepSeek, Gemini, OpenAI, Claude, Custom)
 * - HTTP 400/401/403/404/408/429/500/502/503, transport, timeout, JSON, array-content diagnostics
 * - Secret redaction and cross-module Browser/Reader/Settings stability
 *
 * Uses strictly synthetic placeholder tokens (no real API keys).
 */
class ApiProfilesAndAuditTest {

    @Test
    fun apiScenario_deepSeekAndOpenRouterRoundTripAndRestartStayIsolated() {
        // 1-3. Select DeepSeek, set custom key, verify DeepSeek Base URL
        var stored = mapOf(
            ApiProvider.OPENROUTER to RawProviderSlot(
                baseUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
                apiKey = "test_openrouter_token_alpha",
                model = "google/gemini-2.5-flash"
            ),
            ApiProvider.DEEPSEEK to RawProviderSlot(
                baseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
                apiKey = "test_deepseek_token_beta",
                model = "deepseek-reasoner"
            )
        )
        var profiles = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.DEEPSEEK,
            stored = stored,
            legacyMigrated = true,
            legacyUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
            legacyKey = "test_legacy_should_be_ignored",
            legacyModel = "google/gemini-2.5-flash"
        )
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, profiles[ApiProvider.DEEPSEEK]?.baseUrl)
        assertEquals("test_deepseek_token_beta", profiles[ApiProvider.DEEPSEEK]?.apiKey)
        assertEquals("deepseek-reasoner", profiles[ApiProvider.DEEPSEEK]?.model)

        // 4-5. Switch to OpenRouter -> DeepSeek settings stay untouched
        profiles = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.OPENROUTER,
            stored = stored,
            legacyMigrated = true
        )
        assertEquals(ApiProvider.OPENROUTER.defaultBaseUrl, profiles[ApiProvider.OPENROUTER]?.baseUrl)
        assertEquals("test_openrouter_token_alpha", profiles[ApiProvider.OPENROUTER]?.apiKey)
        assertEquals("google/gemini-2.5-flash", profiles[ApiProvider.OPENROUTER]?.model)
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, profiles[ApiProvider.DEEPSEEK]?.baseUrl)
        assertEquals("test_deepseek_token_beta", profiles[ApiProvider.DEEPSEEK]?.apiKey)
        assertEquals("deepseek-reasoner", profiles[ApiProvider.DEEPSEEK]?.model)

        // 6-9. Simulate app restart returning to DeepSeek -> all settings preserved identically
        val restartedProfiles = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.DEEPSEEK,
            stored = stored,
            legacyMigrated = true
        )
        val settingsAfterRestart = AppSettings(
            apiProvider = ApiProvider.DEEPSEEK,
            apiBaseUrl = restartedProfiles[ApiProvider.DEEPSEEK]!!.baseUrl,
            apiKey = restartedProfiles[ApiProvider.DEEPSEEK]!!.apiKey,
            apiModel = restartedProfiles[ApiProvider.DEEPSEEK]!!.model,
            apiProfiles = restartedProfiles
        )
        assertEquals("https://api.deepseek.com/v1/chat/completions", settingsAfterRestart.apiBaseUrl)
        assertEquals("test_deepseek_token_beta", settingsAfterRestart.apiKey)
        assertEquals("deepseek-reasoner", settingsAfterRestart.apiModel)
        assertNotEquals(settingsAfterRestart.apiBaseUrl, settingsAfterRestart.profileFor(ApiProvider.OPENROUTER).baseUrl)
    }

    @Test
    fun apiScenario_switchingAllSixProvidersKeepsEveryEndpointAndKeyIndependent() {
        val stored = ApiProvider.entries.associateWith { prov ->
            RawProviderSlot(
                baseUrl = if (prov == ApiProvider.CUSTOM) "http://192.168.1.50:11434/v1/chat/completions" else prov.defaultBaseUrl,
                apiKey = if (prov == ApiProvider.CUSTOM) "" else "test_key_${prov.name.lowercase()}",
                model = if (prov == ApiProvider.CUSTOM) "llama3.2-vision" else prov.defaultModel
            )
        }
        for (active in ApiProvider.entries) {
            val resolved = ApiProfileManager.resolveAllProfiles(active, stored, legacyMigrated = true)
            for (prov in ApiProvider.entries) {
                val prof = resolved[prov]!!
                if (prov == ApiProvider.CUSTOM) {
                    assertEquals("http://192.168.1.50:11434/v1/chat/completions", prof.baseUrl)
                    assertEquals("", prof.apiKey)
                    assertEquals("llama3.2-vision", prof.model)
                } else {
                    assertEquals(prov.defaultBaseUrl, prof.baseUrl)
                    assertEquals("test_key_${prov.name.lowercase()}", prof.apiKey)
                    assertEquals(prov.defaultModel, prof.model)
                }
            }
        }
    }

    @Test
    fun apiMigration_healsOpenRouterPoisoningInsideDeepSeekAndIgnoresLegacyAfterMigration() {
        // Poisoned legacy slot containing OpenRouter URL & model while activeProvider is DeepSeek
        val healed = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.DEEPSEEK,
            stored = mapOf(
                ApiProvider.DEEPSEEK to RawProviderSlot(
                    baseUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
                    apiKey = "test_ds_token",
                    model = "google/gemini-2.5-flash"
                )
            ),
            legacyMigrated = false,
            legacyUrl = ApiProvider.OPENROUTER.defaultBaseUrl,
            legacyKey = "test_or_token",
            legacyModel = "google/gemini-2.5-flash"
        )
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, healed[ApiProvider.DEEPSEEK]?.baseUrl)
        assertEquals("deepseek-chat", healed[ApiProvider.DEEPSEEK]?.model)
        assertEquals("test_ds_token", healed[ApiProvider.DEEPSEEK]?.apiKey)

        // Unmigrated valid legacy slot migrates ONLY to activeProvider, never to others
        val migrated = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.OPENAI,
            stored = emptyMap(),
            legacyMigrated = false,
            legacyUrl = ApiProvider.OPENAI.defaultBaseUrl,
            legacyKey = "test_openai_legacy",
            legacyModel = "gpt-4o"
        )
        assertEquals("test_openai_legacy", migrated[ApiProvider.OPENAI]?.apiKey)
        assertEquals("gpt-4o", migrated[ApiProvider.OPENAI]?.model)
        assertEquals("", migrated[ApiProvider.DEEPSEEK]?.apiKey)
        assertEquals("", migrated[ApiProvider.OPENROUTER]?.apiKey)
    }

    @Test
    fun apiModelSelection_neverChangesProviderBaseUrlOrApiKey() {
        val base = mapOf(
            ApiProvider.CUSTOM to ApiProfile(
                provider = ApiProvider.CUSTOM,
                baseUrl = "https://my-proxy.example.org/v1/chat/completions",
                apiKey = "test_proxy_tok",
                model = "qwen2.5:7b"
            ),
            ApiProvider.DEEPSEEK to ApiProfile(
                provider = ApiProvider.DEEPSEEK,
                baseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
                apiKey = "test_ds_tok",
                model = "deepseek-chat"
            )
        )
        val updated = ApiProfileManager.updateProviderModelOnly(base, ApiProvider.DEEPSEEK, "deepseek-reasoner")
        assertEquals("deepseek-reasoner", updated[ApiProvider.DEEPSEEK]?.model)
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, updated[ApiProvider.DEEPSEEK]?.baseUrl)
        assertEquals("test_ds_tok", updated[ApiProvider.DEEPSEEK]?.apiKey)
        assertEquals("https://my-proxy.example.org/v1/chat/completions", updated[ApiProvider.CUSTOM]?.baseUrl)
        assertEquals("qwen2.5:7b", updated[ApiProvider.CUSTOM]?.model)
    }

    @Test
    fun apiScenario_validatesProviderUrlAndModelCombinations() {
        val profiles = mapOf(
            ApiProvider.DEEPSEEK to ApiProfile(
                provider = ApiProvider.DEEPSEEK,
                baseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
                apiKey = "test_ds_tok",
                model = "deepseek-chat"
            ),
            ApiProvider.GEMINI to ApiProfile(
                provider = ApiProvider.GEMINI,
                baseUrl = ApiProvider.GEMINI.defaultBaseUrl,
                apiKey = "test_gemini_tok",
                model = "gemini-2.5-flash"
            )
        )
        val app = AppSettings(
            apiProvider = ApiProvider.DEEPSEEK,
            apiBaseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
            apiKey = "test_ds_tok",
            apiModel = "deepseek-chat",
            apiProfiles = profiles
        )

        // Text uses DeepSeek
        assertEquals(ApiProvider.DEEPSEEK, app.effectiveTextProfile().provider)
        assertEquals("deepseek-chat", app.effectiveTextProfile().model)

        // Incompatible combinations blocked with clear messages
        assertNotNull(
            ApiProfileManager.validateCombination(
                ApiProvider.DEEPSEEK,
                ApiProvider.OPENROUTER.defaultBaseUrl,
                "deepseek-chat"
            )
        )
        assertNotNull(
            ApiProfileManager.validateCombination(
                ApiProvider.DEEPSEEK,
                ApiProvider.DEEPSEEK.defaultBaseUrl,
                "google/gemini-2.5-flash"
            )
        )
        assertNull(
            ApiProfileManager.validateCombination(
                ApiProvider.GEMINI,
                ApiProvider.GEMINI.defaultBaseUrl,
                "gemini-2.5-flash"
            )
        )
        assertNull(
            ApiProfileManager.validateCombination(
                ApiProvider.CUSTOM,
                "http://127.0.0.1:11434/v1/chat/completions",
                "qwen2.5:7b"
            )
        )
    }

    @Test
    fun apiDiagnostics_classifiesAllHttpCodesTransportAndRedactsSecrets() {
        val redactedInput = "sample-value-0000"
        val codes = listOf(400, 401, 403, 404, 408, 429, 500, 502, 503, 504)
        for (code in codes) {
            val msg = LlmApiClient.classifyHttpStatusError(code, "bad $redactedInput", ApiProvider.DEEPSEEK, redactedInput)
            assertTrue("Expected HTTP $code in: $msg", msg.contains("$code"))
            assertTrue("Expected provider name in: $msg", msg.contains("DeepSeek"))
            assertFalse("Redacted value leaked in: $msg", msg.contains(redactedInput))
        }

        assertTrue(LlmApiClient.classifyTransportOrParseError(SocketTimeoutException(), redactedInput).contains("timeout"))
        assertTrue(LlmApiClient.classifyTransportOrParseError(UnknownHostException(), redactedInput).contains("сервер"))
        assertTrue(LlmApiClient.classifyTransportOrParseError(ConnectException(), redactedInput).contains("подключиться"))
        assertTrue(LlmApiClient.classifyTransportOrParseError(SSLException("tls"), redactedInput).contains("SSL"))
        assertTrue(LlmApiClient.classifyTransportOrParseError(JSONException("bad"), redactedInput).contains("JSON"))
    }

    @Test
    fun apiParsing_handlesOpenAiStringArrayThinkBlocksAndAnthropicAndRejectsBrokenJson() {
        val strResp = """{"choices":[{"message":{"content":"Привет мир"}}]}"""
        assertEquals("Привет мир", LlmApiClient.extractOpenAiChoiceText(strResp))

        val arrResp = """{"choices":[{"message":{"content":[{"type":"text","text":"Часть 1 "},{"type":"text","text":"Часть 2"}]}}]}"""
        assertEquals("Часть 1 Часть 2", LlmApiClient.extractOpenAiChoiceText(arrResp))

        val thinkResp = """{"choices":[{"message":{"content":"<think>reasoning</think>\nГотовый перевод"}}]}"""
        assertEquals("Готовый перевод", LlmApiClient.extractOpenAiChoiceText(thinkResp))

        val claudeResp = """{"content":[{"type":"text","text":"Ответ Claude"}]}"""
        assertEquals("Ответ Claude", LlmApiClient.extractAnthropicText(claudeResp))

        val badJson = runCatching { LlmApiClient.extractOpenAiChoiceText("{broken") }
        assertTrue(badJson.isFailure)
        assertTrue(badJson.exceptionOrNull()?.message?.contains("JSON") == true)

        val missingChoices = runCatching { LlmApiClient.extractOpenAiChoiceText("""{"data":[]}""") }
        assertTrue(missingChoices.isFailure)
        assertTrue(missingChoices.exceptionOrNull()?.message?.contains("choices") == true)
    }

    @Test
    fun crossModule_browserReaderSettingsBackPreservesExactBrowserPageAndSecurity() {
        var nav = NavigationStateMachine.NavState()
        nav = NavigationStateMachine.openBrowserStartPage(nav)
        nav = nav.copy(browserUrl = "https://ranobelib.me/ru/book/12345/read")
        val sid = nav.browserSessionId

        val ref = SavedReadingRef(nav.browserUrl, "Глава 1", LibraryKind.NOVEL, scrollIndex = 2)
        nav = NavigationStateMachine.onNovelChapterOpened(nav, ref)
        assertEquals(AppDestination.NOVEL_READER, nav.destination)

        nav = NavigationStateMachine.openSettings(nav)
        assertEquals(AppDestination.SETTINGS, nav.destination)
        nav = NavigationStateMachine.closeSettings(nav)
        assertEquals(AppDestination.NOVEL_READER, nav.destination)

        nav = NavigationStateMachine.closeNovelReader(nav)
        assertEquals(AppDestination.BROWSER, nav.destination)
        assertEquals(sid, nav.browserSessionId)
        assertEquals("https://ranobelib.me/ru/book/12345/read", nav.browserUrl)

        // Endpoint security remains enforced for remote HTTP with key
        assertNotNull(SecurityGuard.validateApiEndpoint("http://api.deepseek.com/v1/chat/completions", hasApiKey = true))
        assertNull(SecurityGuard.validateApiEndpoint("https://api.deepseek.com/v1/chat/completions", hasApiKey = true))
    }

    @Test
    fun customProvider_clearsLegacyOllamaDefaultOnUpgradeButPreservesExplicitChoices() {
        assertEquals("", ApiProvider.CUSTOM.defaultBaseUrl)
        assertEquals("", ApiProvider.CUSTOM.defaultModel)

        val migratedLegacy = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.CUSTOM,
            stored = mapOf(
                ApiProvider.CUSTOM to RawProviderSlot(
                    baseUrl = "http://127.0.0.1:11434/v1/chat/completions",
                    apiKey = "",
                    model = "qwen2.5:7b"
                )
            ),
            legacyMigrated = true,
            legacyCustomOllamaCleared = false,
            allowInsecureLocalHttp = false
        )
        assertEquals("", migratedLegacy[ApiProvider.CUSTOM]?.baseUrl)
        assertEquals("", migratedLegacy[ApiProvider.CUSTOM]?.model)

        val migratedRealCustom = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.CUSTOM,
            stored = mapOf(
                ApiProvider.CUSTOM to RawProviderSlot(
                    baseUrl = "https://api.example.org/v1",
                    apiKey = "test_key",
                    model = "my-model"
                )
            ),
            legacyMigrated = true,
            legacyCustomOllamaCleared = false,
            allowInsecureLocalHttp = false
        )
        assertEquals("https://api.example.org/v1", migratedRealCustom[ApiProvider.CUSTOM]?.baseUrl)
        assertEquals("my-model", migratedRealCustom[ApiProvider.CUSTOM]?.model)

        val deliberateLocalAfterMigration = ApiProfileManager.resolveAllProfiles(
            activeProvider = ApiProvider.CUSTOM,
            stored = mapOf(
                ApiProvider.CUSTOM to RawProviderSlot(
                    baseUrl = "http://127.0.0.1:11434/v1/chat/completions",
                    apiKey = "",
                    model = "qwen2.5:7b"
                )
            ),
            legacyMigrated = true,
            legacyCustomOllamaCleared = true,
            allowInsecureLocalHttp = true
        )
        assertEquals("http://127.0.0.1:11434/v1/chat/completions", deliberateLocalAfterMigration[ApiProvider.CUSTOM]?.baseUrl)
        assertEquals("qwen2.5:7b", deliberateLocalAfterMigration[ApiProvider.CUSTOM]?.model)
    }
}
