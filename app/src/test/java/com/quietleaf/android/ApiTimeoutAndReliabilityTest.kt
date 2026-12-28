package com.quietleaf.android

import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.engine.LlmApiException
import com.quietleaf.android.engine.LlmErrorKind
import com.quietleaf.android.engine.LlmOperationKind
import com.quietleaf.android.engine.LlmRequestMetrics
import com.quietleaf.android.engine.LlmTimeoutProfile
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.NovelParagraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Regression suite for API timeout profiles, per-model Gemini reasoning policy
 * (including gemini-3.5-flash-lite), HTTP-400 reasoning downgrade fallback,
 * EventListener DNS/TCP/TLS/TTFB/generation metrics, RPM-safe batch sizing,
 * instant cancellation, and duration diagnostics (v4.9.7).
 */
class ApiTimeoutAndReliabilityTest {

    @Before
    fun setup() {
        LlmApiClient.clearEffortFallbacksForTest()
    }

    @Test
    fun timeoutProfiles_areSeparatedAndHaveHardCallTimeout() {
        val health = LlmApiClient.timeoutProfileFor(LlmOperationKind.HEALTH_CHECK)
        val text = LlmApiClient.timeoutProfileFor(LlmOperationKind.TEXT_TRANSLATION)

        assertTrue(health.readTimeoutSec < text.readTimeoutSec)
        assertTrue(health.callTimeoutSec > health.readTimeoutSec)
        assertTrue(text.callTimeoutSec > text.readTimeoutSec)
    }

    @Test
    fun reasoningEffort_isPerModelForGeminiAndLeavesOtherProvidersUntouched() {
        // Gemini 2.5 Flash family supports "none" (0 thinking tokens)
        assertEquals(
            "none",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-2.5-flash", LlmOperationKind.HEALTH_CHECK
            )
        )
        assertEquals(
            "none",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-2.5-flash-lite", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        // Gemini 3.5 / 3.1 / 3 Flash-Lite use "minimal" (never "none" which fails with HTTP 400)
        assertEquals(
            "minimal",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-3.5-flash-lite", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        assertEquals(
            "minimal",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-3.1-flash-lite", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        // Gemini 2.5 Pro and non-lite Gemini 3/3.5 use "low"
        assertEquals(
            "low",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-2.5-pro", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        assertEquals(
            "low",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-3-flash-preview", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        assertEquals(
            "low",
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-3.5-pro", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        // Older Gemini 2.0 does not need reasoning_effort
        assertNull(
            LlmApiClient.resolveReasoningEffort(
                ApiProvider.GEMINI, ApiProvider.GEMINI.defaultBaseUrl, "gemini-2.0-flash", LlmOperationKind.TEXT_TRANSLATION
            )
        )
        // Other providers stay strictly untouched
        assertNull(LlmApiClient.resolveReasoningEffort(ApiProvider.DEEPSEEK, ApiProvider.DEEPSEEK.defaultBaseUrl, "deepseek-chat", LlmOperationKind.TEXT_TRANSLATION))
        assertNull(LlmApiClient.resolveReasoningEffort(ApiProvider.OPENROUTER, ApiProvider.OPENROUTER.defaultBaseUrl, "google/gemini-2.5-flash", LlmOperationKind.TEXT_TRANSLATION))
        assertNull(LlmApiClient.resolveReasoningEffort(ApiProvider.CLAUDE, ApiProvider.CLAUDE.defaultBaseUrl, "claude-sonnet-4-20250514", LlmOperationKind.TEXT_TRANSLATION))
        assertNull(LlmApiClient.resolveReasoningEffort(ApiProvider.CUSTOM, "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile", LlmOperationKind.TEXT_TRANSLATION))
        assertNull(LlmApiClient.resolveReasoningEffort(ApiProvider.OPENAI, ApiProvider.OPENAI.defaultBaseUrl, "gpt-4o-mini", LlmOperationKind.TEXT_TRANSLATION))
        // OpenAI o-series reasoning models get "low"
        assertEquals("low", LlmApiClient.resolveReasoningEffort(ApiProvider.OPENAI, ApiProvider.OPENAI.defaultBaseUrl, "o3-mini", LlmOperationKind.TEXT_TRANSLATION))

        // Reasoning parameter fallback logic
        assertTrue(LlmApiClient.isReasoningEffortRejected(400, "Invalid reasoning_effort value: minimal"))
        assertTrue(LlmApiClient.isReasoningEffortRejected(400, "Unsupported thinking level"))
        assertFalse(LlmApiClient.isReasoningEffortRejected(500, "Invalid reasoning_effort"))
        assertFalse(LlmApiClient.isReasoningEffortRejected(400, "Invalid api key"))
        assertEquals("low", LlmApiClient.nextFallbackReasoningEffort("minimal"))
        assertEquals("low", LlmApiClient.nextFallbackReasoningEffort("none"))
        assertNull(LlmApiClient.nextFallbackReasoningEffort("low"))
    }

    @Test
    fun adaptiveBatching_conservesFreeTierRpmAndShrinksOnlyForHeavyModelsOrManualResume() {
        val paragraphs = (1..36).map { NovelParagraph(it, "Paragraph $it text content here.") }
        val flashLiteCfg = AppSettings(apiProvider = ApiProvider.GEMINI, apiModel = "gemini-3.5-flash-lite")
        val flash25Cfg = AppSettings(apiProvider = ApiProvider.GEMINI, apiModel = "gemini-2.5-flash")
        val gptCfg = AppSettings(apiProvider = ApiProvider.OPENAI, apiModel = "gpt-4o-mini")
        val proCfg = AppSettings(apiProvider = ApiProvider.GEMINI, apiModel = "gemini-2.5-pro")
        val reasonerCfg = AppSettings(apiProvider = ApiProvider.DEEPSEEK, apiModel = "deepseek-reasoner")

        // Fast models keep 18-item batches to conserve free-tier RPM
        assertEquals(2, LlmApiClient.buildAdaptiveNovelBatches(paragraphs, flashLiteCfg).size)
        assertEquals(2, LlmApiClient.buildAdaptiveNovelBatches(paragraphs, flash25Cfg).size)
        assertEquals(2, LlmApiClient.buildAdaptiveNovelBatches(paragraphs, gptCfg).size)

        // Heavy-thinking models shrink moderately to 12-item batches
        val proBatches = LlmApiClient.buildAdaptiveNovelBatches(paragraphs, proCfg)
        val reasonerBatches = LlmApiClient.buildAdaptiveNovelBatches(paragraphs, reasonerCfg)
        assertTrue(proBatches.all { it.size <= 12 })
        assertTrue(reasonerBatches.all { it.size <= 12 })
        assertEquals(paragraphs.map { it.index }, proBatches.flatten().map { it.index })

        // Manual resume after a prior timeout shrinks to 10-item batches
        val compactBatches = LlmApiClient.buildAdaptiveNovelBatches(paragraphs, flashLiteCfg, compactAfterTimeout = true)
        assertTrue(compactBatches.all { it.size <= 10 })
        assertEquals(paragraphs.map { it.index }, compactBatches.flatten().map { it.index })

        val split = LlmApiClient.splitBatchInHalf(paragraphs.take(10))
        assertNotNull(split)
        assertEquals(5, split!!.first.size)
        assertEquals(5, split.second.size)
        assertNull(LlmApiClient.splitBatchInHalf(paragraphs.take(3)))
    }

    @Test
    fun errorDiagnostics_classifiesConnectReadCallTimeoutsWithDurationAndRedactsSecrets() {
        val redactedInput = "sample-0000-0000"
        val connTimeout = SocketTimeoutException("failed to connect to host")
        val readTimeout = SocketTimeoutException("Read timed out")
        val callTimeout = InterruptedIOException("timeout")

        assertEquals(LlmErrorKind.CONNECT_TIMEOUT, LlmApiClient.classifyFailureKind(connTimeout))
        assertEquals(LlmErrorKind.READ_TIMEOUT, LlmApiClient.classifyFailureKind(readTimeout))
        assertEquals(LlmErrorKind.CALL_TIMEOUT, LlmApiClient.classifyFailureKind(callTimeout))
        assertTrue(LlmApiClient.isTimeoutFailure(connTimeout))
        assertTrue(LlmApiClient.isTimeoutFailure(readTimeout))
        assertTrue(LlmApiClient.isTimeoutFailure(callTimeout))
        assertFalse(LlmApiClient.isTimeoutFailure(IllegalArgumentException("bad")))

        assertEquals("420 мс", LlmApiClient.formatDurationSec(420L))
        assertEquals("10.4 с", LlmApiClient.formatDurationSec(10_400L))

        val msgCall = LlmApiClient.classifyTransportOrParseError(callTimeout, redactedInput, elapsedMs = 10_400L)
        assertTrue(msgCall.contains("call timeout"))
        assertTrue(msgCall.contains("10.4 с"))
        assertFalse(msgCall.contains(redactedInput))

        val msgHttp = LlmApiClient.classifyHttpStatusError(429, "rate $redactedInput", ApiProvider.GEMINI, redactedInput, elapsedMs = 2_300L)
        assertTrue(msgHttp.contains("429"))
        assertTrue(msgHttp.contains("2.3 с"))
        assertFalse(msgHttp.contains(redactedInput))
    }

    @Test
    fun metrics_distinguishesNetworkHandshakeFromServerGeneration() = runBlocking {
        val m = LlmRequestMetrics(dnsMs = 12L, tcpMs = 28L, tlsMs = 60L, ttfbMs = 1400L, generationMs = 1600L, totalMs = 1700L)
        assertEquals(100L, m.networkMs)
        val txt = m.formatBreakdown()
        assertTrue(txt.contains("DNS 12/TCP 28/TLS 60"))
        assertTrue(txt.contains("генерация 1.6 с"))

        val reused = LlmRequestMetrics(generationMs = 450L, totalMs = 450L, reusedConnection = true)
        assertTrue(reused.formatBreakdown().contains("reuse"))

        // Real loopback server capturing EventListener metrics
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            reader.read(buf)
                        }
                        Thread.sleep(150L)
                        val body = """{"choices":[{"message":{"content":"OK"}}]}""".toByteArray(Charsets.UTF_8)
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        sock.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        sock.getOutputStream().write(body)
                        sock.getOutputStream().flush()
                    }
                }
            }
            val cfg = AppSettings(
                apiProvider = ApiProvider.CUSTOM,
                apiBaseUrl = "http://127.0.0.1:$port/v1",
                apiKey = "",
                apiModel = "local-metrics",
                allowInsecureLocalHttp = true
            )
            val res = LlmApiClient.executeTextCompletionDetailed(cfg, "sys", "hi", LlmOperationKind.HEALTH_CHECK)
            worker.join(3_000L)
            assertTrue(res.isSuccess)
            val (text, metrics) = res.getOrThrow()
            assertEquals("OK", text)
            assertTrue("Expected generationMs >= 100, got ${metrics.generationMs}", metrics.generationMs >= 100L)
            assertTrue("Expected totalMs >= generationMs", metrics.totalMs >= metrics.generationMs)
            assertTrue(metrics.networkMs >= 0L)
        }
    }

    @Test
    fun realLocalServer_slowEndpointTimesOutAndSupportsInstantCancellationAndPartialMerge() = runBlocking {
        // Case A: slow server stalls past readTimeout -> LlmApiException with timeout kind & duration
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(isDaemon = true) {
                runCatching {
                    server.accept().use {
                        Thread.sleep(2_500L)
                    }
                }
            }
            val cfg = AppSettings(
                apiProvider = ApiProvider.CUSTOM,
                apiBaseUrl = "http://127.0.0.1:$port/v1/chat/completions",
                apiKey = "",
                apiModel = "local-slow",
                allowInsecureLocalHttp = true
            )
            val res = LlmApiClient.executeTextCompletionWithProfile(
                settings = cfg,
                systemPrompt = "sys",
                userText = "hello",
                operation = LlmOperationKind.HEALTH_CHECK,
                timeoutOverride = LlmTimeoutProfile(2L, 2L, 1L, 2L)
            )
            assertTrue(res.isFailure)
            val err = res.exceptionOrNull()
            assertTrue("Expected LlmApiException, got $err", err is LlmApiException)
            assertTrue(LlmApiClient.isTimeoutFailure(err))
            val llmErr = err as LlmApiException
            assertTrue("Expected elapsedMs >= 800, got ${llmErr.elapsedMs}", llmErr.elapsedMs >= 800L)
            assertTrue(llmErr.message.orEmpty().contains("с") || llmErr.message.orEmpty().contains("мс"))
            worker.interrupt()
        }

        // Case B: instant coroutine cancellation aborts stalled OkHttp request quickly
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(isDaemon = true) {
                runCatching {
                    server.accept().use {
                        Thread.sleep(10_000L)
                    }
                }
            }
            val cfg = AppSettings(
                apiProvider = ApiProvider.CUSTOM,
                apiBaseUrl = "http://127.0.0.1:$port/v1/chat/completions",
                apiKey = "",
                apiModel = "local-stall",
                allowInsecureLocalHttp = true
            )
            val t0 = System.nanoTime()
            val deferred = async {
                LlmApiClient.executeTextCompletionWithProfile(
                    settings = cfg,
                    systemPrompt = "sys",
                    userText = "cancel me",
                    operation = LlmOperationKind.TEXT_TRANSLATION,
                    timeoutOverride = LlmTimeoutProfile(5L, 5L, 15L, 20L)
                )
            }
            delay(200L)
            deferred.cancel()
            var cancelled = false
            try {
                deferred.await()
            } catch (_: CancellationException) {
                cancelled = true
            }
            val cancelMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Expected CancellationException", cancelled)
            assertTrue("Expected cancel < 1500ms, got ${cancelMs}ms", cancelMs < 1_500L)
            worker.interrupt()
        }

        // Case C: partial response preserves completed paragraphs and flags missing index
        val batch = listOf(
            NovelParagraph(1, "Original 1"),
            NovelParagraph(2, "Original 2"),
            NovelParagraph(3, "Original 3")
        )
        val merged = LlmApiClient.parseAndMergeBatch("[1] Перевод 1\n[3] Перевод 3", batch, allowTitle = false)
        assertEquals(mapOf(1 to "Перевод 1", 3 to "Перевод 3"), merged.accepted)
        assertEquals(listOf(2), merged.missingIndices)
        assertEquals("Original 2", batch[1].original)
    }

    @Test
    fun realLocalServer_http500DoesNotRetry() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            var hits = 0
            val worker = thread(isDaemon = true) {
                repeat(2) {
                    runCatching {
                        server.accept().use { sock ->
                            hits++
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val body = """{"error":{"message":"boom"}}""".toByteArray(Charsets.UTF_8)
                            val resp = "HTTP/1.1 500 Internal Server Error\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                            sock.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                            sock.getOutputStream().write(body)
                            sock.getOutputStream().flush()
                        }
                    }
                }
            }
            val cfg = AppSettings(
                apiProvider = ApiProvider.CUSTOM,
                apiBaseUrl = "http://127.0.0.1:$port/v1",
                apiKey = "",
                apiModel = "local-500",
                allowInsecureLocalHttp = true
            )
            val res = LlmApiClient.executeTextCompletionWithProfile(
                cfg, "sys", "hi", LlmOperationKind.HEALTH_CHECK,
                timeoutOverride = LlmTimeoutProfile(2L, 2L, 2L, 3L)
            )
            assertTrue(res.isFailure)
            assertEquals(1, hits)
            server.close()
            worker.join(1_000L)
        }
    }
}
