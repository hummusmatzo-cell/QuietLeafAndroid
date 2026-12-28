package com.quietleaf.android.engine

import android.content.Context
import com.quietleaf.android.model.ApiProfileManager
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.NovelParagraph
import com.quietleaf.android.security.SecurityGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

data class CachedNovelTranslation(
    val translatedTitle: String?,
    val paragraphs: Map<Int, String>
)

data class BatchMergeResult(
    val translatedTitle: String?,
    val accepted: Map<Int, String>,
    val missingIndices: List<Int>,
    val duplicateCount: Int = 0,
    val droppedForeignCount: Int = 0
)

enum class LlmOperationKind {
    HEALTH_CHECK,
    TEXT_TRANSLATION
}

data class LlmTimeoutProfile(
    val connectTimeoutSec: Long,
    val writeTimeoutSec: Long,
    val readTimeoutSec: Long,
    val callTimeoutSec: Long
)

enum class LlmErrorKind {
    CONNECT_TIMEOUT,
    READ_TIMEOUT,
    CALL_TIMEOUT,
    DNS,
    CONNECT_FAILED,
    SSL,
    HTTP_ERROR,
    INVALID_JSON,
    OTHER
}

data class LlmRequestMetrics(
    val dnsMs: Long = 0L,
    val tcpMs: Long = 0L,
    val tlsMs: Long = 0L,
    val ttfbMs: Long = 0L,
    val generationMs: Long = 0L,
    val totalMs: Long = 0L,
    val reusedConnection: Boolean = false
) {
    val networkMs: Long get() = dnsMs + tcpMs + tlsMs

    fun formatBreakdown(): String {
        val netPart = if (reusedConnection && networkMs == 0L) {
            "сеть 0 мс (reuse)"
        } else {
            "сеть ${LlmApiClient.formatDurationSec(networkMs)} [DNS $dnsMs/TCP $tcpMs/TLS $tlsMs мс]"
        }
        return "$netPart · генерация ${LlmApiClient.formatDurationSec(generationMs)}"
    }
}

class LlmApiException(
    val kind: LlmErrorKind,
    val elapsedMs: Long,
    val httpStatus: Int? = null,
    message: String,
    cause: Throwable? = null,
    val metrics: LlmRequestMetrics? = null
) : IllegalStateException(message, cause)

/**
 * Universal LLM API client supporting:
 * - OpenAI-compatible endpoints (OpenRouter, DeepSeek, Gemini OpenAI endpoint, OpenAI, Ollama/custom)
 * - Native Anthropic Messages API (`https://api.anthropic.com/v1/messages`)
 * Also provides local disk JSON caching for translated novel chapters.
 */
object LlmApiClient {

    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MIN_REQUEST_GAP_MS = 250L

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val rateMutex = Mutex()
    private var lastRequestAtMs = 0L

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(4, 90, TimeUnit.SECONDS))
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    internal fun timeoutProfileFor(kind: LlmOperationKind): LlmTimeoutProfile = when (kind) {
        LlmOperationKind.HEALTH_CHECK -> LlmTimeoutProfile(
            connectTimeoutSec = 15L,
            writeTimeoutSec = 15L,
            readTimeoutSec = 30L,
            callTimeoutSec = 45L
        )
        LlmOperationKind.TEXT_TRANSLATION -> LlmTimeoutProfile(
            connectTimeoutSec = 20L,
            writeTimeoutSec = 30L,
            readTimeoutSec = 120L,
            callTimeoutSec = 150L
        )
    }

    private val multiSlashRegex = Regex("""/{2,}""")
    private val apiVersionPathRegex = Regex(""".*/v\d+(?:beta\d*|alpha\d*)?$""")

    /**
     * Resolves a user-supplied base URL or full endpoint URL into the exact target POST endpoint
     * according to the provider protocol, without duplicating path segments.
     *
     * Supports:
     * - OpenAI-compatible APIs (Groq/Custom, OpenRouter, Gemini, DeepSeek, OpenAI, Ollama, proxies)
     * - Native Anthropic Messages API (`.../v1/messages` or `.../messages`)
     * Preserves query parameters (e.g., Azure `?api-version=...`) and strips `#fragment`.
     */
    internal fun resolveEndpointUrl(provider: ApiProvider, rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val noFragment = trimmed.substringBefore('#')
        val qIdx = noFragment.indexOf('?')
        val basePart = if (qIdx >= 0) noFragment.substring(0, qIdx) else noFragment
        val queryPart = if (qIdx >= 0) noFragment.substring(qIdx) else ""

        val schemeEnd = basePart.indexOf("://")
        if (schemeEnd < 0) return trimmed

        val afterScheme = basePart.substring(schemeEnd + 3)
        val pathStart = afterScheme.indexOf('/')
        val origin = if (pathStart >= 0) {
            basePart.substring(0, schemeEnd + 3 + pathStart)
        } else {
            basePart
        }
        val rawPath = if (pathStart >= 0) afterScheme.substring(pathStart) else ""
        val normPath = rawPath.replace(multiSlashRegex, "/").trimEnd('/')
        val lowerPath = normPath.lowercase()
        val host = SecurityGuard.extractHost(origin).lowercase()

        if (provider.isAnthropic) {
            return when {
                lowerPath.endsWith("/messages") -> "$origin$normPath$queryPart"
                lowerPath.isEmpty() -> "$origin/v1/messages$queryPart"
                apiVersionPathRegex.matches(lowerPath) -> "$origin$normPath/messages$queryPart"
                else -> "$origin$normPath/v1/messages$queryPart"
            }
        }

        if (lowerPath.endsWith("/chat/completions")) {
            return "$origin$normPath$queryPart"
        }
        if (lowerPath.endsWith("/chat")) {
            return "$origin$normPath/completions$queryPart"
        }

        return when (host) {
            "generativelanguage.googleapis.com" -> when {
                lowerPath.isEmpty() || lowerPath == "/v1beta" -> "$origin/v1beta/openai/chat/completions$queryPart"
                else -> "$origin$normPath/chat/completions$queryPart"
            }
            "openrouter.ai", "www.openrouter.ai" -> when {
                lowerPath.isEmpty() || lowerPath == "/api" -> "$origin/api/v1/chat/completions$queryPart"
                else -> "$origin$normPath/chat/completions$queryPart"
            }
            "api.groq.com" -> when {
                lowerPath.isEmpty() || lowerPath == "/openai" -> "$origin/openai/v1/chat/completions$queryPart"
                else -> "$origin$normPath/chat/completions$queryPart"
            }
            else -> when {
                lowerPath.isEmpty() -> "$origin/v1/chat/completions$queryPart"
                else -> "$origin$normPath/chat/completions$queryPart"
            }
        }
    }

    private fun buildClientWithProfile(profile: LlmTimeoutProfile): OkHttpClient =
        client.newBuilder()
            .connectTimeout(profile.connectTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(profile.writeTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(profile.readTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(profile.callTimeoutSec, TimeUnit.SECONDS)
            .build()

    private val healthClient by lazy { buildClientWithProfile(timeoutProfileFor(LlmOperationKind.HEALTH_CHECK)) }
    private val textClient by lazy { buildClientWithProfile(timeoutProfileFor(LlmOperationKind.TEXT_TRANSLATION)) }

    private fun clientFor(kind: LlmOperationKind, overrideProfile: LlmTimeoutProfile? = null): OkHttpClient {
        if (overrideProfile != null) return buildClientWithProfile(overrideProfile)
        return when (kind) {
            LlmOperationKind.HEALTH_CHECK -> healthClient
            LlmOperationKind.TEXT_TRANSLATION -> textClient
        }
    }

    private val effortFallbackOverrides = ConcurrentHashMap<String, String>()

    internal fun clearEffortFallbacksForTest() {
        effortFallbackOverrides.clear()
    }

    private fun effortOverrideKey(provider: ApiProvider, model: String): String =
        "${provider.name}:${model.trim().lowercase()}"

    internal fun isReasoningEffortRejected(statusCode: Int, rawError: String): Boolean {
        if (statusCode != 400) return false
        val low = rawError.lowercase()
        return low.contains("reasoning_effort") || low.contains("thinking") || low.contains("minimal")
    }

    internal fun nextFallbackReasoningEffort(currentEffort: String?): String? = when (currentEffort) {
        "minimal" -> "low"
        "none" -> "low"
        else -> null
    }

    /**
     * Controls hidden chain-of-thought reasoning budget per specific model (NOT blanket across
     * the whole Gemini family) so ordinary translation/health checks use the minimum supported
     * reasoning level without triggering HTTP 400.
     *
     * - `gemini-2.5-flash` / `gemini-2.5-flash-lite` -> `"none"` (supported on 2.5 Flash)
     * - `gemini-3.5-flash-lite` / `gemini-3.1-flash-lite` / `gemini-3-flash-lite` -> `"minimal"`
     * - `gemini-2.5-pro` / other `gemini-3*` -> `"low"` (`"none"` rejected with HTTP 400)
     * - `gemini-2.0-*` / `gemini-1.5-*` -> null (not supported / not needed)
     * - OpenAI `o1*`/`o3*`/`o4*` -> `"low"`
     * - All other providers (`DeepSeek`, `OpenRouter`, `Claude`, `Custom`/Groq, `gpt-4o*`) -> null.
     */
    internal fun resolveReasoningEffort(
        provider: ApiProvider,
        baseUrl: String,
        model: String,
        operation: LlmOperationKind
    ): String? {
        val m = model.trim().lowercase()
        if (m.isEmpty()) return null
        effortFallbackOverrides[effortOverrideKey(provider, model)]?.let { override ->
            return override.ifEmpty { null }
        }
        val isGeminiEndpoint = provider == ApiProvider.GEMINI ||
            baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)
        return when {
            isGeminiEndpoint -> when {
                m.contains("gemini-2.5-flash") -> "none"
                m.contains("gemini-3.5-flash-lite") ||
                    m.contains("gemini-3.1-flash-lite") ||
                    m.contains("gemini-3-flash-lite") -> "minimal"
                m.contains("gemini-2.5-pro") || m.contains("gemini-3") -> "low"
                else -> null
            }
            provider == ApiProvider.OPENAI &&
                (m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4")) -> "low"
            else -> null
        }
    }

    private class TimingEventListener : EventListener() {
        @Volatile private var callStartNs = 0L
        @Volatile private var dnsStartNs = 0L
        @Volatile private var dnsEndNs = 0L
        @Volatile private var connectStartNs = 0L
        @Volatile private var tlsStartNs = 0L
        @Volatile private var tlsEndNs = 0L
        @Volatile private var connectEndNs = 0L
        @Volatile private var sawConnectStart = false
        @Volatile private var reused = false
        @Volatile private var reqHeadersEndNs = 0L
        @Volatile private var reqBodyEndNs = 0L
        @Volatile private var respHeadersStartNs = 0L
        @Volatile private var respBodyEndNs = 0L
        @Volatile private var callEndNs = 0L

        override fun callStart(call: Call) {
            callStartNs = System.nanoTime()
        }

        override fun dnsStart(call: Call, domainName: String) {
            dnsStartNs = System.nanoTime()
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            dnsEndNs = System.nanoTime()
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            sawConnectStart = true
            connectStartNs = System.nanoTime()
        }

        override fun secureConnectStart(call: Call) {
            tlsStartNs = System.nanoTime()
        }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            tlsEndNs = System.nanoTime()
        }

        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            connectEndNs = System.nanoTime()
        }

        override fun connectionAcquired(call: Call, connection: Connection) {
            if (!sawConnectStart) reused = true
        }

        override fun requestHeadersEnd(call: Call, request: Request) {
            reqHeadersEndNs = System.nanoTime()
        }

        override fun requestBodyEnd(call: Call, byteCount: Long) {
            reqBodyEndNs = System.nanoTime()
        }

        override fun responseHeadersStart(call: Call) {
            respHeadersStartNs = System.nanoTime()
        }

        override fun responseBodyEnd(call: Call, byteCount: Long) {
            respBodyEndNs = System.nanoTime()
        }

        override fun callEnd(call: Call) {
            callEndNs = System.nanoTime()
        }

        override fun callFailed(call: Call, ioe: IOException) {
            callEndNs = System.nanoTime()
        }

        fun snapshot(fallbackElapsedMs: Long): LlmRequestMetrics {
            val nowNs = if (callEndNs > 0L) callEndNs else System.nanoTime()
            val dnsMs = if (dnsStartNs > 0L && dnsEndNs >= dnsStartNs) (dnsEndNs - dnsStartNs) / 1_000_000L else 0L
            val tcpEndRef = if (tlsStartNs > 0L) tlsStartNs else connectEndNs
            val tcpMs = if (connectStartNs > 0L && tcpEndRef >= connectStartNs) (tcpEndRef - connectStartNs) / 1_000_000L else 0L
            val tlsMs = if (tlsStartNs > 0L && tlsEndNs >= tlsStartNs) (tlsEndNs - tlsStartNs) / 1_000_000L else 0L
            val reqEnd = max(reqBodyEndNs, reqHeadersEndNs)
            val ttfbMs = when {
                reqEnd > 0L && respHeadersStartNs >= reqEnd -> (respHeadersStartNs - reqEnd) / 1_000_000L
                reqEnd > 0L && nowNs >= reqEnd -> (nowNs - reqEnd) / 1_000_000L
                else -> 0L
            }
            val downloadMs = if (respHeadersStartNs > 0L && respBodyEndNs >= respHeadersStartNs) {
                (respBodyEndNs - respHeadersStartNs) / 1_000_000L
            } else {
                0L
            }
            val genMs = (ttfbMs + downloadMs).coerceAtLeast(0L)
            val rawTotal = if (callStartNs > 0L && nowNs >= callStartNs) (nowNs - callStartNs) / 1_000_000L else 0L
            return LlmRequestMetrics(
                dnsMs = dnsMs,
                tcpMs = tcpMs,
                tlsMs = tlsMs,
                ttfbMs = ttfbMs,
                generationMs = genMs,
                totalMs = max(rawTotal, fallbackElapsedMs.coerceAtLeast(0L)),
                reusedConnection = reused
            )
        }
    }

    internal fun formatDurationSec(elapsedMs: Long): String {
        if (elapsedMs < 0L) return ""
        return if (elapsedMs < 1000L) {
            "$elapsedMs мс"
        } else {
            String.format(Locale.US, "%.1f с", elapsedMs / 1000.0)
        }
    }

    internal fun classifyFailureKind(err: Throwable): LlmErrorKind = when (err) {
        is LlmApiException -> err.kind
        is SocketTimeoutException -> if (err.message?.contains("connect", ignoreCase = true) == true) {
            LlmErrorKind.CONNECT_TIMEOUT
        } else {
            LlmErrorKind.READ_TIMEOUT
        }
        is InterruptedIOException -> if (err.message?.contains("timeout", ignoreCase = true) == true) {
            LlmErrorKind.CALL_TIMEOUT
        } else {
            LlmErrorKind.OTHER
        }
        is UnknownHostException -> LlmErrorKind.DNS
        is ConnectException -> LlmErrorKind.CONNECT_FAILED
        is SSLException -> LlmErrorKind.SSL
        is JSONException -> LlmErrorKind.INVALID_JSON
        else -> LlmErrorKind.OTHER
    }

    internal fun isTimeoutFailure(err: Throwable?): Boolean {
        if (err == null) return false
        val kind = classifyFailureKind(err)
        return kind == LlmErrorKind.CONNECT_TIMEOUT ||
            kind == LlmErrorKind.READ_TIMEOUT ||
            kind == LlmErrorKind.CALL_TIMEOUT
    }

    private val markerRegex = Regex("""^\*{0,2}[\[【](\d+|TITLE)[\]】]\*{0,2}\s*:?\s*(.*)$""")
    private val numberedFallbackRegex = Regex("""^\*{0,2}(\d+)[.)]\*{0,2}\s+(.*)$""")
    private val thinkBlockRegex = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)

    internal fun classifyHttpStatusError(
        statusCode: Int,
        rawDetail: String,
        provider: ApiProvider,
        secretKey: String,
        elapsedMs: Long = -1L
    ): String {
        val safeDetail = SecurityGuard.sanitizeErrorMessage(rawDetail.trim(), secretKey)
        val suffix = if (safeDetail.isNotBlank()) " ($safeDetail)" else ""
        val dur = formatDurationSec(elapsedMs).let { if (it.isNotEmpty()) " · $it" else "" }
        return when (statusCode) {
            400 -> "HTTP 400: Неверный запрос или неподдерживаемая модель для ${provider.label}$suffix$dur"
            401 -> "HTTP 401: Неверный или просроченный API-ключ (${provider.label})$suffix$dur"
            403 -> "HTTP 403: Доступ запрещён для ${provider.label} — проверьте права ключа/регион$suffix$dur"
            404 -> "HTTP 404: Неверный Base URL или модель не найдена (${provider.label})$suffix$dur"
            408 -> "HTTP 408: Таймаут запроса на стороне ${provider.label}$suffix$dur"
            429 -> "HTTP 429: Превышен лимит запросов (${provider.label}) — подождите и повторите$suffix$dur"
            500 -> "HTTP 500: Внутренняя ошибка сервера ${provider.label}$suffix$dur"
            502 -> "HTTP 502: Ошибка шлюза ${provider.label}$suffix$dur"
            503 -> "HTTP 503: Сервер ${provider.label} временно перегружен$suffix$dur"
            504 -> "HTTP 504: Превышено время ответа шлюза ${provider.label}$suffix$dur"
            else -> "HTTP $statusCode (${provider.label})$suffix$dur"
        }
    }

    internal fun classifyTransportOrParseError(
        err: Throwable,
        secretKey: String,
        elapsedMs: Long = -1L
    ): String {
        val effectiveElapsed = if (elapsedMs >= 0L) elapsedMs else (err as? LlmApiException)?.elapsedMs ?: -1L
        val dur = formatDurationSec(effectiveElapsed).let { if (it.isNotEmpty()) " · $it" else "" }
        if (err is LlmApiException) {
            return err.message ?: "Ошибка API$dur"
        }
        return when (classifyFailureKind(err)) {
            LlmErrorKind.CONNECT_TIMEOUT -> "Таймаут подключения к серверу API (timeout$dur)"
            LlmErrorKind.READ_TIMEOUT -> "Превышено время ожидания ответа API (timeout$dur)"
            LlmErrorKind.CALL_TIMEOUT -> "Превышено общее время запроса API (call timeout$dur)"
            LlmErrorKind.DNS -> "Не удалось найти сервер API (проверьте Base URL и интернет)$dur"
            LlmErrorKind.CONNECT_FAILED -> "Не удалось подключиться к серверу API$dur"
            LlmErrorKind.SSL -> "Ошибка SSL/TLS при подключении к API$dur"
            LlmErrorKind.INVALID_JSON -> "Некорректный JSON в ответе API$dur"
            else -> SecurityGuard.sanitizeErrorMessage(err.localizedMessage ?: "Ошибка запроса", secretKey) + dur
        }
    }

    internal fun extractOpenAiChoiceText(rawJson: String): String {
        val json = try {
            JSONObject(rawJson)
        } catch (e: JSONException) {
            throw IllegalStateException("Некорректный JSON в ответе API")
        }
        val choices = json.optJSONArray("choices")
            ?: throw IllegalStateException("Несовместимый формат ответа API: нет поля choices")
        if (choices.length() == 0) {
            throw IllegalStateException("Пустой ответ модели")
        }
        val firstChoice = choices.optJSONObject(0)
            ?: throw IllegalStateException("Несовместимый формат ответа API: пустой элемент choices[0]")
        val msg = firstChoice.optJSONObject("message")
            ?: throw IllegalStateException("Несовместимый формат ответа API: нет поля message")
        val contentRaw = msg.opt("content")
        val text = when (contentRaw) {
            is String -> contentRaw
            is JSONArray -> buildString {
                for (i in 0 until contentRaw.length()) {
                    val part = contentRaw.opt(i)
                    if (part is String) {
                        append(part)
                    } else if (part is JSONObject && part.optString("type") == "text") {
                        append(part.optString("text", ""))
                    }
                }
            }
            else -> ""
        }.trim()
        val cleaned = text.replace(thinkBlockRegex, "").trim().ifBlank { text }
        if (cleaned.isBlank()) throw IllegalStateException("Пустой текст ответа")
        return cleaned
    }

    internal fun extractAnthropicText(rawJson: String): String {
        val json = try {
            JSONObject(rawJson)
        } catch (e: JSONException) {
            throw IllegalStateException("Некорректный JSON в ответе Claude API")
        }
        val contentArr = json.optJSONArray("content")
            ?: throw IllegalStateException("Несовместимый формат ответа API: нет поля content")
        val sb = StringBuilder()
        for (i in 0 until contentArr.length()) {
            val part = contentArr.optJSONObject(i) ?: continue
            if (part.optString("type") == "text") {
                sb.append(part.optString("text", ""))
            }
        }
        val text = sb.toString().trim()
        if (text.isBlank()) throw IllegalStateException("Пустой текст ответа")
        return text
    }

    internal fun buildContextSnippet(paragraphs: List<String>, maxChars: Int = 360): String {
        val tail = paragraphs.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(2)
        if (tail.isEmpty()) return ""
        val joined = tail.joinToString("\n")
        return if (joined.length <= maxChars) joined else "…" + joined.takeLast(maxChars)
    }

    private suspend fun throttle() {
        rateMutex.withLock {
            val now = System.currentTimeMillis()
            val wait = (lastRequestAtMs + MIN_REQUEST_GAP_MS) - now
            if (wait > 0) delay(wait)
            lastRequestAtMs = System.currentTimeMillis()
        }
    }

    internal fun resolveModelsEndpointUrl(provider: ApiProvider, rawUrl: String): String {
        val resolved = resolveEndpointUrl(provider, rawUrl)
        if (resolved.isBlank()) return ""
        val noFragment = resolved.substringBefore('#')
        val qIdx = noFragment.indexOf('?')
        val basePart = if (qIdx >= 0) noFragment.substring(0, qIdx) else noFragment
        val queryPart = if (qIdx >= 0) noFragment.substring(qIdx) else ""
        val replaced = when {
            basePart.lowercase().endsWith("/chat/completions") ->
                basePart.dropLast("/chat/completions".length) + "/models"
            basePart.lowercase().endsWith("/messages") ->
                basePart.dropLast("/messages".length) + "/models"
            else -> basePart.trimEnd('/') + "/models"
        }
        return "$replaced$queryPart"
    }

    internal fun parseAvailableModelsJson(rawJson: String): List<String> {
        val root = try {
            JSONObject(rawJson)
        } catch (_: JSONException) {
            return emptyList()
        }
        val out = LinkedHashSet<String>()
        fun addId(raw: String) {
            val cleaned = raw.trim().removePrefix("models/").trim()
            if (cleaned.isNotEmpty() && cleaned.length <= 160) out.add(cleaned)
        }
        root.optJSONArray("data")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                addId(item.optString("id", ""))
            }
        }
        if (out.isEmpty()) {
            root.optJSONArray("models")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    when (item) {
                        is String -> addId(item)
                        is JSONObject -> {
                            val id = item.optString("id", "").ifBlank { item.optString("name", "") }
                            addId(id)
                        }
                    }
                }
            }
        }
        return out.toList().sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    suspend fun fetchAvailableModels(settings: AppSettings): Result<List<String>> = withContext(Dispatchers.IO) {
        val rawUrl = settings.apiBaseUrl.trim()
        if (rawUrl.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Укажите Base URL"))
        val apiKey = settings.apiKey.trim()
        val modelsUrl = resolveModelsEndpointUrl(settings.apiProvider, rawUrl)
        SecurityGuard.validateApiEndpoint(modelsUrl, apiKey.isNotEmpty(), settings.allowInsecureLocalHttp)?.let { errMsg ->
            return@withContext Result.failure(IllegalArgumentException(errMsg))
        }
        if (apiKey.isEmpty() && settings.apiProvider != ApiProvider.CUSTOM) {
            return@withContext Result.failure(
                IllegalArgumentException("Для ${settings.apiProvider.label} требуется API-ключ")
            )
        }
        val reqBuilder = Request.Builder()
            .url(modelsUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", "application/json")
            .get()
        if (settings.apiProvider.isAnthropic) {
            if (apiKey.isNotEmpty()) reqBuilder.header("x-api-key", apiKey)
            reqBuilder.header("anthropic-version", "2023-06-01")
        } else {
            if (apiKey.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $apiKey")
            if (settings.apiProvider == ApiProvider.OPENROUTER) {
                reqBuilder.header("HTTP-Referer", "https://quietleaf.local")
                reqBuilder.header("X-Title", "Quiet Leaf Android")
            }
        }
        val req = reqBuilder.build()
        throttle()
        val startedAt = System.currentTimeMillis()
        try {
            healthClient.newCall(req).execute().use { resp ->
                val rawBody = readBoundedUtf8(resp.body)
                if (!resp.isSuccessful) {
                    val errMsg = classifyHttpStatusError(resp.code, rawBody, settings.apiProvider, apiKey)
                    return@withContext Result.failure(
                        LlmApiException(
                            kind = LlmErrorKind.HTTP_ERROR,
                            elapsedMs = System.currentTimeMillis() - startedAt,
                            httpStatus = resp.code,
                            message = errMsg
                        )
                    )
                }
                val models = parseAvailableModelsJson(rawBody)
                Result.success(models)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = classifyTransportOrParseError(t, apiKey)
            Result.failure(
                LlmApiException(
                    kind = LlmErrorKind.OTHER,
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    message = msg,
                    cause = t
                )
            )
        }
    }

    suspend fun testConnection(settings: AppSettings): Result<String> = withContext(Dispatchers.IO) {
        val url = settings.apiBaseUrl.trim()
        if (url.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Укажите Base URL"))
        val model = settings.apiModel.trim()
        if (model.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Укажите название модели"))

        throttle()
        val resp = executeTextCompletionDetailed(
            settings = settings,
            systemPrompt = "You are a concise health-check responder.",
            userText = "Reply with OK",
            operation = LlmOperationKind.HEALTH_CHECK,
            maxTokens = 16
        )
        resp.map { (reply, metrics) ->
            val short = reply.trim().take(24).ifBlank { "OK" }
            "$short · ${formatDurationSec(metrics.totalMs)} (${metrics.formatBreakdown()}) · $model"
        }
    }

    internal fun resolveBatchLimits(
        settings: AppSettings,
        compactAfterTimeout: Boolean = false
    ): Pair<Int, Int> {
        if (compactAfterTimeout) return 1500 to 10
        val m = settings.apiModel.trim().lowercase()
        // Keep fast Flash / Flash-Lite / Groq models at 18 items to conserve free-tier RPM;
        // shrink only genuinely heavy-thinking Pro / Reasoner models.
        val isHeavyThinkingModel = m.contains("gemini-2.5-pro") ||
            m.contains("gemini-3-pro") ||
            m.contains("gemini-3.5-pro") ||
            m.contains("deepseek-reasoner") ||
            m.startsWith("o1") ||
            m.startsWith("o3")
        return if (isHeavyThinkingModel) 1800 to 12 else 2600 to 18
    }

    internal fun buildAdaptiveNovelBatches(
        paragraphs: List<NovelParagraph>,
        settings: AppSettings,
        compactAfterTimeout: Boolean = false
    ): List<List<NovelParagraph>> {
        val (maxChars, maxItems) = resolveBatchLimits(settings, compactAfterTimeout)
        return buildNovelBatches(paragraphs, maxChars = maxChars, maxItems = maxItems)
    }

    internal fun splitBatchInHalf(
        batch: List<NovelParagraph>
    ): Pair<List<NovelParagraph>, List<NovelParagraph>>? {
        if (batch.size < 4) return null
        val mid = batch.size / 2
        return batch.subList(0, mid) to batch.subList(mid, batch.size)
    }

    internal fun buildNovelBatches(
        paragraphs: List<NovelParagraph>,
        maxChars: Int = 2600,
        maxItems: Int = 18
    ): List<List<NovelParagraph>> {
        if (paragraphs.isEmpty()) return emptyList()
        val batches = mutableListOf<List<NovelParagraph>>()
        var currentBatch = mutableListOf<NovelParagraph>()
        var currentChars = 0
        for (p in paragraphs) {
            if (currentBatch.isNotEmpty() && (currentChars + p.original.length > maxChars || currentBatch.size >= maxItems)) {
                batches.add(currentBatch)
                currentBatch = mutableListOf()
                currentChars = 0
            }
            currentBatch.add(p)
            currentChars += p.original.length
        }
        if (currentBatch.isNotEmpty()) batches.add(currentBatch)
        return batches
    }

    internal fun parseAndMergeBatch(
        raw: String,
        batch: List<NovelParagraph>,
        allowTitle: Boolean
    ): BatchMergeResult {
        val expectedSet = batch.map { it.index }.toSet()
        var title: String? = null
        val accepted = linkedMapOf<Int, String>()
        var duplicateCount = 0
        var droppedForeignCount = 0

        fun record(key: String, rawVal: String) {
            val value = rawVal.trim()
            if (value.isEmpty()) return
            if (key == "TITLE") {
                if (allowTitle && title == null) {
                    title = value
                } else if (!allowTitle) {
                    droppedForeignCount++
                } else {
                    duplicateCount++
                }
                return
            }
            val idx = key.toIntOrNull()
            if (idx == null || idx !in expectedSet) {
                droppedForeignCount++
                return
            }
            if (idx in accepted) {
                duplicateCount++
                return
            }
            accepted[idx] = value
        }

        // Pass 1: strict bracketed markers [1], **[1]**, 【1】, [TITLE], etc.
        var currentKey: String? = null
        val buffer = StringBuilder()
        fun flushPrimary() {
            val key = currentKey ?: return
            record(key, buffer.toString())
            buffer.clear()
        }
        for (line in raw.lines()) {
            val match = markerRegex.matchEntire(line.trim())
            if (match != null) {
                flushPrimary()
                currentKey = match.groupValues[1]
                val rest = match.groupValues[2].trim()
                if (rest.isNotEmpty()) buffer.append(rest)
            } else if (currentKey != null && line.isNotBlank()) {
                if (buffer.isNotEmpty()) buffer.append('\n')
                buffer.append(line.trim())
            }
        }
        flushPrimary()

        // Pass 2: N. / N) fallback ONLY when primary markers yielded nothing and N is in expectedSet
        if (accepted.isEmpty()) {
            currentKey = null
            buffer.clear()
            fun flushFallback() {
                val key = currentKey ?: return
                record(key, buffer.toString())
                buffer.clear()
            }
            for (line in raw.lines()) {
                val trimmed = line.trim()
                val match = numberedFallbackRegex.matchEntire(trimmed)
                val maybeIdx = match?.groupValues?.get(1)?.toIntOrNull()
                if (match != null && maybeIdx != null && maybeIdx in expectedSet) {
                    flushFallback()
                    currentKey = maybeIdx.toString()
                    val rest = match.groupValues[2].trim()
                    if (rest.isNotEmpty()) buffer.append(rest)
                } else if (currentKey != null && trimmed.isNotEmpty()) {
                    if (buffer.isNotEmpty()) buffer.append('\n')
                    buffer.append(trimmed)
                }
            }
            flushFallback()
        }

        // Pass 3: unnumbered 1-to-1 line fallback when line count matches batch.size (or batch.size + 1 with title)
        if (accepted.isEmpty() && batch.isNotEmpty()) {
            val nonBlankLines = raw.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("```") }
            when {
                nonBlankLines.size == batch.size -> {
                    for (i in batch.indices) {
                        accepted[batch[i].index] = nonBlankLines[i]
                    }
                }
                allowTitle && nonBlankLines.size == batch.size + 1 -> {
                    if (title == null) title = nonBlankLines[0]
                    for (i in batch.indices) {
                        accepted[batch[i].index] = nonBlankLines[i + 1]
                    }
                }
            }
        }

        val missing = batch.map { it.index }.filter { it !in accepted }
        return BatchMergeResult(
            translatedTitle = title,
            accepted = accepted,
            missingIndices = missing,
            duplicateCount = duplicateCount,
            droppedForeignCount = droppedForeignCount
        )
    }

    suspend fun translateNovelBatchChecked(
        settings: AppSettings,
        chapterTitle: String,
        batch: List<NovelParagraph>,
        isFirstBatch: Boolean,
        previousContext: String? = null
    ): Result<BatchMergeResult> = withContext(Dispatchers.IO) {
        if (batch.isEmpty()) {
            return@withContext Result.success(BatchMergeResult(null, emptyMap(), emptyList()))
        }

        val sourceHint = if (settings.sourceLang.isNotBlank() && settings.sourceLang != "Авто") {
            "Язык оригинала: ${settings.sourceLang}. "
        } else {
            ""
        }
        val glossaryBlock = settings.glossaryText.trim().let { g ->
            if (g.isEmpty()) "" else "\n\nГлоссарий (соблюдай строго):\n$g"
        }
        val sysPrompt = buildString {
            append("Ты профессиональный литературный переводчик новелл и ранобэ на ${settings.targetLang} язык. ")
            append(sourceHint)
            append("Переводи естественно, сохраняя стиль, эмоции, пол персонажей и прямую речь. ")
            append("НЕ пропускай и НЕ сокращай предложения или абзацы; сохраняй диалоги (тире —) и порядок реплик. ")
            append("НЕ добавляй комментариев от себя. ")
            append("Сохраняй строгий формат с метками ")
            if (isFirstBatch) append("[TITLE] для заголовка и ")
            append("[номер] для каждого абзаца, ровно как во входе.")
            append(glossaryBlock)
        }

        val ctx = previousContext?.trim().orEmpty()
        val userPrompt = buildString {
            if (ctx.isNotEmpty()) {
                append("Контекст предыдущего фрагмента (НЕ переводи и НЕ повторяй):\n")
                append(ctx)
                append("\n\nПереведи следующий фрагмент:\n")
            }
            if (isFirstBatch && chapterTitle.isNotBlank()) {
                append("[TITLE] ").append(chapterTitle.trim()).append('\n')
            }
            for (p in batch) {
                append('[').append(p.index).append("] ").append(p.original.trim()).append('\n')
            }
        }

        throttle()
        executeTextCompletionWithProfile(
            settings = settings,
            systemPrompt = sysPrompt,
            userText = userPrompt,
            operation = LlmOperationKind.TEXT_TRANSLATION
        ).map { raw ->
            parseAndMergeBatch(raw, batch, allowTitle = isFirstBatch && chapterTitle.isNotBlank())
        }
    }

    suspend fun translateNovelBatch(
        settings: AppSettings,
        chapterTitle: String,
        batch: List<NovelParagraph>,
        isFirstBatch: Boolean,
        previousContext: String? = null
    ): Result<Pair<String?, Map<Int, String>>> =
        translateNovelBatchChecked(settings, chapterTitle, batch, isFirstBatch, previousContext)
            .map { it.translatedTitle to it.accepted }

    internal suspend fun executeTextCompletionWithProfile(
        settings: AppSettings,
        systemPrompt: String,
        userText: String,
        operation: LlmOperationKind,
        maxTokens: Int? = null,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Result<String> = executeTextCompletionDetailed(
        settings = settings,
        systemPrompt = systemPrompt,
        userText = userText,
        operation = operation,
        maxTokens = maxTokens,
        timeoutOverride = timeoutOverride
    ).map { it.first }

    internal suspend fun executeTextCompletionDetailed(
        settings: AppSettings,
        systemPrompt: String,
        userText: String,
        operation: LlmOperationKind,
        maxTokens: Int? = null,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Result<Pair<String, LlmRequestMetrics>> {
        val url = resolveEndpointUrl(settings.apiProvider, settings.apiBaseUrl)
        val key = settings.apiKey.trim()
        val model = settings.apiModel.trim()
        ApiProfileManager.validateCombination(settings.apiProvider, url, model)?.let { msg ->
            return Result.failure(IllegalArgumentException(msg))
        }

        return if (settings.apiProvider.isAnthropic) {
            val body = JSONObject().apply {
                put("model", model)
                put("max_tokens", maxTokens ?: 4096)
                put("system", systemPrompt)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", userText)
                    })
                })
            }
            sendAnthropicDetailed(settings.apiProvider, url, key, settings.allowInsecureLocalHttp, body, operation, timeoutOverride)
        } else {
            val body = JSONObject().apply {
                put("model", model)
                put("temperature", 0.35)
                if (maxTokens != null && maxTokens > 0) {
                    put("max_tokens", maxTokens)
                }
                resolveReasoningEffort(settings.apiProvider, url, model, operation)?.let { effort ->
                    put("reasoning_effort", effort)
                }
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", userText)
                    })
                })
            }
            sendOpenAiCompatibleDetailed(settings.apiProvider, url, key, settings.allowInsecureLocalHttp, body, operation, timeoutOverride)
        }
    }

    private fun readBoundedUtf8(body: ResponseBody?): String {
        if (body == null) return ""
        val declared = body.contentLength()
        if (declared > MAX_RESPONSE_BYTES) {
            throw IllegalStateException("Ответ API превышает допустимый размер (2 МБ)")
        }
        body.byteStream().use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) {
                    throw IllegalStateException("Ответ API превышает допустимый размер (2 МБ)")
                }
                out.write(buf, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    internal fun shouldRetryHttpStatus(statusCode: Int, attempt: Int): Boolean =
        attempt == 0 && (statusCode == 408 || statusCode == 429 || statusCode == 502 || statusCode == 503)

    internal fun buildResumeContextSnippet(
        paragraphs: List<NovelParagraph>,
        firstPendingIndex: Int,
        maxChars: Int = 360
    ): String {
        val prior = paragraphs
            .filter { it.index < firstPendingIndex && !it.translated.isNullOrBlank() }
            .sortedBy { it.index }
            .mapNotNull { it.translated }
        return buildContextSnippet(prior, maxChars)
    }

    private suspend fun executeCallCancellable(call: Call): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        runCatching { response.close() }
                    }
                }
            })
        }

    private suspend fun executeWithTransientRetry(
        req: Request,
        key: String,
        provider: ApiProvider,
        operation: LlmOperationKind = LlmOperationKind.TEXT_TRANSLATION,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Triple<Int, String, LlmRequestMetrics> {
        val baseClient = clientFor(operation, timeoutOverride)
        val t0 = System.nanoTime()
        var lastMetrics = LlmRequestMetrics()
        for (attempt in 0 until 2) {
            val listener = TimingEventListener()
            val httpClient = baseClient.newBuilder().eventListener(listener).build()
            var retryDelayMs = 0L
            try {
                executeCallCancellable(httpClient.newCall(req)).use { resp ->
                    if (resp.code in 300..399) {
                        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                        val m = listener.snapshot(elapsedMs)
                        throw LlmApiException(
                            kind = LlmErrorKind.HTTP_ERROR,
                            elapsedMs = m.totalMs,
                            httpStatus = resp.code,
                            message = "Редирект API запрещён (HTTP ${resp.code}) для защиты ключа · ${formatDurationSec(m.totalMs)}",
                            metrics = m
                        )
                    }
                    val raw = readBoundedUtf8(resp.body)
                    lastMetrics = listener.snapshot((System.nanoTime() - t0) / 1_000_000L)
                    if (shouldRetryHttpStatus(resp.code, attempt)) {
                        val retrySec = resp.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 3L) ?: 1L
                        retryDelayMs = retrySec * 1000L
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        val msg = classifyHttpStatusError(resp.code, extractErrorMessage(raw), provider, key, lastMetrics.totalMs)
                        throw LlmApiException(
                            kind = LlmErrorKind.HTTP_ERROR,
                            elapsedMs = lastMetrics.totalMs,
                            httpStatus = resp.code,
                            message = "$msg (${lastMetrics.formatBreakdown()})",
                            metrics = lastMetrics
                        )
                    }
                    return Triple(resp.code, raw, lastMetrics)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (llm: LlmApiException) {
                throw llm
            } catch (err: Throwable) {
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                val m = listener.snapshot(elapsedMs)
                val baseMsg = classifyTransportOrParseError(err, key, m.totalMs)
                throw LlmApiException(
                    kind = classifyFailureKind(err),
                    elapsedMs = m.totalMs,
                    message = "$baseMsg · ${m.formatBreakdown()}",
                    cause = err,
                    metrics = m
                )
            }
            if (retryDelayMs > 0L) {
                delay(retryDelayMs)
            }
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        throw LlmApiException(
            kind = LlmErrorKind.HTTP_ERROR,
            elapsedMs = elapsedMs,
            message = "Сервер ${provider.label} временно недоступен · ${formatDurationSec(elapsedMs)}",
            metrics = lastMetrics
        )
    }

    private suspend fun sendOpenAiCompatible(
        provider: ApiProvider,
        url: String,
        key: String,
        allowInsecureLocalHttp: Boolean,
        body: JSONObject,
        operation: LlmOperationKind = LlmOperationKind.TEXT_TRANSLATION,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Result<String> = sendOpenAiCompatibleDetailed(
        provider, url, key, allowInsecureLocalHttp, body, operation, timeoutOverride
    ).map { it.first }

    private suspend fun sendOpenAiCompatibleDetailed(
        provider: ApiProvider,
        url: String,
        key: String,
        allowInsecureLocalHttp: Boolean,
        body: JSONObject,
        operation: LlmOperationKind = LlmOperationKind.TEXT_TRANSLATION,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Result<Pair<String, LlmRequestMetrics>> {
        val t0 = System.nanoTime()
        return runCatching {
            val finalUrl = resolveEndpointUrl(provider, url)
            SecurityGuard.validateApiEndpoint(finalUrl, key.isNotEmpty(), allowInsecureLocalHttp)?.let { msg ->
                throw IllegalArgumentException(msg)
            }
            if (key.isEmpty() && provider != ApiProvider.CUSTOM) {
                throw IllegalArgumentException("Для ${provider.label} требуется API-ключ")
            }
            fun buildReq(payload: JSONObject): Request {
                val reqBuilder = Request.Builder()
                    .url(finalUrl)
                    .cacheControl(CacheControl.FORCE_NETWORK)
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .header("Content-Type", "application/json")
                if (key.isNotEmpty()) {
                    reqBuilder.header("Authorization", "Bearer $key")
                }
                if (provider == ApiProvider.OPENROUTER && finalUrl.contains("openrouter.ai", ignoreCase = true)) {
                    reqBuilder.header("HTTP-Referer", "https://quietleaf.app")
                    reqBuilder.header("X-Title", "QuietLeaf")
                }
                return reqBuilder.build()
            }

            val modelName = body.optString("model", "")
            val (_, raw, metrics) = try {
                executeWithTransientRetry(buildReq(body), key, provider, operation, timeoutOverride)
            } catch (llmErr: LlmApiException) {
                val currentEffort = body.optString("reasoning_effort", "").takeIf { it.isNotEmpty() }
                if (currentEffort != null && isReasoningEffortRejected(llmErr.httpStatus ?: 0, llmErr.message.orEmpty())) {
                    val downgraded = nextFallbackReasoningEffort(currentEffort)
                    effortFallbackOverrides[effortOverrideKey(provider, modelName)] = downgraded.orEmpty()
                    val fallbackBody = JSONObject(body.toString())
                    if (downgraded != null) {
                        fallbackBody.put("reasoning_effort", downgraded)
                    } else {
                        fallbackBody.remove("reasoning_effort")
                    }
                    executeWithTransientRetry(buildReq(fallbackBody), key, provider, operation, timeoutOverride)
                } else {
                    throw llmErr
                }
            }
            extractOpenAiChoiceText(raw) to metrics
        }.recoverCatching { err ->
            if (err is CancellationException) throw err
            if (err is LlmApiException) throw err
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            throw LlmApiException(
                kind = classifyFailureKind(err),
                elapsedMs = elapsedMs,
                message = classifyTransportOrParseError(err, key, elapsedMs),
                cause = err
            )
        }
    }

    private suspend fun sendAnthropic(
        provider: ApiProvider,
        url: String,
        key: String,
        allowInsecureLocalHttp: Boolean,
        body: JSONObject,
        operation: LlmOperationKind = LlmOperationKind.TEXT_TRANSLATION,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Result<String> = sendAnthropicDetailed(
        provider, url, key, allowInsecureLocalHttp, body, operation, timeoutOverride
    ).map { it.first }

    private suspend fun sendAnthropicDetailed(
        provider: ApiProvider,
        url: String,
        key: String,
        allowInsecureLocalHttp: Boolean,
        body: JSONObject,
        operation: LlmOperationKind = LlmOperationKind.TEXT_TRANSLATION,
        timeoutOverride: LlmTimeoutProfile? = null
    ): Result<Pair<String, LlmRequestMetrics>> {
        val t0 = System.nanoTime()
        return runCatching {
            val finalUrl = resolveEndpointUrl(provider, url)
            SecurityGuard.validateApiEndpoint(finalUrl, key.isNotEmpty(), allowInsecureLocalHttp)?.let { msg ->
                throw IllegalArgumentException(msg)
            }
            if (key.isEmpty()) throw IllegalArgumentException("Для Claude API нужен ключ")
            val req = Request.Builder()
                .url(finalUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .post(body.toString().toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
                .header("x-api-key", key)
                .header("anthropic-version", "2023-06-01")
                .build()
            val (_, raw, metrics) = executeWithTransientRetry(req, key, provider, operation, timeoutOverride)
            extractAnthropicText(raw) to metrics
        }.recoverCatching { err ->
            if (err is CancellationException) throw err
            if (err is LlmApiException) throw err
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            throw LlmApiException(
                kind = classifyFailureKind(err),
                elapsedMs = elapsedMs,
                message = classifyTransportOrParseError(err, key, elapsedMs),
                cause = err
            )
        }
    }

    private fun extractErrorMessage(raw: String): String {
        return runCatching {
            val j = JSONObject(raw)
            when {
                j.has("error") -> {
                    val e = j.get("error")
                    if (e is JSONObject) e.optString("message", raw.take(220)) else e.toString().take(220)
                }
                j.has("message") -> j.optString("message", raw.take(220))
                else -> raw.take(220)
            }
        }.getOrDefault(raw.take(220).ifBlank { "Ошибка запроса" })
    }

    internal fun parseNumberedTranslation(raw: String): Pair<String?, Map<Int, String>> {
        var title: String? = null
        val map = linkedMapOf<Int, String>()
        var currentKey: String? = null
        val buffer = StringBuilder()

        fun flush() {
            val key = currentKey ?: return
            val value = buffer.toString().trim()
            if (value.isNotEmpty()) {
                if (key == "TITLE") {
                    title = value
                } else {
                    key.toIntOrNull()?.let { idx -> map[idx] = value }
                }
            }
            buffer.clear()
        }

        for (line in raw.lines()) {
            val match = markerRegex.matchEntire(line.trim())
            if (match != null) {
                flush()
                currentKey = match.groupValues[1]
                val rest = match.groupValues[2].trim()
                if (rest.isNotEmpty()) buffer.append(rest)
            } else if (currentKey != null) {
                if (line.isNotBlank()) {
                    if (buffer.isNotEmpty()) buffer.append('\n')
                    buffer.append(line.trim())
                }
            }
        }
        flush()
        return title to map
    }

    private val novelCacheMutex = Mutex()
    private val tmpSeq = AtomicLong(0L)

    internal fun novelCacheFileName(sourceUrl: String, targetLang: String): String {
        val material = sourceUrl.trim().trimEnd('/') + "\n" + targetLang.trim().lowercase()
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return "novel_$hex.json"
    }

    internal fun legacyNovelCacheFileName(sourceUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceUrl.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return "novel_$hex.json"
    }

    private fun novelCacheDir(context: Context): File =
        File(context.filesDir, "ql_translations").apply { if (!exists()) mkdirs() }

    internal fun loadNovelCacheFromFile(file: File): CachedNovelTranslation? {
        if (!file.isFile) return null
        if (file.length() <= 2L) {
            runCatching { file.delete() }
            return null
        }
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val title = json.optString("title", "").takeIf { it.isNotBlank() }
            val map = mutableMapOf<Int, String>()
            val pObj = json.optJSONObject("paragraphs") ?: return@runCatching null
            val keys = pObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val idx = k.toIntOrNull() ?: continue
                val v = pObj.optString(k, "")
                if (v.isNotBlank()) map[idx] = v
            }
            if (map.isEmpty()) null else CachedNovelTranslation(title, map)
        }.getOrElse {
            runCatching { file.delete() }
            null
        }
    }

    internal fun saveNovelCacheAtomically(
        file: File,
        sourceUrl: String,
        targetLang: String,
        translatedTitle: String?,
        paragraphs: Map<Int, String>
    ): Boolean {
        val parent = file.parentFile ?: return false
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${file.name}.tmp.${tmpSeq.incrementAndGet()}")
        return runCatching {
            val pObj = JSONObject()
            for ((idx, text) in paragraphs) {
                if (text.isNotBlank()) pObj.put(idx.toString(), text)
            }
            val root = JSONObject().apply {
                put("url", sourceUrl)
                put("targetLang", targetLang)
                if (!translatedTitle.isNullOrBlank()) put("title", translatedTitle)
                put("paragraphs", pObj)
                put("savedAt", System.currentTimeMillis())
            }
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (tmp.renameTo(file)) {
                true
            } else if (!file.exists()) {
                tmp.copyTo(file, overwrite = false)
                tmp.delete()
                true
            } else {
                tmp.delete()
                false
            }
        }.getOrElse {
            runCatching { tmp.delete() }
            false
        }
    }

    suspend fun loadCachedNovelTranslation(
        context: Context,
        sourceUrl: String,
        targetLang: String = "Русский"
    ): CachedNovelTranslation? = withContext(Dispatchers.IO) {
        novelCacheMutex.withLock {
            val dir = novelCacheDir(context)
            val langFile = File(dir, novelCacheFileName(sourceUrl, targetLang))
            loadNovelCacheFromFile(langFile)?.let { return@withLock it }
            // Upgrade migration fallback for <=v4.9.4 cache files without targetLang in key
            if (targetLang.equals("Русский", ignoreCase = true)) {
                val legacyFile = File(dir, legacyNovelCacheFileName(sourceUrl))
                return@withLock loadNovelCacheFromFile(legacyFile)
            }
            null
        }
    }

    suspend fun saveCachedNovelTranslation(
        context: Context,
        sourceUrl: String,
        translatedTitle: String?,
        paragraphs: Map<Int, String>,
        targetLang: String = "Русский"
    ) = withContext(Dispatchers.IO) {
        if (paragraphs.isEmpty()) return@withContext
        novelCacheMutex.withLock {
            val file = File(novelCacheDir(context), novelCacheFileName(sourceUrl, targetLang))
            saveNovelCacheAtomically(file, sourceUrl, targetLang, translatedTitle, paragraphs)
        }
    }
}
