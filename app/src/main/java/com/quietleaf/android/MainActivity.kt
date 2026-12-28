package com.quietleaf.android

import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import com.quietleaf.android.engine.ExportFormat
import com.quietleaf.android.engine.NavigationStateMachine
import com.quietleaf.android.engine.chapter.InPlaceChapterLoader
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.AppThemeMode
import com.quietleaf.android.ui.QuietLeafViewModel
import com.quietleaf.android.ui.browser.BrowserScreen
import com.quietleaf.android.ui.browser.BrowserWebViewPool
import com.quietleaf.android.ui.components.QuietLeafSidebar
import com.quietleaf.android.ui.components.QuietLeafIcons
import com.quietleaf.android.ui.home.HomeScreen
import com.quietleaf.android.ui.novel.NovelReaderScreen
import com.quietleaf.android.ui.settings.SettingsScreen
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette
import com.quietleaf.android.ui.theme.NewsreaderFont
import com.quietleaf.android.ui.theme.QuietLeafTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var onFlushProgress: (() -> Unit)? = null

    override fun onStop() {
        super.onStop()
        onFlushProgress?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            val vm: QuietLeafViewModel = viewModel()
            val settings by vm.settings.collectAsState()
            val uiState = vm.uiState.collectAsState().value
            val chats by vm.chatSessions.collectAsState()
            val libraryEntries by vm.libraryEntries.collectAsState()
            val webViewPool = remember { BrowserWebViewPool() }
            fun checkpoint() {
                val state = vm.uiState.value
                if (state.destination == AppDestination.BROWSER && !state.temporarySession) {
                    webViewPool.checkpoint(state.browserSessionId)?.let { (snap, bundle) ->
                        vm.onBrowserSnapshotCaptured(state.browserSessionId, snap, bundle)
                    }
                }
                vm.flushPendingReadingProgress()
            }
            DisposableEffect(vm) {
                onFlushProgress = { checkpoint() }
                InPlaceChapterLoader.attachHostContainer(window.decorView as? ViewGroup)
                onDispose {
                    onFlushProgress = null
                    InPlaceChapterLoader.attachHostContainer(null)
                    webViewPool.destroyAll()
                }
            }

            val txtExportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("text/plain")
            ) { uri -> vm.finishChapterExport(uri, ExportFormat.TXT) }
            val epubExportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/epub+zip")
            ) { uri -> vm.finishChapterExport(uri, ExportFormat.EPUB) }

            val systemDark = isSystemInDarkTheme()
            val isDarkTheme = when (settings.themeMode) {
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
                AppThemeMode.SYSTEM -> systemDark
            }
            var showLaunchSplash by rememberSaveable { mutableStateOf(true) }

            LaunchedEffect(Unit) {
                delay(260L)
                showLaunchSplash = false
            }

            LaunchedEffect(settings.screenSecurityEnabled) {
                if (settings.screenSecurityEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            LaunchedEffect(settings.themeMode) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    runCatching {
                        val uiModeManager = getSystemService(android.app.UiModeManager::class.java)
                        val mode = when (settings.themeMode) {
                            AppThemeMode.DARK -> android.app.UiModeManager.MODE_NIGHT_YES
                            AppThemeMode.LIGHT -> android.app.UiModeManager.MODE_NIGHT_NO
                            AppThemeMode.SYSTEM -> android.app.UiModeManager.MODE_NIGHT_AUTO
                        }
                        uiModeManager?.setApplicationNightMode(mode)
                    }
                }
            }

            LaunchedEffect(isDarkTheme) {
                val barStyle = if (isDarkTheme) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    )
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            QuietLeafTheme(darkTheme = isDarkTheme) {
                val p = LocalQuietLeafPalette.current

                // Strictly separated Back button actions:
                // A. Close reader -> return to preserved Browser page
                // B. Back in browser -> handled by BrowserScreen's inner BackHandler (WebView.goBack)
                // C. Exit browser -> return to QuietLeaf Home (preserving active BrowserSession)
                BackHandler(
                    enabled = uiState.glossaryDialogOpen ||
                        uiState.sidebarOpen ||
                        uiState.destination != AppDestination.HOME
                ) {
                    val navSnap = NavigationStateMachine.NavState(
                        destination = uiState.destination,
                        previousDestination = uiState.previousDestination,
                        browserSessionActive = uiState.browserSessionActive,
                        browserOriginDestination = uiState.browserOriginDestination,
                        contentOrigin = uiState.contentOrigin,
                        returnToBrowserOnClose = uiState.returnToBrowserOnClose,
                        activeNovelUrl = uiState.novelChapter?.sourceUrl
                    )
                    when (
                        NavigationStateMachine.resolveSystemBack(
                            state = navSnap,
                            glossaryOpen = uiState.glossaryDialogOpen,
                            sidebarOpen = uiState.sidebarOpen,
                            browserCanGoBack = false
                        )
                    ) {
                        NavigationStateMachine.BackAction.CLOSE_GLOSSARY -> vm.setGlossaryDialogOpen(false)
                        NavigationStateMachine.BackAction.CLOSE_SIDEBAR -> vm.setSidebarOpen(false)
                        NavigationStateMachine.BackAction.CLOSE_SETTINGS -> vm.closeSettings()
                        NavigationStateMachine.BackAction.CLOSE_NOVEL_READER -> vm.navigateBackFromNovelReader()
                        NavigationStateMachine.BackAction.EXIT_BROWSER_TO_HOME -> vm.exitBrowserBack()
                        NavigationStateMachine.BackAction.BROWSER_GO_BACK,
                        NavigationStateMachine.BackAction.RETURN_HOME,
                        NavigationStateMachine.BackAction.SYSTEM_EXIT -> vm.navigate(AppDestination.HOME)
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    // Slide-reveal navigation shell:
                    // Sidebar sits underneath at 82% width; foreground shifts right and rounds to 44.dp!
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(p.sidebarBg)
                    ) {
                        val sidebarWidth = maxWidth * 0.82f
                        val density = LocalDensity.current
                        val sidebarWidthPx = with(density) { sidebarWidth.toPx() }.coerceAtLeast(1f)
                        var dragOffsetPx by remember { mutableStateOf<Float?>(null) }
                        val animatedOffsetX by animateDpAsState(
                            targetValue = if (uiState.sidebarOpen) sidebarWidth else 0.dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            ),
                            label = "sidebarOffset"
                        )
                        val liveOffsetX = dragOffsetPx?.let { px ->
                            with(density) { px.coerceIn(0f, sidebarWidthPx).toDp() }
                        } ?: animatedOffsetX
                        val safeOffsetX = liveOffsetX.coerceAtLeast(0.dp)
                        val dragProgress = (with(density) { safeOffsetX.toPx() } / sidebarWidthPx).coerceIn(0f, 1f)
                        val safeCorner = (44.dp * dragProgress).coerceAtLeast(0.dp)
                        val fgShape = if (safeCorner > 0.5.dp) RoundedCornerShape(safeCorner) else RectangleShape

                        if (uiState.sidebarOpen || safeOffsetX > 0.5.dp) {
                            QuietLeafSidebar(
                                width = sidebarWidth,
                                active = uiState.destination,
                                chats = chats,
                                library = libraryEntries,
                                activeChatId = uiState.activeChatId,
                                onSelect = { vm.navigate(it) },
                                onOpenBrowser = { vm.openBrowserSection() },
                                onOpenGlossary = { vm.setGlossaryDialogOpen(true) },
                                onToggleTheme = { vm.toggleDarkTheme() },
                                onOpenChat = { checkpoint(); vm.openChatSession(it) },
                                onOpenLibraryEntry = { vm.openLibraryEntry(it) },
                                onRemoveLibraryEntry = { vm.removeLibraryEntry(it) },
                                onDeleteChats = { vm.deleteChats(it) },
                                onClearHistory = { vm.clearHistoryOnly() },
                                onNewChat = { checkpoint(); vm.createNewChat() }
                            )
                        }

                        val openSidebar: () -> Unit = { vm.setSidebarOpen(true) }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .offset(x = safeOffsetX)
                                .shadow(
                                    elevation = if (safeCorner > 0.5.dp) 20.dp else 0.dp,
                                    shape = fgShape
                                )
                                .clip(fgShape)
                                .background(p.bg)
                        ) {
                            when (uiState.destination) {
                                AppDestination.HOME -> key("${uiState.activeChatId}_${uiState.sessionNonce}") {
                                    HomeScreen(
                                        settings = settings,
                                        temporarySession = uiState.temporarySession,
                                        resumableNovel = uiState.resumableNovelRef,
                                        onOpenSidebar = openSidebar,
                                        onToggleTemporary = { checkpoint(); vm.toggleTemporarySession() },
                                        onOpenGlossary = { vm.setGlossaryDialogOpen(true) },
                                        onOpenDestination = { vm.navigate(it) },
                                        onOpenBrowser = { vm.openBrowserSection() },
                                        onResumeNovel = { vm.resumeNovelReading() },
                                        onSelectProvider = { vm.selectApiProvider(it) },
                                        onOpenUrl = { vm.openUrlInBrowser(it) }
                                    )
                                }

                                AppDestination.BROWSER -> key(uiState.browserSessionId) {
                                    fun currentBrowser(): Boolean = vm.uiState.value.let {
                                        it.browserSessionId == uiState.browserSessionId && it.destination == AppDestination.BROWSER
                                    }
                                    BrowserScreen(
                                        sessionId = uiState.browserSessionId,
                                        initialUrl = uiState.browserUrl,
                                        navRequestSeq = uiState.browserNavRequestSeq,
                                        webViewPool = webViewPool,
                                        savedSnapshot = uiState.browserSnapshot,
                                        savedWebViewBundle = vm.getSavedWebViewBundle(uiState.browserSessionId),
                                        onSnapshotCaptured = { snap, bundle ->
                                            vm.onBrowserSnapshotCaptured(uiState.browserSessionId, snap, bundle)
                                        },
                                        temporarySession = uiState.temporarySession,
                                        autoExtractKind = uiState.autoExtractKind,
                                        autoExtractRequestId = uiState.autoExtractRequestId,
                                        onAutoExtractConsumed = { reqId -> vm.consumeAutoExtract(reqId) },
                                        onCurrentUrlChanged = { url -> if (currentBrowser()) vm.onBrowserUrlChanged(url) },
                                        onPageVisited = { title, url -> if (currentBrowser()) vm.recordVisitedPage(title, url) },
                                        onOpenSidebar = openSidebar,
                                        onNavigateBack = { vm.exitBrowserBack() },
                                        backHandlerEnabled = !uiState.sidebarOpen && !uiState.glossaryDialogOpen,
                                        onExtractNovel = { title, url, paragraphs, nav ->
                                            if (currentBrowser()) vm.openNovelInReader(title, url, paragraphs, nav)
                                        }
                                    )
                                }

                                AppDestination.NOVEL_READER -> key(uiState.sessionNonce) {
                                    val novelLib = uiState.novelChapter?.sourceUrl?.let { src ->
                                        libraryEntries.firstOrNull { it.url == src }
                                    }
                                    NovelReaderScreen(
                                        chapter = uiState.novelChapter,
                                        resumableNovel = uiState.resumableNovelRef,
                                        settings = settings,
                                        isFavorite = novelLib?.isFavorite == true,
                                        isBookmarked = novelLib?.isBookmarked == true,
                                        isTranslating = uiState.isTranslatingNovel,
                                        translateProgress = uiState.novelTranslateProgress,
                                        isSwitchingChapter = uiState.isSwitchingNovelChapter,
                                        statusBanner = uiState.novelStatusBanner ?: uiState.statusBanner,
                                        onOpenSidebar = openSidebar,
                                        onOpenBrowser = {
                                            val ch = uiState.novelChapter
                                            if (ch != null) {
                                                vm.openUrlInBrowser(ch.sourceUrl, autoExtractKind = null, fromReaderPreview = true)
                                            } else {
                                                vm.openBrowserStartPage()
                                            }
                                        },
                                        onResumeNovel = { vm.resumeNovelReading() },
                                        onCloseChapter = { vm.closeNovelReader() },
                                        onCancelChapterSwitch = { vm.cancelNovelChapterSwitch() },
                                        onOpenGlossary = { vm.setGlossaryDialogOpen(true) },
                                        onOpenSettings = { vm.navigate(AppDestination.SETTINGS) },
                                        onToggleFavorite = { vm.toggleCurrentNovelFavorite() },
                                        onToggleBookmark = { vm.toggleCurrentNovelBookmark() },
                                        onExportChapter = { format, mode ->
                                            val fileName = vm.prepareChapterExport(format, mode)
                                            if (fileName != null) {
                                                if (format == ExportFormat.TXT) {
                                                    txtExportLauncher.launch(fileName)
                                                } else {
                                                    epubExportLauncher.launch(fileName)
                                                }
                                            }
                                        },
                                        onTranslateChapter = { force -> vm.translateNovelChapter(force) },
                                        onCancelTranslation = { vm.cancelNovelTranslation() },
                                        onNavigateChapterUrl = { url -> vm.switchNovelChapterInPlace(url) },
                                        onNavigateChapterAction = { act -> vm.switchNovelChapterAction(act) },
                                        onScrollPositionChanged = { idx ->
                                            uiState.novelChapter?.sourceUrl?.let { src ->
                                                if (vm.uiState.value.sessionNonce == uiState.sessionNonce) vm.saveReadingProgress(src, idx)
                                            }
                                        },
                                        onSetFontSize = { vm.setNovelFontSize(it) },
                                        onSetViewMode = { vm.setNovelViewMode(it) },
                                        onSetTint = { vm.setNovelTint(it) }
                                    )
                                }

                                AppDestination.SETTINGS -> SettingsScreen(
                                    settings = settings,
                                    temporarySession = uiState.temporarySession,
                                    securitySnapshot = uiState.securitySnapshot,
                                    cacheReport = uiState.cacheReport,
                                    apiTestRunning = uiState.apiTestRunning,
                                    apiTestStatus = uiState.apiTestStatus,
                                    fetchedModelsByProvider = uiState.fetchedModelsByProvider,
                                    modelPickerProvider = uiState.modelPickerProvider,
                                    onOpenModelPicker = { vm.openModelPicker(it) },
                                    onDismissModelPicker = { vm.dismissModelPicker() },
                                    onClose = { vm.closeSettings() },
                                    onSelectProvider = { vm.selectApiProvider(it) },
                                    onSaveApiConfig = { prov, url, key, model -> vm.saveApiConfig(prov, url, key, model) },
                                    onTestApi = { prov, url, key, model -> vm.testApiConnection(prov, url, key, model) },
                                    onSetSourceLang = { vm.setSourceLang(it) },
                                    onSetTargetLang = { vm.setTargetLang(it) },
                                    onSaveGlossary = { vm.saveGlossary(it) },
                                    onSetNovelViewMode = { vm.setNovelViewMode(it) },
                                    onSetNovelFontSize = { vm.setNovelFontSize(it) },
                                    onSetNovelTint = { vm.setNovelTint(it) },
                                    onSetThemeMode = { vm.setThemeMode(it) },
                                    onSetScreenSecurity = { vm.setScreenSecurity(it) },
                                    onSetAllowInsecureLocalHttp = { vm.setAllowInsecureLocalHttp(it) },
                                    onResetKeystore = { vm.resetKeystore() },
                                    onSetAutoCleanCacheMb = { vm.setAutoCleanCacheMb(it) },
                                    onWipePrivacyData = {
                                        webViewPool.destroyAll()
                                        vm.wipeAllPrivacyData()
                                    },
                                    onClearCache = { vm.clearCacheNow() }
                                )
                            }

                            // Left edge swipe handle to pull sidebar open on Home and Novel Reader
                            if (!uiState.sidebarOpen && dragOffsetPx == null &&
                                (uiState.destination == AppDestination.HOME || uiState.destination == AppDestination.NOVEL_READER)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .width(24.dp)
                                        .fillMaxSize()
                                        .pointerInput(sidebarWidthPx) {
                                            detectHorizontalDragGestures(
                                                onDragStart = { dragOffsetPx = 0f },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    dragOffsetPx = ((dragOffsetPx ?: 0f) + dragAmount).coerceIn(0f, sidebarWidthPx)
                                                },
                                                onDragEnd = {
                                                    val finalPx = dragOffsetPx ?: 0f
                                                    dragOffsetPx = null
                                                    if (finalPx > sidebarWidthPx * 0.28f) {
                                                        vm.setSidebarOpen(true)
                                                    }
                                                },
                                                onDragCancel = { dragOffsetPx = null }
                                            )
                                        }
                                )
                            }

                            // Interactive scrim overlay when sidebar is open: drag with finger or tap to close
                            if (uiState.sidebarOpen || safeOffsetX > 0.5.dp) {
                                val closeThresholdPx = sidebarWidthPx * 0.72f
                                val minCloseDeltaPx = with(density) { 36.dp.toPx() }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.45f * dragProgress))
                                        .pointerInput(sidebarWidthPx, uiState.sidebarOpen) {
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    dragOffsetPx = if (uiState.sidebarOpen) sidebarWidthPx else 0f
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    val cur = dragOffsetPx ?: if (uiState.sidebarOpen) sidebarWidthPx else 0f
                                                    dragOffsetPx = (cur + dragAmount).coerceIn(0f, sidebarWidthPx)
                                                },
                                                onDragEnd = {
                                                    val finalPx = dragOffsetPx ?: sidebarWidthPx
                                                    dragOffsetPx = null
                                                    if (finalPx < closeThresholdPx || (sidebarWidthPx - finalPx) > minCloseDeltaPx) {
                                                        vm.setSidebarOpen(false)
                                                    } else {
                                                        vm.setSidebarOpen(true)
                                                    }
                                                },
                                                onDragCancel = {
                                                    dragOffsetPx = null
                                                }
                                            )
                                        }
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            dragOffsetPx = null
                                            vm.setSidebarOpen(false)
                                        }
                                )
                            }
                        }
                    }

                    // Smooth dark launch splash overlay with QuietLeaf emblem
                    AnimatedVisibility(
                        visible = showLaunchSplash,
                        exit = fadeOut(animationSpec = tween(260))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF141414))
                        ) {
                            Row(
                                modifier = Modifier.align(Alignment.Center),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                QuietLeafIcons.QuietLeafEmblem(
                                    tint = Color(0xFFD97757),
                                    cutColor = Color(0xFF141414),
                                    size = 40.dp
                                )
                                Text(
                                    text = "Тихий лист",
                                    fontFamily = NewsreaderFont,
                                    fontSize = 35.sp,
                                    color = Color(0xFFC8C5BE),
                                    letterSpacing = (-0.5).sp
                                )
                            }
                            Text(
                                text = "QUIETLEAF",
                                fontFamily = InterSansFont,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 4.sp,
                                color = Color(0xFF6E6C68),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .padding(bottom = 44.dp)
                            )
                        }
                    }
                }

                if (uiState.glossaryDialogOpen) {
                    GlossaryDialog(
                        initialText = settings.glossaryText,
                        onDismiss = { vm.setGlossaryDialogOpen(false) },
                        onSave = { text ->
                            vm.saveGlossary(text)
                            vm.setGlossaryDialogOpen(false)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GlossaryDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    val p = LocalQuietLeafPalette.current
    var draft by remember(initialText) { mutableStateOf(initialText) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = p.panel,
            border = BorderStroke(0.7.dp, p.glassBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Глоссарий имён",
                    fontFamily = NewsreaderFont,
                    fontSize = 23.sp,
                    color = p.ink
                )
                Text(
                    text = "По одной паре на строку — передаётся в каждый запрос перевода.",
                    fontFamily = InterSansFont,
                    fontSize = 13.sp,
                    color = p.secondary
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = p.composer,
                    border = BorderStroke(0.6.dp, p.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(modifier = Modifier.padding(12.dp)) {
                        if (draft.isEmpty()) {
                            Text(
                                text = "성진우 = Сон Джинву\nHunter = Охотник",
                                fontFamily = InterSansFont,
                                fontSize = 13.5.sp,
                                color = p.secondary
                            )
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            minLines = 5,
                            maxLines = 10,
                            textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 14.sp, color = p.ink),
                            cursorBrush = SolidColor(p.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = p.pillBg,
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onDismiss)
                    ) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                            Text("Отмена", fontFamily = InterSansFont, fontSize = 13.5.sp, color = p.ink)
                        }
                    }
                    Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = p.primaryBtnBg,
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onSave(draft) }
                    ) {
                        Box(modifier = Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Сохранить",
                                fontFamily = InterSansFont,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = p.primaryBtnFg
                            )
                        }
                    }
                }
            }
        }
    }
}
