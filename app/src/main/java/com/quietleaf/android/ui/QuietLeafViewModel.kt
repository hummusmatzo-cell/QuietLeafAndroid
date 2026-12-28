package com.quietleaf.android.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.quietleaf.android.data.SettingsStore
import com.quietleaf.android.engine.AutoCacheManager
import com.quietleaf.android.engine.CacheCleanupReport
import com.quietleaf.android.engine.ChapterExporter
import com.quietleaf.android.engine.ExportContentMode
import com.quietleaf.android.engine.ExportFormat
import com.quietleaf.android.engine.LlmApiClient
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.engine.chapter.ChapterNavAction
import com.quietleaf.android.engine.chapter.ChapterNavigationEngine
import com.quietleaf.android.engine.chapter.ChapterNavigationResult
import com.quietleaf.android.engine.chapter.ChapterUrlResolver
import com.quietleaf.android.engine.chapter.InPlaceChapterLoader
import com.quietleaf.android.engine.chapter.NavigationStrategyKind
import com.quietleaf.android.model.ApiProfile
import com.quietleaf.android.model.ApiProfileManager
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.AppThemeMode
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryEntry
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.model.NovelChapterSession
import com.quietleaf.android.model.NovelParagraph
import com.quietleaf.android.model.NovelThemeTint
import com.quietleaf.android.model.NovelViewMode
import com.quietleaf.android.model.SavedReadingRef
import com.quietleaf.android.security.RuntimeIntegrity
import com.quietleaf.android.security.SecureKeyStore
import com.quietleaf.android.security.SecurityAuditSnapshot
import com.quietleaf.android.security.SecurityGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

data class MainUiState(
    val activeChatId: String? = null,
    val destination: AppDestination = AppDestination.HOME,
    val previousDestination: AppDestination = AppDestination.HOME,
    val browserUrl: String = NavigationStateMachine.DEFAULT_BROWSER_HOME_URL,
    val browserSessionId: Int = 1,
    val browserNavRequestSeq: Long = 1L,
    val browserSessionActive: Boolean = false,
    val browserSnapshot: NavigationStateMachine.BrowserSessionSnapshot = NavigationStateMachine.BrowserSessionSnapshot(),
    val browserOriginDestination: AppDestination = AppDestination.HOME,
    val contentOrigin: NavigationStateMachine.ContentOrigin = NavigationStateMachine.ContentOrigin.HOME,
    val returnToBrowserOnClose: Boolean = false,
    val autoExtractKind: String? = null,
    val autoExtractRequestId: Long = 0L,
    val novelChapter: NovelChapterSession? = null,
    val resumableNovelRef: SavedReadingRef? = null,
    val isTranslatingNovel: Boolean = false,
    val novelTranslateProgress: Float = 0f,
    val isSwitchingNovelChapter: Boolean = false,
    val apiTestRunning: Boolean = false,
    val apiTestStatus: String? = null,
    val fetchedModelsByProvider: Map<ApiProvider, List<String>> = emptyMap(),
    val modelPickerProvider: ApiProvider? = null,
    val statusBanner: String? = null,
    val novelStatusBanner: String? = null,
    val cacheReport: CacheCleanupReport? = null,
    val sessionNonce: Int = 0,
    val sidebarOpen: Boolean = false,
    val glossaryDialogOpen: Boolean = false,
    val temporarySession: Boolean = false,
    val securitySnapshot: SecurityAuditSnapshot = SecurityAuditSnapshot()
)

class QuietLeafViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)

    val settings: StateFlow<AppSettings> = store.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings()
    )

    val chatSessions: StateFlow<List<ChatSession>> = store.chatSessionsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val libraryEntries: StateFlow<List<LibraryEntry>> = store.libraryFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // Cancelled translations can still be writing partial results in finally.
    private val translationWriters = mutableSetOf<Job>()
    private var pendingExportBytes: ByteArray? = null
    private var novelTranslateJob: Job? = null
    private var novelSwitchJob: Job? = null
    private var novelNavVerifyJob: Job? = null
    private var apiTestJob: Job? = null
    private var wipingPrivacyData = false
    private var scrollSaveJob: Job? = null
    @Volatile private var pendingScrollSave: Pair<String, Int>? = null
    private val timedOutNovelChapters = mutableSetOf<String>()
    private val liveScrollPositions = mutableMapOf<String, Int>()
    // Only the active WebView stays live. Keep two recently suspended readers, never their Views.
    private val readers = linkedMapOf<String, NovelChapterSession>()
    private val recent = linkedMapOf<String, ChatSession>()

    private fun rememberChat(chat: ChatSession) {
        if (_uiState.value.temporarySession || wipingPrivacyData) return
        recent.remove(chat.id)
        recent[chat.id] = chat
        if (recent.size > 30) recent.remove(recent.keys.first())
        viewModelScope.launch { store.upsertChat(chat) }
    }

    private fun leaveChat() {
        flushPendingReadingProgress()
        val state = _uiState.value
        val id = state.activeChatId
        if (id != null && !state.temporarySession) {
            readers.remove(id)
            val novel = state.novelChapter?.let { it.copy(initialScrollIndex = liveScrollPositions[it.sourceUrl] ?: it.initialScrollIndex) }
            if (novel != null) readers[id] = novel
            if (readers.size > 2) readers.remove(readers.keys.first())
        }
        liveScrollPositions.clear()
        suspendedNovelChapter = null
        savedWebViewBundle = null
        savedBundleSessionId = -1
        cancelPendingChapterSwitches()
        novelNavVerifyJob?.cancel()
        novelTranslateJob?.cancel()
        novelTranslateJob = null
    }

    private var savedWebViewBundle: android.os.Bundle? = null
    private var savedBundleSessionId: Int = -1
    private var suspendedNovelChapter: NovelChapterSession? = null
    private val requestIdCounter = AtomicLong(0L)
    private val novelSwitchToken = AtomicLong(0L)

    init {
        viewModelScope.launch {
            store.migratePlaintextApiKeyIfNeeded()
            val initialCfg = runCatching { store.settingsFlow.first() }.getOrDefault(AppSettings())
            val snapshot = withContext(Dispatchers.IO) {
                RuntimeIntegrity.inspect(getApplication(), initialCfg.allowInsecureLocalHttp)
            }
            _uiState.update { it.copy(securitySnapshot = snapshot) }
        }
        // Defer startup disk cache pruning so cold launch UI renders without I/O contention
        viewModelScope.launch {
            delay(1_500L)
            val initialCfg = runCatching { store.settingsFlow.first() }.getOrDefault(AppSettings())
            val report = AutoCacheManager.autoPrune(getApplication(), initialCfg.autoCleanCacheMb)
            _uiState.update { it.copy(cacheReport = report) }
        }
        // Load resumable session metadata ONLY — never auto-navigate!
        viewModelScope.launch {
            store.lastNovelSessionFlow.collect { ref ->
                _uiState.update { it.copy(resumableNovelRef = ref) }
            }
        }
        // Auto-dismiss all transient notifications/banners after 5 seconds
        viewModelScope.launch {
            _uiState.map { it.statusBanner }.distinctUntilChanged().collectLatest { msg ->
                if (!msg.isNullOrBlank()) {
                    delay(5_000L)
                    _uiState.update { cur -> if (cur.statusBanner == msg) cur.copy(statusBanner = null) else cur }
                }
            }
        }
        viewModelScope.launch {
            _uiState.map { it.novelStatusBanner }.distinctUntilChanged().collectLatest { msg ->
                if (!msg.isNullOrBlank()) {
                    delay(5_000L)
                    _uiState.update { cur ->
                        if (cur.novelStatusBanner == msg && !cur.isTranslatingNovel && !cur.isSwitchingNovelChapter) {
                            cur.copy(novelStatusBanner = null)
                        } else {
                            cur
                        }
                    }
                }
            }
        }
    }

    private fun toNavState(state: MainUiState): NavigationStateMachine.NavState =
        NavigationStateMachine.NavState(
            destination = state.destination,
            previousDestination = state.previousDestination,
            activeChatId = state.activeChatId,
            browserUrl = state.browserUrl,
            browserSessionId = state.browserSessionId,
            browserNavRequestSeq = state.browserNavRequestSeq,
            browserSessionActive = state.browserSessionActive,
            browserSnapshot = state.browserSnapshot,
            browserOriginDestination = state.browserOriginDestination,
            contentOrigin = state.contentOrigin,
            returnToBrowserOnClose = state.returnToBrowserOnClose,
            autoExtractKind = state.autoExtractKind,
            autoExtractRequestId = state.autoExtractRequestId,
            activeNovelUrl = state.novelChapter?.sourceUrl,
            resumableNovelRef = state.resumableNovelRef,
            sessionNonce = state.sessionNonce
        )

    private fun applyNavState(state: MainUiState, nav: NavigationStateMachine.NavState): MainUiState {
        val nextNovel = if (nav.activeNovelUrl == null) {
            null
        } else if (state.novelChapter?.sourceUrl == nav.activeNovelUrl) {
            state.novelChapter
        } else if (suspendedNovelChapter?.sourceUrl == nav.activeNovelUrl) {
            suspendedNovelChapter
        } else {
            state.novelChapter
        }
        return state.copy(
            destination = nav.destination,
            previousDestination = nav.previousDestination,
            activeChatId = nav.activeChatId,
            browserUrl = nav.browserUrl,
            browserSessionId = nav.browserSessionId,
            browserNavRequestSeq = nav.browserNavRequestSeq,
            browserSessionActive = nav.browserSessionActive,
            browserSnapshot = nav.browserSnapshot,
            browserOriginDestination = nav.browserOriginDestination,
            contentOrigin = nav.contentOrigin,
            returnToBrowserOnClose = nav.returnToBrowserOnClose,
            autoExtractKind = nav.autoExtractKind,
            autoExtractRequestId = nav.autoExtractRequestId,
            novelChapter = nextNovel,
            resumableNovelRef = nav.resumableNovelRef,
            sessionNonce = nav.sessionNonce,
            sidebarOpen = false
        )
    }

    private fun suspendActiveChapters(state: MainUiState) {
        state.novelChapter?.let { suspendedNovelChapter = it }
    }

    fun setSidebarOpen(open: Boolean) {
        _uiState.update { it.copy(sidebarOpen = open) }
    }

    fun toggleSidebar() {
        _uiState.update { it.copy(sidebarOpen = !it.sidebarOpen) }
    }

    fun setGlossaryDialogOpen(open: Boolean) {
        _uiState.update { it.copy(glossaryDialogOpen = open, sidebarOpen = false) }
    }

    fun toggleTemporarySession() {
        leaveChat()
        _uiState.update { state ->
            val nav = NavigationStateMachine.createNewChat(toNavState(state), "").copy(activeChatId = null)
            applyNavState(state, nav).copy(
                temporarySession = !state.temporarySession,
                isTranslatingNovel = false
            )
        }
    }

    private fun cancelPendingChapterSwitches() {
        novelSwitchJob?.cancel()
        novelSwitchJob = null
        novelSwitchToken.incrementAndGet()
    }

    fun navigate(dest: AppDestination) {
        if (dest == AppDestination.BROWSER) {
            openBrowserStartPage()
            return
        }
        cancelPendingChapterSwitches()
        _uiState.update { state ->
            val nav = when (dest) {
                AppDestination.NOVEL_READER -> NavigationStateMachine.openNovelSection(toNavState(state))
                AppDestination.HOME -> {
                    suspendActiveChapters(state)
                    NavigationStateMachine.returnHome(toNavState(state))
                }
                AppDestination.SETTINGS -> NavigationStateMachine.openSettings(toNavState(state))
                AppDestination.BROWSER -> NavigationStateMachine.openBrowserStartPage(toNavState(state))
            }
            applyNavState(state, nav).copy(
                isSwitchingNovelChapter = false
            )
        }
        if (dest == AppDestination.SETTINGS) {
            refreshCacheReport()
            refreshSecurityAudit()
        }
    }

    fun getSavedWebViewBundle(sessionId: Int): android.os.Bundle? =
        if (savedBundleSessionId == sessionId) savedWebViewBundle else null

    fun onBrowserSnapshotCaptured(
        sessionId: Int,
        snapshot: NavigationStateMachine.BrowserSessionSnapshot,
        stateBundle: android.os.Bundle?
    ) {
        val state = _uiState.value
        if (state.browserSessionId != sessionId || state.temporarySession || wipingPrivacyData ||
            !SecurityGuard.isSafeWebUrl(snapshot.url) || state.autoExtractKind != null) return
        val id = state.activeChatId ?: return
        savedWebViewBundle = stateBundle
        savedBundleSessionId = sessionId
        _uiState.update { it.copy(browserSnapshot = snapshot,
            browserUrl = if (state.browserSessionActive) snapshot.url else it.browserUrl) }
        val old = recent[id] ?: chatSessions.value.firstOrNull { it.id == id } ?: return
        val web = state.destination == AppDestination.BROWSER && state.browserSessionActive
        // Persist only WebView's byte-array history, never arbitrary Parcel objects.
        val history = runCatching {
            val data = org.json.JSONObject()
            stateBundle?.keySet()?.forEach { key ->
                val bytes = stateBundle.getByteArray(key)
                if (bytes != null && bytes.size <= 131072) {
                    data.put(key, android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                }
            }
            data.toString().takeIf { data.length() > 0 && it.length <= 180000 }.orEmpty()
        }.getOrDefault("")
        rememberChat(old.copy(url = if (web) snapshot.url else old.url, kind = if (web) "web" else old.kind,
            browserPage = snapshot.url, scrollX = snapshot.scrollX, scrollY = snapshot.scrollY,
            history = history, updatedAt = System.currentTimeMillis()))
    }

    fun openBrowserStartPage() {
        cancelPendingChapterSwitches()
        savedWebViewBundle = null
        savedBundleSessionId = -1
        _uiState.update { state ->
            suspendActiveChapters(state)
            val nav = NavigationStateMachine.openBrowserStartPage(toNavState(state))
            applyNavState(state, nav).copy(isSwitchingNovelChapter = false)
        }
    }

    fun openBrowserSection() {
        cancelPendingChapterSwitches()
        _uiState.update { state ->
            suspendActiveChapters(state)
            val nav = NavigationStateMachine.openBrowserSection(toNavState(state))
            applyNavState(state, nav).copy(isSwitchingNovelChapter = false)
        }
    }

    fun closeNovelReader() {
        _uiState.value.novelChapter?.let { ch ->
            saveReadingProgress(ch.sourceUrl, liveScrollPositions[ch.sourceUrl] ?: ch.initialScrollIndex, immediate = true)
        }
        novelTranslateJob?.cancel()
        novelTranslateJob = null
        novelSwitchJob?.cancel()
        novelSwitchJob = null
        novelNavVerifyJob?.cancel()
        novelSwitchToken.incrementAndGet()
        _uiState.update { state ->
            state.novelChapter?.let { suspendedNovelChapter = it }
            val nav = NavigationStateMachine.closeNovelReader(toNavState(state))
            applyNavState(state, nav).copy(
                isTranslatingNovel = false,
                isSwitchingNovelChapter = false,
                novelStatusBanner = null
            )
        }
    }

    fun navigateBackFromNovelReader() {
        _uiState.value.novelChapter?.let { ch ->
            saveReadingProgress(ch.sourceUrl, liveScrollPositions[ch.sourceUrl] ?: ch.initialScrollIndex, immediate = true)
        }
        novelTranslateJob?.cancel()
        novelTranslateJob = null
        novelSwitchJob?.cancel()
        novelSwitchJob = null
        novelNavVerifyJob?.cancel()
        novelSwitchToken.incrementAndGet()
        _uiState.update { state ->
            state.novelChapter?.let { suspendedNovelChapter = it }
            val nav = NavigationStateMachine.navigateBackFromNovelReader(toNavState(state))
            applyNavState(state, nav).copy(
                isTranslatingNovel = false,
                isSwitchingNovelChapter = false,
                novelStatusBanner = null
            )
        }
    }

    fun exitBrowserBack() {
        cancelPendingChapterSwitches()
        _uiState.update { state ->
            suspendActiveChapters(state)
            val nav = NavigationStateMachine.exitBrowserBack(toNavState(state))
            applyNavState(state, nav).copy(isSwitchingNovelChapter = false)
        }
    }

    fun switchNovelChapterAction(action: ChapterNavAction) {
        val url = action.url?.trim()
        if (!url.isNullOrBlank()) {
            switchNovelChapterInPlace(url)
            return
        }
        val current = _uiState.value.novelChapter ?: return
        if (!action.isActionable) return
        saveReadingProgress(current.sourceUrl, liveScrollPositions[current.sourceUrl] ?: current.initialScrollIndex, immediate = true)
        novelSwitchJob?.cancel()
        novelTranslateJob?.cancel()
        val token = novelSwitchToken.incrementAndGet()
        _uiState.update {
            it.copy(isSwitchingNovelChapter = true, isTranslatingNovel = false, novelStatusBanner = "Загрузка главы…")
        }
        novelSwitchJob = viewModelScope.launch {
            try {
                val res = InPlaceChapterLoader.loadNovelChapter(
                    context = getApplication(),
                    targetUrl = current.sourceUrl,
                    temporarySession = _uiState.value.temporarySession,
                    nativeAction = action,
                    knownChapters = current.chapterList
                )
                if (novelSwitchToken.get() != token) return@launch
                res.onSuccess { loaded ->
                    openNovelInReader(loaded.title, loaded.url, loaded.paragraphs, loaded.nav)
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSwitchingNovelChapter = false,
                            novelStatusBanner = err.localizedMessage?.takeIf { s -> s.isNotBlank() } ?: "Не удалось переключить главу"
                        )
                    }
                }
            } finally {
                if (novelSwitchToken.get() == token) _uiState.update { it.copy(isSwitchingNovelChapter = false) }
            }
        }
    }

    fun switchNovelChapterInPlace(targetUrl: String) {
        val cleanUrl = targetUrl.trim()
        if (!SecurityGuard.isSafeWebUrl(cleanUrl) || PageContentClassifier.isBlockedExternalAppUrl(cleanUrl)) {
            _uiState.update { it.copy(novelStatusBanner = "Небезопасная или сторонняя ссылка главы") }
            return
        }
        val current = _uiState.value.novelChapter
        if (current != null) {
            saveReadingProgress(current.sourceUrl, liveScrollPositions[current.sourceUrl] ?: current.initialScrollIndex, immediate = true)
        }
        novelSwitchJob?.cancel()
        novelTranslateJob?.cancel()
        val token = novelSwitchToken.incrementAndGet()
        _uiState.update {
            it.copy(
                isSwitchingNovelChapter = true,
                isTranslatingNovel = false,
                novelStatusBanner = "Загрузка главы…"
            )
        }
        novelSwitchJob = viewModelScope.launch {
            try {
                val res = InPlaceChapterLoader.loadNovelChapter(
                    context = getApplication(),
                    targetUrl = cleanUrl,
                    temporarySession = _uiState.value.temporarySession,
                    knownChapters = current?.chapterList.orEmpty()
                )
                if (novelSwitchToken.get() != token) return@launch
                res.onSuccess { loaded ->
                    openNovelInReader(
                        title = loaded.title,
                        sourceUrl = loaded.url,
                        paragraphsRaw = loaded.paragraphs,
                        navResult = loaded.nav
                    )
                }.onFailure { err ->
                    val detail = err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "Не удалось загрузить главу — выберите из списка или откройте в браузере"
                    _uiState.update {
                        it.copy(
                            isSwitchingNovelChapter = false,
                            novelStatusBanner = detail
                        )
                    }
                }
            } finally {
                if (novelSwitchToken.get() == token) {
                    _uiState.update { it.copy(isSwitchingNovelChapter = false) }
                }
            }
        }
    }

    fun cancelNovelChapterSwitch() {
        novelSwitchJob?.cancel()
        novelSwitchJob = null
        novelSwitchToken.incrementAndGet()
        _uiState.update {
            it.copy(
                isSwitchingNovelChapter = false,
                novelStatusBanner = "Переключение главы отменено"
            )
        }
    }

    fun resumeNovelReading() {
        val state = _uiState.value
        val ref = state.resumableNovelRef ?: return
        val hasInMemory = suspendedNovelChapter?.sourceUrl == ref.url || state.novelChapter?.sourceUrl == ref.url
        val nextReqId = requestIdCounter.incrementAndGet()
        _uiState.update { cur ->
            val nav = NavigationStateMachine.resumeNovel(toNavState(cur), hasInMemory, nextReqId)
            applyNavState(cur, nav)
        }
    }

    fun onBrowserUrlChanged(url: String) {
        if (!SecurityGuard.isSafeWebUrl(url) || PageContentClassifier.isBlockedExternalAppUrl(url)) return
        _uiState.update { state ->
            if (state.destination == AppDestination.BROWSER && state.browserSessionActive && state.autoExtractKind == null) {
                state.copy(browserUrl = url)
            } else {
                state
            }
        }
    }

    fun refreshSecurityAudit() {
        viewModelScope.launch {
            val snap = RuntimeIntegrity.inspect(getApplication(), settings.value.allowInsecureLocalHttp)
            _uiState.update { it.copy(securitySnapshot = snap) }
        }
    }

    private fun refreshCacheReport() {
        viewModelScope.launch {
            val report = AutoCacheManager.autoPrune(getApplication(), settings.value.autoCleanCacheMb)
            _uiState.update { it.copy(cacheReport = report) }
        }
    }

    fun saveReadingProgress(sourceUrl: String, index: Int, immediate: Boolean = false) {
        if (sourceUrl.isBlank() || index < 0) return
        liveScrollPositions[sourceUrl] = index
        if (_uiState.value.temporarySession) return
        suspendedNovelChapter = suspendedNovelChapter?.let { ch ->
            if (ch.sourceUrl == sourceUrl) ch.copy(initialScrollIndex = index) else ch
        }
        val owner = _uiState.value.activeChatId
        val marker = sourceUrl to index
        pendingScrollSave = marker
        scrollSaveJob?.cancel()
        scrollSaveJob = viewModelScope.launch {
            if (!immediate) delay(600L)
            _uiState.update { state ->
                state.copy(
                    resumableNovelRef = state.resumableNovelRef?.let { r ->
                        if (r.url == sourceUrl) r.copy(scrollIndex = index) else r
                    }
                )
            }
            owner?.let { recent[it] }?.takeIf { it.url == sourceUrl }?.let { rememberChat(it.copy(readingIndex = index)) }
            store.persistReadingProgressAtomic(sourceUrl, index)
            if (pendingScrollSave == marker) pendingScrollSave = null
        }
    }

    fun flushPendingReadingProgress() {
        val pending = pendingScrollSave ?: return
        pendingScrollSave = null
        scrollSaveJob?.cancel()
        scrollSaveJob = null
        val (url, index) = pending
        if (_uiState.value.temporarySession || url.isBlank() || index < 0) return
        _uiState.value.activeChatId?.let { recent[it] }?.takeIf { it.url == url }?.let { rememberChat(it.copy(readingIndex = index)) }
        viewModelScope.launch(NonCancellable) {
            _uiState.update { state ->
                state.copy(
                    resumableNovelRef = state.resumableNovelRef?.let { r ->
                        if (r.url == url) r.copy(scrollIndex = index) else r
                    }
                )
            }
            store.persistReadingProgressAtomic(url, index)
        }
    }

    fun setStatusBanner(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
    }

    fun setNovelStatusBanner(message: String) {
        _uiState.update { it.copy(novelStatusBanner = message) }
    }

    fun toggleCurrentNovelFavorite() {
        val ch = _uiState.value.novelChapter ?: return
        viewModelScope.launch {
            store.toggleLibraryFavorite(ch.sourceUrl, ch.translatedTitle ?: ch.title, LibraryKind.NOVEL)
        }
    }

    fun toggleCurrentNovelBookmark() {
        val ch = _uiState.value.novelChapter ?: return
        viewModelScope.launch {
            store.toggleLibraryBookmark(ch.sourceUrl, ch.translatedTitle ?: ch.title, LibraryKind.NOVEL)
        }
    }

    fun openLibraryEntry(entry: LibraryEntry) {
        cancelPendingChapterSwitches()
        if (entry.kind == LibraryKind.NOVEL && suspendedNovelChapter?.sourceUrl == entry.url && entry.url.isNotBlank()) {
            _uiState.update { state ->
                suspendActiveChapters(state)
                val ref = state.resumableNovelRef?.takeIf { it.url == entry.url }
                    ?: SavedReadingRef(
                        url = entry.url,
                        title = entry.title,
                        kind = LibraryKind.NOVEL,
                        scrollIndex = suspendedNovelChapter?.initialScrollIndex ?: entry.scrollIndex
                    )
                val nav = NavigationStateMachine.onNovelChapterOpened(
                    toNavState(state),
                    ref,
                    origin = NavigationStateMachine.ContentOrigin.LIBRARY
                )
                applyNavState(state, nav).copy(statusBanner = null)
            }
            return
        }
        openUrlInBrowser(
            entry.url,
            autoExtractKind = "novel",
            origin = NavigationStateMachine.ContentOrigin.LIBRARY
        )
    }

    fun removeLibraryEntry(url: String) {
        viewModelScope.launch { store.removeLibraryEntry(url) }
    }

    fun finishChapterExport(uri: Uri?, format: ExportFormat) {
        val bytes = pendingExportBytes
        pendingExportBytes = null
        if (uri == null) return
        if (bytes == null) {
            setNovelStatusBanner("Данные экспорта утрачены. Повторите экспорт главы")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                val output = resolver.openOutputStream(uri) ?: error("Не удалось открыть файл")
                output.use { it.write(bytes) }
                setNovelStatusBanner("Глава экспортирована в $format")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setNovelStatusBanner("Ошибка экспорта: " + e.localizedMessage)
            }
        }
    }

    fun prepareChapterExport(format: ExportFormat, mode: ExportContentMode): String? {
        val chapter = _uiState.value.novelChapter ?: return null
        val displayTitle = chapter.translatedTitle ?: chapter.title
        val fileName = ChapterExporter.safeFileName(displayTitle, format.extension)
        val bytes = when (format) {
            ExportFormat.TXT -> ChapterExporter.buildTxt(chapter, mode)
            ExportFormat.EPUB -> {
                val epub = ChapterExporter.buildEpub(chapter, mode)
                if (!ChapterExporter.validateEpubBytes(epub)) {
                    _uiState.update { it.copy(novelStatusBanner = "Ошибка проверки EPUB-архива") }
                    return null
                }
                epub
            }
        }
        pendingExportBytes = bytes
        return fileName
    }

    fun cancelNovelTranslation() {
        novelTranslateJob?.cancel()
        novelTranslateJob = null
        _uiState.update {
            it.copy(
                isTranslatingNovel = false,
                novelStatusBanner = "Перевод остановлен"
            )
        }
    }

    fun closeSettings() {
        _uiState.update { state ->
            applyNavState(state, NavigationStateMachine.closeSettings(toNavState(state)))
        }
    }

    fun createNewChat() {
        leaveChat()
        timedOutNovelChapters.clear()
        val nextNonce = _uiState.value.sessionNonce + 1
        val newId = "chat_${System.currentTimeMillis()}_$nextNonce"
        val newChat = ChatSession(
            id = newId,
            title = "Новый чат",
            url = "",
            kind = "web",
            updatedAt = System.currentTimeMillis()
        )
        rememberChat(newChat)
        _uiState.update { state ->
            val nav = NavigationStateMachine.createNewChat(toNavState(state), newId)
            applyNavState(state, nav).copy(
                isTranslatingNovel = false,
                isSwitchingNovelChapter = false,
                statusBanner = null,
                novelStatusBanner = null
            )
        }
    }

    fun openChatSession(selected: ChatSession) {
        leaveChat()
        val state = _uiState.value
        val chat = recent[selected.id] ?: selected
        val cached = readers.remove(chat.id)
        suspendedNovelChapter = cached?.takeIf { chat.kind == "novel" && it.sourceUrl == chat.url }
        var nav = NavigationStateMachine.openRecentChat(toNavState(state), chat, requestIdCounter.incrementAndGet())
        val novel = suspendedNovelChapter
        if (novel != null) {
            nav = nav.copy(
                destination = AppDestination.NOVEL_READER,
                activeNovelUrl = novel.sourceUrl,
                autoExtractKind = null,
                browserUrl = chat.browserPage.ifBlank { chat.url },
                browserSessionActive = true,
                returnToBrowserOnClose = true
            )
        }
        if (chat.history.isNotEmpty() && nav.browserUrl == chat.browserPage) {
            savedWebViewBundle = runCatching {
                val data = org.json.JSONObject(chat.history)
                android.os.Bundle().apply {
                    data.keys().forEach { key -> putByteArray(key, android.util.Base64.decode(data.getString(key), android.util.Base64.DEFAULT)) }
                }
            }.getOrNull()
            savedBundleSessionId = nav.browserSessionId
        }
        _uiState.value = applyNavState(state.copy(novelChapter = null), nav).copy(
            temporarySession = false,
            isTranslatingNovel = false,
            isSwitchingNovelChapter = false,
            novelStatusBanner = null,
            statusBanner = null
        )
        rememberChat(chat.copy(updatedAt = System.currentTimeMillis()))
    }

    fun deleteChats(ids: Set<String>) {
        ids.forEach { recent.remove(it); readers.remove(it) }
        viewModelScope.launch { store.removeChats(ids) }
        if (_uiState.value.activeChatId in ids) {
            _uiState.update {
                it.copy(
                    activeChatId = null,
                    destination = AppDestination.HOME,
                    sessionNonce = it.sessionNonce + 1
                )
            }
        }
    }

    fun clearHistoryOnly() {
        viewModelScope.launch {
            recent.clear()
            readers.clear()
            store.clearHistoryOnly()
            _uiState.update { it.copy(statusBanner = "История посещений очищена") }
        }
    }

    fun openUrlInBrowser(
        url: String,
        autoExtractKind: String? = null,
        fromReaderPreview: Boolean = false,
        origin: NavigationStateMachine.ContentOrigin = NavigationStateMachine.ContentOrigin.BROWSER
    ) {
        cancelPendingChapterSwitches()
        val trimmed = url.trim()
        if (PageContentClassifier.isBlockedExternalAppUrl(trimmed)) {
            _uiState.update {
                it.copy(
                    statusBanner = "Переход в стороннее приложение заблокирован",
                    novelStatusBanner = if (autoExtractKind == "novel") "Переход в стороннее приложение заблокирован" else it.novelStatusBanner
                )
            }
            return
        }
        val normalized = SecurityGuard.normalizeBrowserInput(trimmed)
        if (PageContentClassifier.isBlockedExternalAppUrl(normalized)) {
            _uiState.update {
                it.copy(statusBanner = "Переход в стороннее приложение заблокирован")
            }
            return
        }
        val chatId = _uiState.value.activeChatId
            ?: "chat_${System.currentTimeMillis()}_${_uiState.value.sessionNonce + 1}"
        val existing = chatSessions.value.firstOrNull { it.id == chatId }
        val displayTitle = when {
            existing != null && existing.title.isNotBlank() && existing.title != "Новый чат" -> existing.title
            trimmed.isNotEmpty() && (trimmed.contains(' ') || !trimmed.contains('.')) -> trimmed
            else -> runCatching { Uri.parse(normalized).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: normalized
        }

        val nextReqId = requestIdCounter.incrementAndGet()
        _uiState.update { state ->
            suspendActiveChapters(state)
            val nav = NavigationStateMachine.openExplicitUrlInBrowser(
                state = toNavState(state).copy(activeChatId = chatId),
                url = normalized,
                autoExtractKind = autoExtractKind,
                nextRequestId = nextReqId,
                fromReaderPreview = fromReaderPreview,
                origin = origin
            )
            applyNavState(state, nav).copy(isSwitchingNovelChapter = false)
        }
        if (!_uiState.value.temporarySession && autoExtractKind == null && !fromReaderPreview) {
            rememberChat(ChatSession(chatId, displayTitle, normalized))
        }
    }

    fun consumeAutoExtract(requestId: Long) {
        _uiState.update { state ->
            applyNavState(state, NavigationStateMachine.consumeAutoExtract(toNavState(state), requestId))
        }
    }

    fun recordVisitedPage(title: String, url: String) {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
        val urlNorm = SettingsStore.normalizeHistoryUrl(url)
        if (urlNorm == "https://www.google.com" || urlNorm == "https://google.com") return
        if (SettingsStore.shouldSkipHistoryEntry(title, url)) return
        if (_uiState.value.temporarySession) return
        val state = _uiState.value
        if (!state.browserSessionActive || state.autoExtractKind != null) return
        val webId = state.activeChatId ?: "chat_" + java.util.UUID.randomUUID()
        if (state.activeChatId == null) _uiState.update { it.copy(activeChatId = webId) }
        val cleanTitle = title.trim()
            .takeIf { it.isNotEmpty() && !it.startsWith("http://", ignoreCase = true) && !it.startsWith("https://", ignoreCase = true) }
            ?: SecurityGuard.extractHost(url).takeIf { it.isNotBlank() }
            ?: url
        val previous = recent[webId]?.takeIf { it.browserPage == url }
        rememberChat(previous?.copy(title = cleanTitle, url = url, kind = "web", updatedAt = System.currentTimeMillis())
            ?: ChatSession(webId, cleanTitle, url))
    }

    private fun rememberChapter(id: String, title: String, url: String, kind: String): Int {
        if (_uiState.value.temporarySession) return 0
        val old = recent[id] ?: ChatSession(id, title)
        val index = when {
            old.url == url && old.kind == kind -> old.readingIndex
            recent.values.any { it.id != id && it.url == url } || chatSessions.value.any { it.id != id && it.url == url } -> 0
            else -> -1
        }
        rememberChat(old.copy(title = title, url = url, kind = kind, readingIndex = index, updatedAt = System.currentTimeMillis()))
        return index
    }

    fun openNovelInReader(
        title: String,
        sourceUrl: String,
        paragraphsRaw: List<String>,
        navResult: ChapterNavigationResult? = null
    ) {
        if (paragraphsRaw.isEmpty() || !PageContentClassifier.isValidNovelExtraction(sourceUrl, paragraphsRaw)) {
            _uiState.update { it.copy(novelStatusBanner = "На странице не найден текст главы") }
            return
        }
        val host = runCatching { Uri.parse(sourceUrl).host }.getOrNull().orEmpty().removePrefix("www.")
        val paragraphs = paragraphsRaw.mapIndexedNotNull { idx, raw ->
            val t = raw.trim()
            if (t.startsWith("[[QL_IMG]]")) {
                val imgUrl = t.removePrefix("[[QL_IMG]]").trim()
                if (SecurityGuard.isSafeWebUrl(imgUrl) && !PageContentClassifier.isBlockedExternalAppUrl(imgUrl)) {
                    NovelParagraph(index = idx + 1, original = "", imageUrl = imgUrl)
                } else {
                    null
                }
            } else {
                NovelParagraph(index = idx + 1, original = raw)
            }
        }
        val previousChapters = _uiState.value.novelChapter?.chapterList.orEmpty()
        val baseNav = navResult ?: ChapterNavigationEngine.analyze(
            com.quietleaf.android.engine.chapter.PageNavSnapshot(url = sourceUrl, title = title)
        )
        val resolvedNav = ChapterNavigationEngine.mergeWithKnownChapterList(
            currentUrl = sourceUrl,
            nav = baseNav,
            knownChapters = previousChapters
        )
        val safePrev = resolvedNav.prevUrl?.takeIf { PageContentClassifier.isSameOriginChapterCandidate(sourceUrl, it) }
        val safeNext = resolvedNav.nextUrl?.takeIf { PageContentClassifier.isSameOriginChapterCandidate(sourceUrl, it) }
        val session = NovelChapterSession(
            title = title.ifBlank { "Глава новеллы" },
            sourceUrl = sourceUrl,
            siteHost = host.ifBlank { "novel" },
            paragraphs = paragraphs,
            prevChapterUrl = safePrev,
            nextChapterUrl = safeNext,
            prevAction = resolvedNav.prevAction?.takeIf { it.isActionable },
            nextAction = resolvedNav.nextAction?.takeIf { it.isActionable },
            currentChapterLabel = resolvedNav.currentChapterLabel,
            chapterList = resolvedNav.chapterList,
            navigationStrategy = resolvedNav.strategyUsed
        )
        novelTranslateJob?.cancel()
        novelNavVerifyJob?.cancel()
        val chatId = _uiState.value.activeChatId
            ?: "chat_${System.currentTimeMillis()}_${_uiState.value.sessionNonce + 1}"
        suspendedNovelChapter = session
        val ref = SavedReadingRef(
            url = sourceUrl,
            title = session.title,
            kind = LibraryKind.NOVEL,
            scrollIndex = 0,
            updatedAt = System.currentTimeMillis()
        )
        _uiState.update { state ->
            val nav = NavigationStateMachine.onNovelChapterOpened(
                toNavState(state).copy(activeChatId = chatId),
                ref
            )
            applyNavState(state, nav).copy(
                novelChapter = session,
                isTranslatingNovel = false,
                isSwitchingNovelChapter = false,
                novelTranslateProgress = 0f,
                novelStatusBanner = "Загружено абзацев: ${paragraphs.size}"
            )
        }
        // Asynchronously verify derived URL-pattern chapter candidates without blocking the UI
        if ((safePrev == null && resolvedNav.unverifiedPrevCandidate != null) ||
            (safeNext == null && resolvedNav.unverifiedNextCandidate != null)
        ) {
            novelNavVerifyJob = viewModelScope.launch {
                val candPrev = if (safePrev == null) resolvedNav.unverifiedPrevCandidate else null
                val candNext = if (safeNext == null) resolvedNav.unverifiedNextCandidate else null
                val defaultUa = runCatching {
                    android.webkit.WebSettings.getDefaultUserAgent(getApplication())
                }.getOrDefault("")
                val okPrev = candPrev?.takeIf {
                    ChapterUrlResolver.verifyUrlExists(it, referer = sourceUrl, userAgent = defaultUa)
                }
                val okNext = candNext?.takeIf {
                    ChapterUrlResolver.verifyUrlExists(it, referer = sourceUrl, userAgent = defaultUa)
                }
                if (okPrev != null || okNext != null) {
                    _uiState.update { state ->
                        val cur = state.novelChapter ?: return@update state
                        if (cur.sourceUrl != sourceUrl) return@update state
                        val updated = cur.copy(
                            prevChapterUrl = cur.prevChapterUrl ?: okPrev,
                            nextChapterUrl = cur.nextChapterUrl ?: okNext
                        )
                        suspendedNovelChapter = updated
                        state.copy(novelChapter = updated)
                    }
                }
            }
        }
        val generation = _uiState.value.sessionNonce
        val chatIndex = rememberChapter(chatId, session.title, sourceUrl, "novel")
        viewModelScope.launch {
            if (!_uiState.value.temporarySession) {
                store.upsertLibraryEntry(LibraryEntry(url = sourceUrl, title = session.title, kind = LibraryKind.NOVEL))
                store.saveLastReadingSession(ref)
            }
            val savedIdx = chatIndex.takeIf { it >= 0 } ?: store.getReadingProgress(sourceUrl)
            if (_uiState.value.sessionNonce != generation) return@launch
            if (!_uiState.value.temporarySession && savedIdx > 0) {
                store.updateLastReadingProgress(sourceUrl, savedIdx)
            }
            val cacheLanguage = settings.value.targetLang
            val cached = LlmApiClient.loadCachedNovelTranslation(
                context = getApplication(),
                sourceUrl = sourceUrl,
                targetLang = cacheLanguage
            )
            _uiState.update { state ->
                val cur = state.novelChapter ?: return@update state
                if (cur.sourceUrl != sourceUrl) return@update state
                if (state.sessionNonce != generation) return@update state
                val canRestore = cached != null && cur.translationLanguage == null && !state.isTranslatingNovel &&
                    cacheLanguage == settings.value.targetLang
                val merged = if (canRestore && cached != null) {
                    cur.paragraphs.map { p -> p.copy(translated = cached.paragraphs[p.index] ?: p.translated) }
                } else {
                    cur.paragraphs
                }
                val hydrated = cur.copy(
                    translationLanguage = if (canRestore) cacheLanguage else cur.translationLanguage,
                    translatedTitle = if (canRestore) cached?.translatedTitle else cur.translatedTitle,
                    paragraphs = merged,
                    initialScrollIndex = savedIdx
                )
                suspendedNovelChapter = hydrated
                state.copy(
                    novelChapter = hydrated,
                    resumableNovelRef = state.resumableNovelRef?.let { r ->
                        if (r.url == sourceUrl) r.copy(scrollIndex = savedIdx) else r
                    },
                    novelStatusBanner = if (canRestore && cached != null) {
                        "Перевод загружен из кэша (${cached.paragraphs.size}/${merged.size})"
                    } else {
                        state.novelStatusBanner
                    }
                )
            }
        }
    }

    fun translateNovelChapter(forceRetranslate: Boolean = false) {
        val chapter = _uiState.value.novelChapter ?: return
        if (wipingPrivacyData || _uiState.value.isTranslatingNovel) return
        val cfg = settings.value

        if (cfg.apiKey.isBlank() && cfg.apiProvider != ApiProvider.CUSTOM) {
            _uiState.update { it.copy(novelStatusBanner = "Сначала добавьте API ключ в Настройках") }
            return
        }

        val activeChapter = chapter.forTranslationLanguage(cfg.targetLang)
        novelTranslateJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    novelChapter = activeChapter,
                    isTranslatingNovel = true,
                    novelTranslateProgress = 0.05f,
                    novelStatusBanner = "Перевод (${cfg.apiProvider.label})…"
                )
            }

            // Build batches (~2600 chars per request so output stays crisp and fast)
            val textParagraphs = activeChapter.paragraphs.filter { !it.isImage }
            val toTranslate = if (forceRetranslate) {
                textParagraphs.map { it.copy(translated = null) }
            } else {
                textParagraphs
            }
            val pending = toTranslate.filter { it.translated.isNullOrBlank() }
            if (pending.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isTranslatingNovel = false,
                        novelTranslateProgress = 1f,
                        novelStatusBanner = "Глава уже переведена"
                    )
                }
                return@launch
            }

            val useCompact = chapter.sourceUrl in timedOutNovelChapters
            val initialBatches = LlmApiClient.buildAdaptiveNovelBatches(pending, cfg, compactAfterTimeout = useCompact)
            val queue = ArrayDeque<List<NovelParagraph>>()
            for (b in initialBatches) queue.addLast(b)
            var completedBatches = 0
            val totalPlannedBatches = queue.size

            val allTranslated = mutableMapOf<Int, String>()
            for (p in toTranslate) {
                if (!p.translated.isNullOrBlank()) allTranslated[p.index] = p.translated
            }
            var translatedTitle: String? = if (forceRetranslate) null else activeChapter.translatedTitle

            var previousContext = LlmApiClient.buildResumeContextSnippet(toTranslate, pending.first().index)
            try {
                while (queue.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val rawBatch = queue.removeFirst()
                    val batch = rawBatch.filter { allTranslated[it.index].isNullOrBlank() }
                    if (batch.isEmpty()) {
                        completedBatches++
                        continue
                    }
                    val isFirstBatch = completedBatches == 0 && translatedTitle.isNullOrBlank()
                    val res = LlmApiClient.translateNovelBatchChecked(
                        settings = cfg,
                        chapterTitle = chapter.title,
                        batch = batch,
                        isFirstBatch = isFirstBatch,
                        previousContext = previousContext.ifBlank { null }
                    )
                    if (res.isFailure) {
                        val err = res.exceptionOrNull()
                        if (err is CancellationException) throw err
                        val isTimeout = LlmApiClient.isTimeoutFailure(err)
                        if (isTimeout) {
                            // Never auto-split & resend immediately after a client timeout:
                            // the server may still finish & bill the timed-out request.
                            // Use smaller batches only when the user manually resumes.
                            timedOutNovelChapters.add(chapter.sourceUrl)
                        }
                        val msg = err?.localizedMessage ?: "Ошибка API"
                        val doneNow = textParagraphs.count { !allTranslated[it.index].isNullOrBlank() }
                        val banner = when {
                            isTimeout && doneNow > 0 ->
                                "$msg — сохранено $doneNow/${textParagraphs.size} абз. Автоповтор отключён (защита от повторного списания). Нажмите «Перевести», чтобы продолжить с меньшими фрагментами."
                            isTimeout ->
                                "$msg — автоповтор отключён (защита от повторного списания). Нажмите «Перевести» для попытки с меньшими фрагментами."
                            doneNow > 0 ->
                                "$msg — сохранено $doneNow/${textParagraphs.size} абз. Нажмите «Перевести» для продолжения."
                            else ->
                                "Ошибка: $msg"
                        }
                        _uiState.update { state ->
                            state.copy(
                                isTranslatingNovel = false,
                                novelStatusBanner = banner
                            )
                        }
                        return@launch
                    }
                    val mergedBatch = res.getOrThrow()
                    if (isFirstBatch && !mergedBatch.translatedTitle.isNullOrBlank()) {
                        translatedTitle = mergedBatch.translatedTitle
                    }
                    allTranslated.putAll(mergedBatch.accepted)

                    // Chunked targeted recovery for ALL missing paragraphs (up to 3 chunks of 6)
                    if (mergedBatch.missingIndices.isNotEmpty()) {
                        val missingSet = mergedBatch.missingIndices.toSet()
                        val missingParagraphs = batch.filter { it.index in missingSet && allTranslated[it.index].isNullOrBlank() }
                        for (chunk in missingParagraphs.chunked(6).take(3)) {
                            currentCoroutineContext().ensureActive()
                            val retryRes = LlmApiClient.translateNovelBatchChecked(
                                settings = cfg,
                                chapterTitle = "",
                                batch = chunk,
                                isFirstBatch = false,
                                previousContext = previousContext.ifBlank { null }
                            )
                            retryRes.onFailure { retryErr ->
                                if (retryErr is CancellationException) throw retryErr
                            }.onSuccess { retryMerged ->
                                for ((k, v) in retryMerged.accepted) {
                                    if (k !in allTranslated) allTranslated[k] = v
                                }
                            }
                        }
                    }

                    val tailTexts = batch.mapNotNull { allTranslated[it.index] }
                    if (tailTexts.isNotEmpty()) {
                        previousContext = LlmApiClient.buildContextSnippet(tailTexts)
                    }
                    completedBatches++
                    val progress = (completedBatches.toFloat() / totalPlannedBatches.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 1f)

                    // Persist partial progress after every batch so cancellation/error never loses work
                    LlmApiClient.saveCachedNovelTranslation(
                        context = getApplication(),
                        sourceUrl = chapter.sourceUrl,
                        translatedTitle = translatedTitle,
                        paragraphs = allTranslated,
                        targetLang = cfg.targetLang
                    )

                    _uiState.update { state ->
                        val cur = state.novelChapter ?: return@update state
                        if (cur.sourceUrl != chapter.sourceUrl || cur.translationLanguage != cfg.targetLang) return@update state
                        val doneCount = cur.paragraphs.count { !allTranslated[it.index].isNullOrBlank() }
                        state.copy(
                            novelChapter = cur.copy(
                                translatedTitle = translatedTitle ?: cur.translatedTitle,
                                paragraphs = cur.paragraphs.map { p ->
                                    p.copy(translated = allTranslated[p.index] ?: p.translated)
                                }
                            ),
                            novelTranslateProgress = progress,
                            novelStatusBanner = "Переведено $doneCount/${cur.paragraphs.size}…"
                        )
                    }
                }

                val doneTotal = chapter.paragraphs.count { !allTranslated[it.index].isNullOrBlank() }
                val stillMissing = chapter.paragraphs.size - doneTotal
                if (stillMissing == 0) {
                    timedOutNovelChapters.remove(chapter.sourceUrl)
                }
                val finalBanner = if (stillMissing == 0) {
                    "Готово: $doneTotal/${chapter.paragraphs.size} абз. (сохранено в кэш)"
                } else {
                    "Переведено $doneTotal/${chapter.paragraphs.size} (пропущено: $stillMissing — оставлен оригинал, нажмите «Перевести» для доперевода)"
                }
                _uiState.update {
                    it.copy(
                        isTranslatingNovel = false,
                        novelTranslateProgress = 1f,
                        novelStatusBanner = finalBanner
                    )
                }
            } finally {
                val finishingJob = currentCoroutineContext()[Job]
                withContext(NonCancellable) {
                    _uiState.update { state ->
                        if (novelTranslateJob !== finishingJob || wipingPrivacyData) return@update state
                        val cur = state.novelChapter
                        val updatedChapter = if (cur != null && cur.sourceUrl == chapter.sourceUrl &&
                            cur.translationLanguage == cfg.targetLang && allTranslated.isNotEmpty()) {
                            cur.copy(
                                translatedTitle = translatedTitle ?: cur.translatedTitle,
                                paragraphs = cur.paragraphs.map { p ->
                                    p.copy(translated = allTranslated[p.index] ?: p.translated)
                                }
                            )
                        } else {
                            cur
                        }
                        state.copy(
                            novelChapter = updatedChapter,
                            isTranslatingNovel = false
                        )
                    }
                    if (allTranslated.isNotEmpty()) {
                        LlmApiClient.saveCachedNovelTranslation(
                            context = getApplication(),
                            sourceUrl = chapter.sourceUrl,
                            translatedTitle = translatedTitle,
                            paragraphs = allTranslated,
                            targetLang = cfg.targetLang
                        )
                    }
                }
            }
        }.also { job ->
            translationWriters.add(job)
            job.invokeOnCompletion { translationWriters.remove(job) }
        }
    }

    fun setSourceLang(lang: String) {
        viewModelScope.launch { store.setSourceLang(lang) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { store.setThemeMode(mode) }
    }

    fun toggleDarkTheme() {
        val next = if (settings.value.themeMode == AppThemeMode.LIGHT) {
            AppThemeMode.DARK
        } else {
            AppThemeMode.LIGHT
        }
        viewModelScope.launch { store.setThemeMode(next) }
    }

    fun selectApiProvider(provider: ApiProvider) {
        viewModelScope.launch { store.setApiProvider(provider) }
        _uiState.update { it.copy(apiTestStatus = null) }
    }

    fun saveApiConfig(provider: ApiProvider, baseUrl: String, apiKey: String, model: String) {
        ApiProfileManager.validateCombination(provider, baseUrl, model)?.let { errMsg ->
            _uiState.update { it.copy(apiTestStatus = "Ошибка: $errMsg") }
            return
        }
        viewModelScope.launch {
            val res = store.setApiConfig(provider, baseUrl, apiKey, model)
            if (res.isFailure) {
                _uiState.update {
                    it.copy(
                        apiTestStatus = "Ошибка: ${res.exceptionOrNull()?.localizedMessage ?: "Не удалось сохранить ключ"}",
                        securitySnapshot = RuntimeIntegrity.inspect(getApplication(), settings.value.allowInsecureLocalHttp)
                    )
                }
            } else {
                refreshSecurityAudit()
            }
        }
    }

    fun setAllowInsecureLocalHttp(enabled: Boolean) {
        viewModelScope.launch {
            store.setAllowInsecureLocalHttp(enabled)
            val snap = RuntimeIntegrity.inspect(getApplication(), enabled)
            _uiState.update { it.copy(securitySnapshot = snap) }
        }
    }

    fun resetKeystore() {
        viewModelScope.launch {
            val ok = SecureKeyStore.resetKey()
            val snap = RuntimeIntegrity.inspect(getApplication(), settings.value.allowInsecureLocalHttp)
            _uiState.update {
                it.copy(
                    securitySnapshot = snap,
                    apiTestStatus = if (ok) "OK: Keystore пересоздан — сохраните API-ключ заново" else "Ошибка: не удалось сбросить Keystore"
                )
            }
        }
    }

    fun openModelPicker(provider: ApiProvider) {
        if (_uiState.value.fetchedModelsByProvider[provider].isNullOrEmpty()) return
        _uiState.update { it.copy(modelPickerProvider = provider) }
    }

    fun dismissModelPicker() {
        _uiState.update { it.copy(modelPickerProvider = null) }
    }

    fun testApiConnection(provider: ApiProvider, baseUrl: String, apiKey: String, model: String) {
        val cleanUrl = baseUrl.trim()
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanUrl.isEmpty()) {
            _uiState.update { it.copy(apiTestStatus = "Ошибка: Укажите Base URL") }
            return
        }
        val conflict = ApiProfileManager.findConflictingBuiltInProvider(provider, cleanUrl)
        if (conflict != null) {
            _uiState.update {
                it.copy(
                    apiTestStatus = "Ошибка: Base URL принадлежит ${conflict.label}, а выбран ${provider.label}. Нажмите «Сбросить URL по умолчанию» или выберите ${conflict.label}."
                )
            }
            return
        }
        val testSettings = settings.value.copy(
            apiProvider = provider,
            apiBaseUrl = cleanUrl,
            apiKey = cleanKey,
            apiModel = cleanModel
        )
        apiTestJob?.cancel()
        apiTestJob = viewModelScope.launch {
            _uiState.update { it.copy(apiTestRunning = true, apiTestStatus = null) }
            try {
                val modelsRes = LlmApiClient.fetchAvailableModels(testSettings)
                val models = modelsRes.getOrNull().orEmpty()
                if (models.isNotEmpty()) {
                    _uiState.update { state ->
                        state.copy(
                            apiTestRunning = false,
                            fetchedModelsByProvider = state.fetchedModelsByProvider + (provider to models),
                            modelPickerProvider = provider,
                            apiTestStatus = "OK: API подключён · доступно моделей: ${models.size} — выберите модель"
                        )
                    }
                    return@launch
                }
                if (cleanModel.isNotEmpty()) {
                    val res = LlmApiClient.testConnection(testSettings)
                    res.onSuccess { msg ->
                        _uiState.update { it.copy(apiTestRunning = false, apiTestStatus = "OK: $msg") }
                    }.onFailure { err ->
                        _uiState.update {
                            it.copy(apiTestRunning = false, apiTestStatus = "Ошибка: ${err.localizedMessage ?: "неизвестно"}")
                        }
                    }
                } else {
                    val errText = modelsRes.exceptionOrNull()?.localizedMessage
                        ?: "API ответил, но список моделей пуст — введите модель вручную"
                    _uiState.update {
                        it.copy(
                            apiTestRunning = false,
                            apiTestStatus = if (modelsRes.isFailure) "Ошибка: $errText" else errText
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(apiTestRunning = false) }
            }
        }
    }

    fun setTargetLang(lang: String) {
        viewModelScope.launch { store.setTargetLang(lang) }
    }

    fun saveGlossary(text: String) {
        viewModelScope.launch { store.setGlossaryText(text) }
    }

    fun setNovelFontSize(sp: Int) {
        viewModelScope.launch { store.setNovelFontSize(sp) }
    }

    fun setNovelViewMode(mode: NovelViewMode) {
        viewModelScope.launch { store.setNovelViewMode(mode) }
    }

    fun setNovelTint(tint: NovelThemeTint) {
        viewModelScope.launch { store.setNovelTint(tint) }
    }

    fun clearCacheNow() {
        viewModelScope.launch {
            val report = AutoCacheManager.clearAll(getApplication())
            _uiState.update {
                it.copy(
                    cacheReport = report,
                    statusBanner = if (!report.complete) "Кэш очищен частично. Осталось: ${report.remainingBytes} байт"
                    else "Кэш очищен: удалено файлов ${report.removedFiles}"
                )
            }
        }
    }

    fun setScreenSecurity(enabled: Boolean) {
        viewModelScope.launch { store.setScreenSecurity(enabled) }
    }

    fun setAutoCleanCacheMb(mb: Int) {
        viewModelScope.launch {
            store.setAutoCleanCacheMb(mb)
            val report = AutoCacheManager.autoPrune(getApplication(), mb)
            _uiState.update { it.copy(cacheReport = report) }
        }
    }

    fun wipeAllPrivacyData() {
        if (wipingPrivacyData) return
        recent.clear()
        readers.clear()
        wipingPrivacyData = true
        pendingExportBytes = null
        pendingScrollSave = null
        val writers = translationWriters.toList()
        novelTranslateJob?.cancel()
        novelSwitchJob?.cancel()
        novelNavVerifyJob?.cancel()
        scrollSaveJob?.cancel()
        novelSwitchToken.incrementAndGet()
        ChapterNavigationEngine.clearCache()
        timedOutNovelChapters.clear()
        liveScrollPositions.clear()
        savedWebViewBundle = null
        savedBundleSessionId = -1
        suspendedNovelChapter = null
        viewModelScope.launch {
            for (writer in writers) writer.join()
            val report = AutoCacheManager.wipeBrowserData(getApplication())
            store.clearAllChats()
            _uiState.update {
                it.copy(
                    activeChatId = null,
                    novelChapter = null,
                    resumableNovelRef = null,
                    isTranslatingNovel = false,
                    isSwitchingNovelChapter = false,
                    browserUrl = NavigationStateMachine.DEFAULT_BROWSER_HOME_URL,
                    browserSessionActive = false,
                    browserSessionId = it.browserSessionId + 1,
                    browserNavRequestSeq = it.browserNavRequestSeq + 1L,
                    autoExtractKind = null,
                    cacheReport = report,
                    statusBanner = if (report.complete) "История, cookies и кэш полностью очищены"
                        else "Очистка выполнена частично. Осталось в кэше: ${report.remainingBytes} байт",
                    novelStatusBanner = null,
                    sessionNonce = it.sessionNonce + 1
                )
            }
        }.invokeOnCompletion { wipingPrivacyData = false }
    }

    override fun onCleared() {
        apiTestJob?.cancel()
        novelTranslateJob?.cancel()
        novelSwitchJob?.cancel()
        novelNavVerifyJob?.cancel()
        scrollSaveJob?.cancel()
        timedOutNovelChapters.clear()
        savedWebViewBundle = null
        liveScrollPositions.clear()
        super.onCleared()
    }
}
