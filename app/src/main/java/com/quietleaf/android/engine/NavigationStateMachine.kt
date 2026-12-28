package com.quietleaf.android.engine

import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.SavedReadingRef

/**
 * Pure-JVM navigation state machine enforcing strict separation between:
 *  A. History ("Недавние") — display + explicit manual launch only.
 *  B. Saved Reading Session — resumable metadata, restored only on explicit "Продолжить чтение".
 *  C. Active Browser Session — independent browsing state, never hijacked by last read chapter.
 */
object NavigationStateMachine {
    const val DEFAULT_BROWSER_HOME_URL = "https://www.google.com"

    data class BrowserSessionSnapshot(
        val url: String = DEFAULT_BROWSER_HOME_URL,
        val domain: String = "",
        val scrollX: Int = 0,
        val scrollY: Int = 0,
        val historyIndex: Int = 0,
        val historySize: Int = 0
    )

    enum class BackAction {
        CLOSE_GLOSSARY,
        CLOSE_SIDEBAR,
        CLOSE_SETTINGS,
        CLOSE_NOVEL_READER,
        BROWSER_GO_BACK,
        EXIT_BROWSER_TO_HOME,
        RETURN_HOME,
        SYSTEM_EXIT
    }

    enum class ContentOrigin {
        HOME,
        BROWSER,
        RECENTS,
        LIBRARY
    }

    data class NavState(
        val destination: AppDestination = AppDestination.HOME,
        val previousDestination: AppDestination = AppDestination.HOME,
        val activeChatId: String? = null,
        val browserUrl: String = DEFAULT_BROWSER_HOME_URL,
        val browserSessionId: Int = 1,
        val browserNavRequestSeq: Long = 1L,
        val browserSessionActive: Boolean = false,
        val browserSnapshot: BrowserSessionSnapshot = BrowserSessionSnapshot(),
        val browserOriginDestination: AppDestination = AppDestination.HOME,
        val contentOrigin: ContentOrigin = ContentOrigin.HOME,
        val returnToBrowserOnClose: Boolean = false,
        val autoExtractKind: String? = null,
        val autoExtractRequestId: Long = 0L,
        val activeNovelUrl: String? = null,
        val resumableNovelRef: SavedReadingRef? = null,
        val sessionNonce: Int = 0
    )

    private fun resolveBrowserOrigin(state: NavState): AppDestination = when (state.destination) {
        AppDestination.BROWSER -> state.browserOriginDestination
        AppDestination.SETTINGS -> state.previousDestination.takeIf {
            it != AppDestination.SETTINGS && it != AppDestination.BROWSER
        } ?: AppDestination.HOME
        AppDestination.NOVEL_READER -> if (state.activeNovelUrl == null) AppDestination.NOVEL_READER else AppDestination.HOME
        AppDestination.HOME -> AppDestination.HOME
    }

    /**
     * Strictly separates system Back button actions:
     *  A. Close reader -> return to preserved/source browser page
     *  B. Back in browser -> WebView.goBack()
     *  C. Exit browser -> return to opening screen (preserving session)
     */
    fun resolveSystemBack(
        state: NavState,
        glossaryOpen: Boolean,
        sidebarOpen: Boolean,
        browserCanGoBack: Boolean
    ): BackAction = when {
        glossaryOpen -> BackAction.CLOSE_GLOSSARY
        sidebarOpen -> BackAction.CLOSE_SIDEBAR
        state.destination == AppDestination.SETTINGS -> BackAction.CLOSE_SETTINGS
        state.destination == AppDestination.NOVEL_READER &&
            (state.returnToBrowserOnClose || !state.activeNovelUrl.isNullOrBlank()) -> BackAction.CLOSE_NOVEL_READER
        state.destination == AppDestination.BROWSER && browserCanGoBack -> BackAction.BROWSER_GO_BACK
        state.destination == AppDestination.BROWSER -> BackAction.EXIT_BROWSER_TO_HOME
        state.destination != AppDestination.HOME -> BackAction.RETURN_HOME
        else -> BackAction.SYSTEM_EXIT
    }

    /** Updates saved URL/scroll/history snapshot without incrementing browserSessionId or triggering reload. */
    fun updateBrowserSnapshot(state: NavState, snapshot: BrowserSessionSnapshot): NavState {
        val nextUrl = if (state.browserSessionActive && state.autoExtractKind == null && snapshot.url.isNotBlank()) {
            snapshot.url
        } else {
            state.browserUrl
        }
        return state.copy(
            browserUrl = nextUrl,
            browserSnapshot = snapshot
        )
    }

    /**
     * Explicit "Браузер" button from Sidebar/Home ALWAYS opens the browser start page
     * and never resurrects a previously visited or read chapter.
     */
    fun openBrowserStartPage(state: NavState): NavState =
        state.copy(
            destination = AppDestination.BROWSER,
            browserUrl = DEFAULT_BROWSER_HOME_URL,
            browserSnapshot = BrowserSessionSnapshot(),
            browserSessionId = state.browserSessionId + 1,
            browserNavRequestSeq = state.browserNavRequestSeq + 1L,
            browserSessionActive = true,
            browserOriginDestination = resolveBrowserOrigin(state),
            contentOrigin = ContentOrigin.BROWSER,
            activeNovelUrl = null,
            autoExtractKind = null
        )

    fun openBrowserSection(state: NavState): NavState {
        val originDest = resolveBrowserOrigin(state)
        return if (state.browserSessionActive && state.browserUrl.isNotBlank()) {
            state.copy(
                destination = AppDestination.BROWSER,
                browserOriginDestination = originDest,
                contentOrigin = ContentOrigin.BROWSER,
                activeNovelUrl = null,
                autoExtractKind = null
            )
        } else {
            state.copy(
                destination = AppDestination.BROWSER,
                browserUrl = DEFAULT_BROWSER_HOME_URL,
                browserSessionId = state.browserSessionId + 1,
                browserNavRequestSeq = state.browserNavRequestSeq + 1L,
                browserSessionActive = true,
                browserOriginDestination = originDest,
                contentOrigin = ContentOrigin.BROWSER,
                activeNovelUrl = null,
                autoExtractKind = null
            )
        }
    }

    fun openNovelSection(state: NavState): NavState =
        state.copy(
            destination = AppDestination.NOVEL_READER,
            autoExtractKind = null
        )

    fun openSettings(state: NavState): NavState {
        val prev = if (state.destination != AppDestination.SETTINGS) {
            state.destination
        } else {
            state.previousDestination
        }
        return state.copy(
            destination = AppDestination.SETTINGS,
            previousDestination = prev
        )
    }

    fun closeSettings(state: NavState): NavState {
        val target = if (state.previousDestination == AppDestination.SETTINGS) {
            AppDestination.HOME
        } else {
            state.previousDestination
        }
        return state.copy(destination = target)
    }

    fun returnHome(state: NavState): NavState {
        val cameFromReader = state.destination == AppDestination.NOVEL_READER
        return if (cameFromReader && !state.browserSessionActive) {
            state.copy(
                destination = AppDestination.HOME,
                activeNovelUrl = null,
                returnToBrowserOnClose = false,
                browserUrl = DEFAULT_BROWSER_HOME_URL,
                browserSessionActive = false,
                browserSessionId = state.browserSessionId + 1,
                browserNavRequestSeq = state.browserNavRequestSeq + 1L,
                browserSnapshot = BrowserSessionSnapshot(),
                autoExtractKind = null
            )
        } else {
            state.copy(
                destination = AppDestination.HOME,
                activeNovelUrl = null,
                returnToBrowserOnClose = false,
                autoExtractKind = null
            )
        }
    }

    fun closeNovelReader(state: NavState): NavState {
        return if (state.returnToBrowserOnClose && state.browserSessionActive) {
            state.copy(
                destination = AppDestination.BROWSER,
                activeNovelUrl = null,
                returnToBrowserOnClose = false,
                autoExtractKind = null
            )
        } else {
            state.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = null,
                returnToBrowserOnClose = false,
                browserUrl = DEFAULT_BROWSER_HOME_URL,
                browserSessionActive = false,
                browserSessionId = state.browserSessionId + 1,
                browserNavRequestSeq = state.browserNavRequestSeq + 1L,
                browserSnapshot = BrowserSessionSnapshot(),
                autoExtractKind = null
            )
        }
    }

    fun exitBrowserBack(state: NavState): NavState {
        val target = if (state.browserOriginDestination == AppDestination.NOVEL_READER) {
            AppDestination.NOVEL_READER
        } else {
            AppDestination.HOME
        }
        return state.copy(
            destination = target,
            activeNovelUrl = null,
            returnToBrowserOnClose = false,
            autoExtractKind = null
        )
    }

    fun navigateBackFromNovelReader(state: NavState): NavState {
        val activeUrl = state.activeNovelUrl
        val cleared = state.copy(activeNovelUrl = null, returnToBrowserOnClose = false, autoExtractKind = null)
        return when {
            state.returnToBrowserOnClose && state.browserSessionActive -> {
                cleared.copy(destination = AppDestination.BROWSER)
            }
            state.returnToBrowserOnClose &&
                !state.browserSessionActive &&
                state.browserUrl.isNotBlank() &&
                state.browserUrl != DEFAULT_BROWSER_HOME_URL -> {
                val targetUrl = activeUrl?.takeIf { it.isNotBlank() } ?: state.browserUrl
                val needsLoad = targetUrl != state.browserUrl
                cleared.copy(
                    destination = AppDestination.BROWSER,
                    browserUrl = targetUrl,
                    browserNavRequestSeq = if (needsLoad) state.browserNavRequestSeq + 1L else state.browserNavRequestSeq,
                    browserSessionActive = true
                )
            }
            !activeUrl.isNullOrBlank() -> {
                cleared.copy(
                    destination = AppDestination.BROWSER,
                    browserUrl = activeUrl,
                    browserSessionId = state.browserSessionId + 1,
                    browserNavRequestSeq = state.browserNavRequestSeq + 1L,
                    browserSessionActive = true,
                    browserSnapshot = BrowserSessionSnapshot(url = activeUrl)
                )
            }
            else -> returnHome(state)
        }
    }

    fun onNovelChapterOpened(
        state: NavState,
        ref: SavedReadingRef,
        origin: ContentOrigin? = null
    ): NavState {
        val effectiveOrigin = origin ?: when {
            state.destination == AppDestination.BROWSER && state.browserSessionActive && state.autoExtractKind == null -> ContentOrigin.BROWSER
            state.destination == AppDestination.NOVEL_READER -> state.contentOrigin
            state.contentOrigin == ContentOrigin.RECENTS || state.contentOrigin == ContentOrigin.LIBRARY -> state.contentOrigin
            else -> ContentOrigin.HOME
        }
        val preserveBrowser = state.browserSessionActive && state.autoExtractKind == null && effectiveOrigin == ContentOrigin.BROWSER
        val preserveAutoLoadedWebView = !state.browserSessionActive &&
            state.destination == AppDestination.BROWSER &&
            state.browserUrl.isNotBlank() &&
            state.browserUrl != DEFAULT_BROWSER_HOME_URL
        return when {
            preserveBrowser -> state.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = ref.url,
                resumableNovelRef = ref,
                returnToBrowserOnClose = true,
                contentOrigin = effectiveOrigin,
                autoExtractKind = null
            )
            preserveAutoLoadedWebView -> state.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = ref.url,
                resumableNovelRef = ref,
                returnToBrowserOnClose = true,
                contentOrigin = effectiveOrigin,
                autoExtractKind = null
            )
            !state.browserSessionActive -> state.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = ref.url,
                resumableNovelRef = ref,
                returnToBrowserOnClose = false,
                contentOrigin = effectiveOrigin,
                browserOriginDestination = resolveBrowserOrigin(state),
                browserUrl = DEFAULT_BROWSER_HOME_URL,
                browserSessionActive = false,
                browserSessionId = state.browserSessionId + 1,
                browserNavRequestSeq = state.browserNavRequestSeq + 1L,
                browserSnapshot = BrowserSessionSnapshot(),
                autoExtractKind = null
            )
            else -> state.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = ref.url,
                resumableNovelRef = ref,
                returnToBrowserOnClose = false,
                contentOrigin = effectiveOrigin,
                browserOriginDestination = resolveBrowserOrigin(state),
                autoExtractKind = null
            )
        }
    }

    fun openExplicitUrlInBrowser(
        state: NavState,
        url: String,
        autoExtractKind: String?,
        nextRequestId: Long,
        fromReaderPreview: Boolean = false,
        origin: ContentOrigin = ContentOrigin.BROWSER
    ): NavState =
        state.copy(
            destination = AppDestination.BROWSER,
            browserUrl = url,
            browserSnapshot = if (origin == ContentOrigin.RECENTS) state.browserSnapshot else BrowserSessionSnapshot(url = url),
            browserSessionId = state.browserSessionId + 1,
            browserNavRequestSeq = state.browserNavRequestSeq + 1L,
            browserSessionActive = (autoExtractKind == null && !fromReaderPreview),
            browserOriginDestination = resolveBrowserOrigin(state),
            contentOrigin = origin,
            autoExtractKind = autoExtractKind,
            autoExtractRequestId = if (autoExtractKind != null) nextRequestId else state.autoExtractRequestId,
            activeNovelUrl = null
        )

    fun consumeAutoExtract(state: NavState, requestId: Long): NavState {
        return if (requestId == state.autoExtractRequestId) {
            state.copy(autoExtractKind = null)
        } else {
            state
        }
    }

    fun openRecentChat(
        state: NavState,
        chat: ChatSession,
        nextRequestId: Long
    ): NavState {
        if (chat.url.isBlank()) {
            return createNewChat(state, chat.id)
        }
        val extractKind = if (chat.kind == "novel") "novel" else null
        return openExplicitUrlInBrowser(
            state = state.copy(
                activeChatId = chat.id,
                returnToBrowserOnClose = false,
                sessionNonce = state.sessionNonce + 1,
                browserSnapshot = BrowserSessionSnapshot(
                    url = chat.browserPage.ifBlank { chat.url },
                    scrollX = chat.scrollX,
                    scrollY = chat.scrollY
                )
            ),
            url = chat.url,
            autoExtractKind = extractKind,
            nextRequestId = nextRequestId,
            origin = ContentOrigin.RECENTS
        )
    }

    fun resumeNovel(
        state: NavState,
        hasInMemoryChapter: Boolean,
        nextRequestId: Long
    ): NavState {
        val ref = state.resumableNovelRef ?: return state
        return if (hasInMemoryChapter) {
            state.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = ref.url,
                autoExtractKind = null
            )
        } else {
            openExplicitUrlInBrowser(
                state = state,
                url = ref.url,
                autoExtractKind = "novel",
                nextRequestId = nextRequestId
            )
        }
    }

    fun createNewChat(state: NavState, newChatId: String): NavState =
        state.copy(
            destination = AppDestination.HOME,
            activeChatId = newChatId,
            activeNovelUrl = null,
            browserUrl = DEFAULT_BROWSER_HOME_URL,
            browserSessionActive = false,
            browserOriginDestination = AppDestination.HOME,
            contentOrigin = ContentOrigin.HOME,
            browserSessionId = state.browserSessionId + 1,
            browserNavRequestSeq = state.browserNavRequestSeq + 1L,
            browserSnapshot = BrowserSessionSnapshot(),
            returnToBrowserOnClose = false,
            autoExtractKind = null,
            sessionNonce = state.sessionNonce + 1
        )
}
