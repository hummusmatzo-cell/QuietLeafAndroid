package com.quietleaf.android

import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.NovelParagraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Regression tests for unified API endpoint resolution across Groq, OpenRouter,
 * Gemini, DeepSeek, OpenAI, Anthropic (Claude), and custom OpenAI-compatible proxies (v4.9.7).
 */
class ApiEndpointResolutionTest {

    @Test
    fun groqViaCustom_appendsChatCompletionsWithoutDuplication() {
        val expected = "https://api.groq.com/openai/v1/chat/completions"
        val inputs = listOf(
            "https://api.groq.com/openai/v1",
            "https://api.groq.com/openai/v1/",
            "https://api.groq.com/openai/v1/chat/completions",
            "https://api.groq.com/openai/v1/chat/completions/",
            "https://api.groq.com/openai",
            "https://api.groq.com",
            "https://api.groq.com//openai//v1/",
            "https://api.groq.com/openai/v1/chat"
        )
        for (raw in inputs) {
            val resolved = LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, raw)
            assertEquals("Failed for input: $raw", expected, resolved)
            assertEquals("Not idempotent for: $resolved", resolved, LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, resolved))
        }
    }

    @Test
    fun builtInProviders_supportBaseAndFullEndpointsIdempotently() {
        val cases = listOf(
            // OpenRouter
            Triple(ApiProvider.OPENROUTER, "https://openrouter.ai", "https://openrouter.ai/api/v1/chat/completions"),
            Triple(ApiProvider.OPENROUTER, "https://openrouter.ai/api", "https://openrouter.ai/api/v1/chat/completions"),
            Triple(ApiProvider.OPENROUTER, "https://openrouter.ai/api/v1", "https://openrouter.ai/api/v1/chat/completions"),
            Triple(ApiProvider.OPENROUTER, "https://openrouter.ai/api/v1/", "https://openrouter.ai/api/v1/chat/completions"),
            Triple(ApiProvider.OPENROUTER, "https://openrouter.ai/api/v1/chat/completions", "https://openrouter.ai/api/v1/chat/completions"),
            // Gemini
            Triple(ApiProvider.GEMINI, "https://generativelanguage.googleapis.com", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
            Triple(ApiProvider.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
            Triple(ApiProvider.GEMINI, "https://generativelanguage.googleapis.com/v1beta/openai", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
            Triple(ApiProvider.GEMINI, "https://generativelanguage.googleapis.com/v1beta/openai/", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
            Triple(ApiProvider.GEMINI, "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
            // DeepSeek
            Triple(ApiProvider.DEEPSEEK, "https://api.deepseek.com", "https://api.deepseek.com/v1/chat/completions"),
            Triple(ApiProvider.DEEPSEEK, "https://api.deepseek.com/v1", "https://api.deepseek.com/v1/chat/completions"),
            Triple(ApiProvider.DEEPSEEK, "https://api.deepseek.com/chat/completions", "https://api.deepseek.com/chat/completions"),
            Triple(ApiProvider.DEEPSEEK, "https://api.deepseek.com/v1/chat/completions", "https://api.deepseek.com/v1/chat/completions"),
            // OpenAI
            Triple(ApiProvider.OPENAI, "https://api.openai.com", "https://api.openai.com/v1/chat/completions"),
            Triple(ApiProvider.OPENAI, "https://api.openai.com/v1", "https://api.openai.com/v1/chat/completions"),
            Triple(ApiProvider.OPENAI, "https://api.openai.com/v1/", "https://api.openai.com/v1/chat/completions"),
            Triple(ApiProvider.OPENAI, "https://api.openai.com/v1/chat/completions", "https://api.openai.com/v1/chat/completions"),
            // Anthropic (Claude)
            Triple(ApiProvider.CLAUDE, "https://api.anthropic.com", "https://api.anthropic.com/v1/messages"),
            Triple(ApiProvider.CLAUDE, "https://api.anthropic.com/v1", "https://api.anthropic.com/v1/messages"),
            Triple(ApiProvider.CLAUDE, "https://api.anthropic.com/v1/", "https://api.anthropic.com/v1/messages"),
            Triple(ApiProvider.CLAUDE, "https://api.anthropic.com/v1/messages", "https://api.anthropic.com/v1/messages"),
            Triple(ApiProvider.CLAUDE, "https://api.anthropic.com/v1/messages/", "https://api.anthropic.com/v1/messages"),
            Triple(ApiProvider.CLAUDE, "https://proxy.example.org/anthropic", "https://proxy.example.org/anthropic/v1/messages"),
            Triple(ApiProvider.CLAUDE, "https://proxy.example.org/anthropic/v1", "https://proxy.example.org/anthropic/v1/messages")
        )
        for ((provider, raw, expected) in cases) {
            val resolved = LlmApiClient.resolveEndpointUrl(provider, raw)
            assertEquals("Failed for $provider + $raw", expected, resolved)
            assertEquals("Not idempotent for $provider + $resolved", resolved, LlmApiClient.resolveEndpointUrl(provider, resolved))
        }
    }

    @Test
    fun customEndpoints_preserveQueryStringsAndHandleProxies() {
        assertEquals(
            "http://127.0.0.1:11434/v1/chat/completions",
            LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, "http://127.0.0.1:11434")
        )
        assertEquals(
            "http://127.0.0.1:11434/v1/chat/completions",
            LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, "http://127.0.0.1:11434/v1")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, "https://dashscope.aliyuncs.com/compatible-mode/v1")
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, "https://open.bigmodel.cn/api/paas/v4")
        )
        assertEquals(
            "https://my-azure.openai.azure.com/openai/deployments/gpt4o/chat/completions?api-version=2024-02-01",
            LlmApiClient.resolveEndpointUrl(
                ApiProvider.CUSTOM,
                "https://my-azure.openai.azure.com/openai/deployments/gpt4o?api-version=2024-02-01"
            )
        )
        assertEquals(
            "https://my-azure.openai.azure.com/openai/deployments/gpt4o/chat/completions?api-version=2024-02-01",
            LlmApiClient.resolveEndpointUrl(
                ApiProvider.CUSTOM,
                "https://my-azure.openai.azure.com/openai/deployments/gpt4o/chat/completions?api-version=2024-02-01"
            )
        )
        // Invalid/missing scheme passes through so SecurityGuard reports the error cleanly
        assertEquals("not-a-url", LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, "not-a-url"))
        assertEquals("", LlmApiClient.resolveEndpointUrl(ApiProvider.CUSTOM, "   "))
    }

    @Test
    fun wireTest_groqStyleBaseUrlPostsToChatCompletionsForHealthAndTranslation() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val capturedLines = mutableListOf<String>()
            val worker = thread(isDaemon = true) {
                repeat(2) {
                    runCatching {
                        server.accept().use { sock ->
                            val input: InputStream = sock.getInputStream()
                            fun readAsciiLine(): String? {
                                val out = ByteArrayOutputStream()
                                while (true) {
                                    val b = input.read()
                                    if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.US_ASCII.name())
                                    if (b == '\n'.code) break
                                    if (b != '\r'.code) out.write(b)
                                }
                                return out.toString(Charsets.US_ASCII.name())
                            }
                            val reqLine = readAsciiLine().orEmpty()
                            synchronized(capturedLines) { capturedLines.add(reqLine) }
                            // Drain headers and exact UTF-8 Content-Length bytes (never char count!)
                            var contentLen = 0
                            while (true) {
                                val h = readAsciiLine() ?: break
                                if (h.isEmpty()) break
                                if (h.startsWith("Content-Length:", ignoreCase = true)) {
                                    contentLen = h.substringAfter(':').trim().toIntOrNull() ?: 0
                                }
                            }
                            if (contentLen > 0) {
                                val buf = ByteArray(contentLen)
                                var readTotal = 0
                                while (readTotal < contentLen) {
                                    val r = input.read(buf, readTotal, contentLen - readTotal)
                                    if (r <= 0) break
                                    readTotal += r
                                }
                            }
                            val body = """{"choices":[{"message":{"content":"[1] Привет"}}]}"""
                            val bodyBytes = body.toByteArray(Charsets.UTF_8)
                            val resp = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bodyBytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            sock.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                            sock.getOutputStream().write(bodyBytes)
                            sock.getOutputStream().flush()
                        }
                    }
                }
            }

            val settings = AppSettings(
                apiProvider = ApiProvider.CUSTOM,
                apiBaseUrl = "http://127.0.0.1:$port/openai/v1",
                apiKey = "",
                apiModel = "llama-3.3-70b",
                allowInsecureLocalHttp = true
            )

            val health = LlmApiClient.testConnection(settings)
            assertTrue("Health check failed: ${health.exceptionOrNull()}", health.isSuccess)

            val batch = LlmApiClient.translateNovelBatchChecked(
                settings = settings,
                chapterTitle = "",
                batch = listOf(NovelParagraph(1, "Hello")),
                isFirstBatch = false
            )
            assertTrue("Novel batch failed: ${batch.exceptionOrNull()}", batch.isSuccess)
            assertEquals("Привет", batch.getOrThrow().accepted[1])

            worker.join(3_000L)
            synchronized(capturedLines) {
                assertEquals(2, capturedLines.size)
                assertEquals("POST /openai/v1/chat/completions HTTP/1.1", capturedLines[0])
                assertEquals("POST /openai/v1/chat/completions HTTP/1.1", capturedLines[1])
            }
        }
    }
}
