package com.quietleaf.android.engine

import com.quietleaf.android.security.SecurityGuard
import kotlin.math.max

enum class BrowserNavAction {
    ALLOW,
    BLOCK_EXTERNAL_APP,
    BLOCK_UNSAFE_SCHEME
}

enum class BrowserErrorKind {
    DNS,
    OFFLINE,
    TIMEOUT,
    SSL,
    REDIRECT_LOOP,
    HTTP_FORBIDDEN,
    HTTP_RATE_LIMIT,
    HTTP_NOT_FOUND,
    HTTP_SERVER,
    ACCESS_BLOCKED,
    CLEARTEXT_BLOCKED,
    GENERIC
}

data class BrowserLoadError(
    val kind: BrowserErrorKind,
    val message: String,
    val canRetry: Boolean = true
)

data class BrowserAddressState(
    val committedUrl: String,
    val inputText: String = committedUrl,
    val isEditing: Boolean = false,
    val lastRequestedLoadUrl: String = "",
    val lastHandledExternalSeq: Long = 0L,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isChallengePage: Boolean = false,
    val loadError: BrowserLoadError? = null
)

data class AddressTransition(
    val state: BrowserAddressState,
    val loadUrlCommand: String? = null,
    val feedback: String? = null
)

/**
 * Pure-JVM single source of truth for browser address-bar stability,
 * navigation classification, passive CAPTCHA/challenge detection,
 * and structured network/HTTP error mapping.
 *
 * NOTE: Never bypasses CAPTCHAs or anti-bot checks. Challenge detection is
 * strictly passive so the app pauses auto-extraction and lets the user
 * complete verification manually inside the standard WebView session.
 */
object BrowserSessionController {
    private val challengeUrlRegex = Regex(
        """(/cdn-cgi/challenge|/cdn-cgi/bm/|/sorry/|/showcaptcha|__cf_chl_|challenges\.cloudflare\.com)""",
        RegexOption.IGNORE_CASE
    )
    private val challengeTitleRegex = Regex(
        """(just a moment|attention required|checking your browser|verify you are human|один момент|проверка браузера|я не робот|smartcaptcha|recaptcha|hcaptcha|выполнение\s+проверки|проверк[аи]\s+безопасности|проверяет,\s*что\s+вы\s+не\s+бот)""",
        RegexOption.IGNORE_CASE
    )
    private val accessBlockTitleRegex = Regex(
        """(код ошибки 1020|error\s+1020|error\s+1015|error\s+1009|access denied.*cloudflare|cloudflare.*access denied|ddos-guard|stormwall|you have been blocked)""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeCompareUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val scheme = SecurityGuard.extractScheme(trimmed)
        if (scheme != "http" && scheme != "https") return trimmed
        val schemeSep = trimmed.indexOf("://")
        if (schemeSep < 0) return trimmed
        // Strip trailing slash on path-only URLs without query/fragment so /chapter-1 and /chapter-1/ match
        return if (!trimmed.contains('?') && !trimmed.contains('#')) {
            trimmed.trimEnd('/')
        } else {
            trimmed
        }
    }

    /**
     * Upgrades remote `http://` URLs to `https://` while leaving `https://`
     * and local/LAN endpoints (`localhost`, `127.0.0.1`, `192.168.x.x`, etc.) untouched.
     */
    fun upgradeHttpToHttpsIfRemote(url: String): String? {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return null
        if (!SecurityGuard.isSafeWebUrl(trimmed)) return null
        val host = SecurityGuard.extractHost(trimmed)
        if (host.isBlank() || SecurityGuard.isLocalHost(host)) return null
        return "https://" + trimmed.substring(7)
    }

    /**
     * Classifies a WebView navigation request:
     * - Blocks external app links (Telegram, WhatsApp, Discord, etc.) on all frames.
     * - Allows about:blank / about:srcdoc / blob:https:// ONLY in subframes so CAPTCHA and JS widgets work.
     * - Allows standard HTTP/HTTPS URLs (including non-ASCII paths).
     * - Blocks file://, content://, javascript:, data:, main-frame blob:, intent://, etc.
     */
    fun classifyNavigation(url: String, isForMainFrame: Boolean): BrowserNavAction {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return BrowserNavAction.BLOCK_UNSAFE_SCHEME
        val lower = trimmed.lowercase()
        if (!isForMainFrame) {
            if (lower == "about:blank" || lower == "about:srcdoc") {
                return BrowserNavAction.ALLOW
            }
            if (lower.startsWith("blob:https://") && trimmed.none { it == '\r' || it == '\n' || it == '\u0000' }) {
                return BrowserNavAction.ALLOW
            }
        }
        if (PageContentClassifier.isBlockedExternalAppUrl(trimmed)) {
            return BrowserNavAction.BLOCK_EXTERNAL_APP
        }
        if (!SecurityGuard.isSafeWebUrl(trimmed)) {
            return BrowserNavAction.BLOCK_UNSAFE_SCHEME
        }
        return BrowserNavAction.ALLOW
    }

    /**
     * Passively detects anti-bot/CAPTCHA challenge pages so auto-extraction pauses
     * and the UI can instruct the user to solve verification manually.
     */
    fun detectChallengePage(url: String, title: String, httpStatus: Int? = null): Boolean {
        if (challengeUrlRegex.containsMatchIn(url)) return true
        if (challengeTitleRegex.containsMatchIn(title)) return true
        if (httpStatus == 403 || httpStatus == 503 || httpStatus == 429) {
            if (challengeTitleRegex.containsMatchIn(title) || challengeUrlRegex.containsMatchIn(url)) {
                return true
            }
        }
        return false
    }

    /**
     * Passively detects hard WAF/Cloudflare access blocks (e.g. Error 1020 / DDoS-Guard)
     * without attempting any bypass, so the app informs the user clearly.
     */
    fun detectAccessBlock(url: String, title: String, httpStatus: Int? = null): BrowserLoadError? {
        if (detectChallengePage(url, title, httpStatus)) return null
        if (accessBlockTitleRegex.containsMatchIn(title)) {
            return BrowserLoadError(
                kind = BrowserErrorKind.ACCESS_BLOCKED,
                message = "Сайт ограничил доступ через Cloudflare/WAF — откройте во внешнем браузере",
                canRetry = true
            )
        }
        return null
    }

    fun classifyWebError(errorCode: Int, description: String): BrowserLoadError {
        val descLow = description.lowercase()
        return when {
            errorCode == -11 || descLow.contains("ssl") || descLow.contains("cert") -> BrowserLoadError(
                kind = BrowserErrorKind.SSL,
                message = "Ошибка SSL-сертификата — соединение отклонено",
                canRetry = false
            )
            descLow.contains("err_cleartext_not_permitted") -> BrowserLoadError(
                kind = BrowserErrorKind.CLEARTEXT_BLOCKED,
                message = "Сайт использует небезопасный HTTP — заблокировано",
                canRetry = false
            )
            descLow.contains("err_internet_disconnected") || descLow.contains("network_changed") -> BrowserLoadError(
                kind = BrowserErrorKind.OFFLINE,
                message = "Нет подключения к интернету",
                canRetry = true
            )
            errorCode == -2 || descLow.contains("name_not_resolved") || descLow.contains("host lookup") -> BrowserLoadError(
                kind = BrowserErrorKind.DNS,
                message = "Не удалось найти сайт (ошибка DNS)",
                canRetry = true
            )
            errorCode == -8 || descLow.contains("timed_out") || descLow.contains("timeout") -> BrowserLoadError(
                kind = BrowserErrorKind.TIMEOUT,
                message = "Превышено время ожидания ответа сайта",
                canRetry = true
            )
            errorCode == -9 || descLow.contains("too_many_redirects") || descLow.contains("redirect") -> BrowserLoadError(
                kind = BrowserErrorKind.REDIRECT_LOOP,
                message = "Слишком много перенаправлений на сайте",
                canRetry = true
            )
            errorCode == -6 || descLow.contains("connection_refused") || descLow.contains("connection_reset") -> BrowserLoadError(
                kind = BrowserErrorKind.OFFLINE,
                message = "Не удалось подключиться к серверу",
                canRetry = true
            )
            else -> BrowserLoadError(
                kind = BrowserErrorKind.GENERIC,
                message = "Не удалось загрузить страницу",
                canRetry = true
            )
        }
    }

    /**
     * Classifies main-frame HTTP error codes (>= 400).
     * Returns null when the response is an interactive challenge page so the user
     * can manually complete verification instead of seeing an error blocker.
     */
    fun classifyHttpError(statusCode: Int, url: String, title: String = ""): BrowserLoadError? {
        if (statusCode < 400) return null
        detectAccessBlock(url, title, statusCode)?.let { return it }
        if ((statusCode == 403 || statusCode == 429 || statusCode == 503) &&
            detectChallengePage(url, title, statusCode)
        ) {
            return null
        }
        return when (statusCode) {
            403 -> BrowserLoadError(
                kind = BrowserErrorKind.HTTP_FORBIDDEN,
                message = "Доступ к сайту ограничен (HTTP 403) — возможна проверка",
                canRetry = true
            )
            429 -> BrowserLoadError(
                kind = BrowserErrorKind.HTTP_RATE_LIMIT,
                message = "Слишком много запросов (HTTP 429) — подождите и повторите",
                canRetry = true
            )
            404 -> BrowserLoadError(
                kind = BrowserErrorKind.HTTP_NOT_FOUND,
                message = "Страница не найдена (HTTP 404)",
                canRetry = true
            )
            in 500..599 -> BrowserLoadError(
                kind = BrowserErrorKind.HTTP_SERVER,
                message = "Ошибка сервера (HTTP $statusCode)",
                canRetry = true
            )
            else -> BrowserLoadError(
                kind = BrowserErrorKind.GENERIC,
                message = "Ошибка загрузки (HTTP $statusCode)",
                canRetry = true
            )
        }
    }

    fun onFocusChanged(state: BrowserAddressState, focused: Boolean): BrowserAddressState {
        return if (focused) {
            state.copy(isEditing = true)
        } else {
            state.copy(
                isEditing = false,
                inputText = state.committedUrl
            )
        }
    }

    fun onUserTyping(state: BrowserAddressState, text: String): BrowserAddressState =
        state.copy(isEditing = true, inputText = text)

    fun onSubmitInput(state: BrowserAddressState): AddressTransition {
        val raw = state.inputText
        if (PageContentClassifier.isBlockedExternalAppUrl(raw)) {
            return AddressTransition(
                state = state.copy(isEditing = false, inputText = state.committedUrl),
                loadUrlCommand = null,
                feedback = "Переход в стороннее приложение заблокирован"
            )
        }
        val target = SecurityGuard.normalizeBrowserInput(raw)
        if (PageContentClassifier.isBlockedExternalAppUrl(target)) {
            return AddressTransition(
                state = state.copy(isEditing = false, inputText = state.committedUrl),
                loadUrlCommand = null,
                feedback = "Переход в стороннее приложение заблокирован"
            )
        }
        val next = state.copy(
            committedUrl = target,
            inputText = target,
            isEditing = false,
            lastRequestedLoadUrl = target,
            isLoading = true,
            progress = 5,
            isChallengePage = false,
            loadError = null
        )
        return AddressTransition(state = next, loadUrlCommand = target)
    }

    /**
     * Handles an external navigation request from ViewModel/NavigationStateMachine.
     * Deduplicates against lastHandledExternalSeq and lastRequestedLoadUrl to eliminate
     * echo/duplicate loadUrl loops when WebView reports URL changes back to ViewModel.
     */
    fun onExternalNavigationRequest(
        state: BrowserAddressState,
        url: String,
        requestSeq: Long
    ): AddressTransition {
        if (requestSeq <= state.lastHandledExternalSeq) {
            return AddressTransition(state = state)
        }
        val action = classifyNavigation(url, isForMainFrame = true)
        if (action == BrowserNavAction.BLOCK_EXTERNAL_APP) {
            return AddressTransition(
                state = state.copy(lastHandledExternalSeq = requestSeq),
                feedback = "Переход в стороннее приложение заблокирован"
            )
        }
        if (action == BrowserNavAction.BLOCK_UNSAFE_SCHEME) {
            return AddressTransition(
                state = state.copy(lastHandledExternalSeq = requestSeq),
                feedback = "Небезопасная ссылка заблокирована"
            )
        }
        if (normalizeCompareUrl(url) == normalizeCompareUrl(state.lastRequestedLoadUrl)) {
            return AddressTransition(state = state.copy(lastHandledExternalSeq = requestSeq))
        }
        val next = state.copy(
            committedUrl = url,
            inputText = if (state.isEditing) state.inputText else url,
            lastRequestedLoadUrl = url,
            lastHandledExternalSeq = requestSeq,
            isLoading = true,
            progress = 5,
            isChallengePage = false,
            loadError = null
        )
        return AddressTransition(state = next, loadUrlCommand = url)
    }

    /**
     * Called from WebViewClient.onPageStarted.
     * Intentionally does NOT overwrite inputText to prevent redirect jitter and
     * preserve whatever the user is typing in the address bar.
     */
    fun onPageStarted(
        state: BrowserAddressState,
        url: String?,
        canBack: Boolean,
        canFwd: Boolean
    ): BrowserAddressState {
        return state.copy(
            isLoading = true,
            progress = max(state.progress, 5),
            canGoBack = canBack,
            canGoForward = canFwd,
            loadError = null
        )
    }

    /**
     * Called when a URL actually commits (onPageCommitVisible, SPA pushState, or onPageFinished).
     * Never overwrites inputText while the user is editing.
     */
    fun onUrlCommitted(
        state: BrowserAddressState,
        url: String?,
        title: String,
        canBack: Boolean,
        canFwd: Boolean
    ): BrowserAddressState {
        val validUrl = url?.takeIf { classifyNavigation(it, isForMainFrame = true) == BrowserNavAction.ALLOW }
        val nextCommitted = validUrl ?: state.committedUrl
        val nextRequested = validUrl ?: state.lastRequestedLoadUrl
        val nextInput = if (state.isEditing) state.inputText else nextCommitted
        val accessBlock = detectAccessBlock(nextCommitted, title)
        val challenge = accessBlock == null && detectChallengePage(nextCommitted, title)
        return state.copy(
            committedUrl = nextCommitted,
            inputText = nextInput,
            lastRequestedLoadUrl = nextRequested,
            canGoBack = canBack,
            canGoForward = canFwd,
            isChallengePage = challenge,
            loadError = accessBlock ?: state.loadError
        )
    }

    fun onPageFinished(
        state: BrowserAddressState,
        url: String?,
        title: String,
        canBack: Boolean,
        canFwd: Boolean
    ): BrowserAddressState =
        onUrlCommitted(state, url, title, canBack, canFwd).copy(
            isLoading = false,
            progress = 100
        )

    fun onProgressChanged(state: BrowserAddressState, newProgress: Int): BrowserAddressState {
        val clamped = newProgress.coerceIn(0, 100)
        return state.copy(
            progress = clamped,
            isLoading = clamped in 1..99
        )
    }

    fun onStopLoading(state: BrowserAddressState): BrowserAddressState =
        state.copy(isLoading = false, progress = 0)

    fun onError(state: BrowserAddressState, error: BrowserLoadError): BrowserAddressState =
        state.copy(isLoading = false, progress = 0, loadError = error)
}
