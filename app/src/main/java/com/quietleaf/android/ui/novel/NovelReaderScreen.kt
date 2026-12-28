package com.quietleaf.android.ui.novel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quietleaf.android.engine.ExportContentMode
import com.quietleaf.android.engine.ExportFormat
import com.quietleaf.android.engine.NovelImageLoader
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.NovelChapterSession
import com.quietleaf.android.model.NovelThemeTint
import com.quietleaf.android.model.NovelViewMode
import com.quietleaf.android.model.SavedReadingRef
import com.quietleaf.android.ui.components.ChapterListSheet
import com.quietleaf.android.ui.components.QuietLeafIcons
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LiquidGlassCapsule
import com.quietleaf.android.ui.theme.LiquidGlassCircle
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette
import com.quietleaf.android.ui.theme.NewsreaderFont
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Editorial Novel Reader with distraction-free typography and inline translation controls.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NovelReaderScreen(
    chapter: NovelChapterSession?,
    resumableNovel: SavedReadingRef? = null,
    settings: AppSettings,
    isFavorite: Boolean = false,
    isBookmarked: Boolean = false,
    isTranslating: Boolean,
    translateProgress: Float,
    isSwitchingChapter: Boolean = false,
    statusBanner: String?,
    onOpenSidebar: () -> Unit,
    onOpenBrowser: () -> Unit,
    onResumeNovel: () -> Unit = {},
    onCloseChapter: () -> Unit = {},
    onCancelChapterSwitch: () -> Unit = {},
    onOpenGlossary: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleFavorite: () -> Unit = {},
    onToggleBookmark: () -> Unit = {},
    onExportChapter: (ExportFormat, ExportContentMode) -> Unit = { _, _ -> },
    onTranslateChapter: (forceRetranslate: Boolean) -> Unit,
    onCancelTranslation: () -> Unit,
    onNavigateChapterUrl: (String) -> Unit,
    onNavigateChapterAction: (com.quietleaf.android.engine.chapter.ChapterNavAction) -> Unit = { act -> act.url?.let(onNavigateChapterUrl) },
    onScrollPositionChanged: (Int) -> Unit = {},
    onSetFontSize: (Int) -> Unit,
    onSetViewMode: (NovelViewMode) -> Unit,
    onSetTint: (NovelThemeTint) -> Unit
) {
    val p = LocalQuietLeafPalette.current
    val scope = rememberCoroutineScope()
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showChapterListSheet by remember(chapter?.sourceUrl) { mutableStateOf(false) }
    var searchOpen by remember(chapter?.sourceUrl) { mutableStateOf(false) }
    var searchQuery by remember(chapter?.sourceUrl) { mutableStateOf("") }
    var activeMatchIdx by remember(chapter?.sourceUrl) { mutableStateOf(0) }
    var exportMode by remember { mutableStateOf(ExportContentMode.TRANSLATED) }

    val canvasBg: Color
    val textInk: Color
    val mutedInk: Color
    val chipBg: Color
    val dividerColor: Color
    when (settings.novelTint) {
        NovelThemeTint.SEPIA -> {
            canvasBg = Color(0xFFF4ECD8)
            textInk = Color(0xFF2B2418)
            mutedInk = Color(0xFF7B6E59)
            chipBg = Color(0xFFE7DBC1)
            dividerColor = Color(0x22000000)
        }
        NovelThemeTint.LIGHT -> {
            canvasBg = Color(0xFFFAFAFA)
            textInk = Color(0xFF1F1F1F)
            mutedInk = Color(0xFF787878)
            chipBg = Color(0xFFEDEDEB)
            dividerColor = Color(0x14000000)
        }
        NovelThemeTint.DARK -> {
            canvasBg = Color(0xFF0A0A0A)
            textInk = Color(0xFFEDEDED)
            mutedInk = Color(0xFF8F8F8F)
            chipBg = Color(0xFF1C1C1C)
            dividerColor = Color(0x18FFFFFF)
        }
        NovelThemeTint.AUTO -> {
            canvasBg = p.readerBg
            textInk = p.ink
            mutedInk = p.secondary
            chipBg = p.panel
            dividerColor = p.divider
        }
    }

    val glassBg = if (canvasBg == Color(0xFF0A0A0A) || (settings.novelTint == NovelThemeTint.AUTO && p.isDark)) {
        Color(0x18FFFFFF)
    } else {
        Color(0xD9FFFFFF)
    }
    val glassBorder = if (canvasBg == Color(0xFF0A0A0A) || (settings.novelTint == NovelThemeTint.AUTO && p.isDark)) {
        Color(0x26FFFFFF)
    } else {
        Color(0x1A000000)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasBg)
            .statusBarsPadding()
    ) {
        // Reader top bar: circular back/menu button on the left, grouped action capsule on the right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            LiquidGlassCircle(
                size = 44.dp,
                bgColor = glassBg,
                borderColor = glassBorder,
                onClick = onOpenSidebar
            ) {
                QuietLeafIcons.UnequalMenu(tint = textInk, size = 18.dp)
            }

            LiquidGlassCapsule(
                height = 44.dp,
                bgColor = glassBg,
                borderColor = glassBorder
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 42.dp, height = 44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { showAppearanceSheet = true },
                    contentAlignment = Alignment.Center
                ) {
                    QuietLeafIcons.FontAa(tint = textInk, size = 18.dp)
                }
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = chapter != null) {
                            searchOpen = !searchOpen
                            if (!searchOpen) searchQuery = ""
                        },
                    contentAlignment = Alignment.Center
                ) {
                    QuietLeafIcons.SearchGlass(
                        tint = if (searchOpen) p.accent else textInk,
                        size = 17.dp
                    )
                }
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenGlossary() },
                    contentAlignment = Alignment.Center
                ) {
                    QuietLeafIcons.GlossaryBook(tint = textInk, size = 17.dp)
                }
                Box(
                    modifier = Modifier
                        .size(width = 44.dp, height = 44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = chapter != null) {
                            if (isTranslating) onCancelTranslation() else onTranslateChapter(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (isTranslating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(17.dp),
                            strokeWidth = 2.dp,
                            color = p.accent
                        )
                    } else {
                        QuietLeafIcons.SparkTranslate(tint = p.accent, size = 18.dp)
                    }
                }
            }
        }

        if (isTranslating) {
            LinearProgressIndicator(
                progress = { translateProgress.coerceIn(0.05f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = p.accent,
                trackColor = dividerColor
            )
        } else if (isSwitchingChapter) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = p.accent,
                trackColor = dividerColor
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chipBg)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Загрузка следующей главы…",
                    fontFamily = InterSansFont,
                    fontSize = 12.5.sp,
                    color = mutedInk
                )
                Text(
                    text = "Отмена",
                    fontFamily = InterSansFont,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = p.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onCancelChapterSwitch)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        if (chapter == null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    QuietLeafIcons.QuietLeafEmblem(tint = p.accent, cutColor = canvasBg, size = 40.dp)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Новелла ещё не открыта",
                        fontFamily = NewsreaderFont,
                        fontSize = 25.sp,
                        color = textInk,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Откройте главу ранобэ или веб-новеллы в браузере и нажмите иконку книги в правом верхнем углу → «Читалка новелл».",
                        fontFamily = InterSansFont,
                        fontSize = 14.sp,
                        color = mutedInk,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = textInk,
                        modifier = Modifier
                            .height(46.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenBrowser)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 22.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Открыть браузер",
                                fontFamily = InterSansFont,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = canvasBg
                            )
                        }
                    }
                    if (resumableNovel != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = chipBg,
                            border = BorderStroke(0.6.dp, dividerColor),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable(onClick = onResumeNovel)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Продолжить новеллу",
                                    fontFamily = InterSansFont,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = textInk
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (resumableNovel.scrollIndex > 0) {
                                        "${resumableNovel.title} · абз. ${resumableNovel.scrollIndex + 1}"
                                    } else {
                                        resumableNovel.title
                                    },
                                    fontFamily = InterSansFont,
                                    fontSize = 12.5.sp,
                                    color = mutedInk,
                                    maxLines = 1,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val listState = remember(chapter.sourceUrl) {
                LazyListState(firstVisibleItemIndex = chapter.initialScrollIndex.coerceAtLeast(0))
            }
            var restoredSavedPos by remember(chapter.sourceUrl) { mutableStateOf(false) }
            var peekOriginalIndices by remember(chapter.sourceUrl) { mutableStateOf(setOf<Int>()) }

            LaunchedEffect(chapter.sourceUrl, chapter.initialScrollIndex) {
                if (chapter.initialScrollIndex > 0 && !restoredSavedPos) {
                    listState.scrollToItem(chapter.initialScrollIndex)
                    restoredSavedPos = true
                }
            }
            LaunchedEffect(listState, chapter.sourceUrl) {
                snapshotFlow { listState.firstVisibleItemIndex }
                    .drop(1)
                    .distinctUntilChanged()
                    .collect { idx -> onScrollPositionChanged(idx) }
            }
            val displayTitle = when (settings.novelViewMode) {
                NovelViewMode.ORIGINAL -> chapter.title
                NovelViewMode.TRANSLATED, NovelViewMode.BILINGUAL -> chapter.translatedTitle ?: chapter.title
            }
            val textParagraphCount = remember(chapter.paragraphs) {
                chapter.paragraphs.count { !it.isImage }
            }
            val imageCount = remember(chapter.paragraphs) {
                chapter.paragraphs.count { it.isImage }
            }
            val translatedCount = remember(chapter.paragraphs) {
                chapter.paragraphs.count { !it.isImage && !it.translated.isNullOrBlank() }
            }
            val matchedIndices = remember(chapter.paragraphs, searchQuery) {
                val q = searchQuery.trim().lowercase()
                if (q.isEmpty()) emptyList()
                else chapter.paragraphs.mapIndexedNotNull { idx, para ->
                    val hit = para.original.lowercase().contains(q) ||
                        (para.translated?.lowercase()?.contains(q) == true)
                    if (hit) idx else null
                }
            }
            val safeMatchPos = if (matchedIndices.isEmpty()) 0 else activeMatchIdx.coerceIn(0, matchedIndices.lastIndex)

            if (searchOpen) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = chipBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuietLeafIcons.SearchGlass(tint = mutedInk, size = 15.dp)
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Поиск по оригиналу и переводу…",
                                    fontFamily = InterSansFont,
                                    fontSize = 14.sp,
                                    color = mutedInk
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = {
                                    searchQuery = it
                                    activeMatchIdx = 0
                                },
                                singleLine = true,
                                textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 14.sp, color = textInk),
                                cursorBrush = SolidColor(p.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (searchQuery.isNotBlank()) {
                            Text(
                                text = if (matchedIndices.isEmpty()) "0" else "${safeMatchPos + 1}/${matchedIndices.size}",
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                color = mutedInk
                            )
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = matchedIndices.isNotEmpty()) {
                                        val next = (safeMatchPos - 1 + matchedIndices.size) % matchedIndices.size
                                        activeMatchIdx = next
                                        scope.launch { listState.animateScrollToItem(matchedIndices[next] + 1) }
                                    },
                                contentAlignment = Alignment.Center
                            ) { QuietLeafIcons.ChevronLeft(tint = textInk, size = 15.dp) }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = matchedIndices.isNotEmpty()) {
                                        val next = (safeMatchPos + 1) % matchedIndices.size
                                        activeMatchIdx = next
                                        scope.launch { listState.animateScrollToItem(matchedIndices[next] + 1) }
                                    },
                                contentAlignment = Alignment.Center
                            ) { QuietLeafIcons.ChevronRight(tint = textInk, size = 15.dp) }
                        }
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    searchOpen = false
                                    searchQuery = ""
                                },
                            contentAlignment = Alignment.Center
                        ) { QuietLeafIcons.CloseX(tint = mutedInk, size = 13.dp) }
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                item(key = "header") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp, vertical = 14.dp)
                    ) {
                        Text(
                            text = displayTitle,
                            fontFamily = NewsreaderFont,
                            fontSize = 28.sp,
                            lineHeight = 35.sp,
                            color = textInk
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            chapter.currentChapterLabel?.takeIf { it.isNotBlank() }?.let { lbl ->
                                MetaPill(text = lbl, bg = chipBg, fg = textInk)
                            }
                            MetaPill(text = chapter.siteHost, bg = chipBg, fg = mutedInk)
                            MetaPill(text = "$textParagraphCount абз.", bg = chipBg, fg = mutedInk)
                            if (imageCount > 0) {
                                MetaPill(text = "$imageCount илл.", bg = chipBg, fg = mutedInk)
                            }
                            if (translatedCount > 0) {
                                MetaPill(
                                    text = "$translatedCount/$textParagraphCount переведено",
                                    bg = chipBg,
                                    fg = p.accent
                                )
                            }
                        }
                        if (!statusBanner.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = statusBanner,
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                color = mutedInk
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                    }
                }

                items(chapter.paragraphs, key = { "${chapter.sourceUrl}_${it.index}" }) { para ->
                    if (para.isImage) {
                        NovelInlineIllustration(
                            imageUrl = para.imageUrl.orEmpty(),
                            referer = chapter.sourceUrl,
                            chipBg = chipBg,
                            mutedInk = mutedInk,
                            accent = p.accent
                        )
                        return@items
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp, vertical = 9.dp)
                    ) {
                        when (settings.novelViewMode) {
                            NovelViewMode.ORIGINAL -> {
                                if (searchQuery.isBlank()) {
                                    Text(
                                        text = para.original,
                                        fontFamily = NewsreaderFont,
                                        fontSize = settings.novelFontSizeSp.sp,
                                        lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                        color = textInk
                                    )
                                } else {
                                    Text(
                                        text = highlightQuery(para.original, searchQuery, p.accent),
                                        fontFamily = NewsreaderFont,
                                        fontSize = settings.novelFontSizeSp.sp,
                                        lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                        color = textInk
                                    )
                                }
                            }
                            NovelViewMode.TRANSLATED -> {
                                val text = para.translated ?: para.original
                                val col = if (para.translated != null) textInk else mutedInk
                                val isPeeking = para.index in peekOriginalIndices && para.translated != null
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = para.translated != null) {
                                            peekOriginalIndices = if (para.index in peekOriginalIndices) {
                                                peekOriginalIndices - para.index
                                            } else {
                                                peekOriginalIndices + para.index
                                            }
                                        }
                                ) {
                                    if (searchQuery.isBlank()) {
                                        Text(
                                            text = text,
                                            fontFamily = NewsreaderFont,
                                            fontSize = settings.novelFontSizeSp.sp,
                                            lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                            color = col
                                        )
                                    } else {
                                        Text(
                                            text = highlightQuery(text, searchQuery, p.accent),
                                            fontFamily = NewsreaderFont,
                                            fontSize = settings.novelFontSizeSp.sp,
                                            lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                            color = col
                                        )
                                    }
                                    if (isPeeking) {
                                        Spacer(modifier = Modifier.height(5.dp))
                                        if (searchQuery.isBlank()) {
                                            Text(
                                                text = para.original,
                                                fontFamily = InterSansFont,
                                                fontSize = (settings.novelFontSizeSp - 4).coerceAtLeast(12).sp,
                                                lineHeight = ((settings.novelFontSizeSp - 4).coerceAtLeast(12) * 1.45f).sp,
                                                color = mutedInk
                                            )
                                        } else {
                                            Text(
                                                text = highlightQuery(para.original, searchQuery, p.accent),
                                                fontFamily = InterSansFont,
                                                fontSize = (settings.novelFontSizeSp - 4).coerceAtLeast(12).sp,
                                                lineHeight = ((settings.novelFontSizeSp - 4).coerceAtLeast(12) * 1.45f).sp,
                                                color = mutedInk
                                            )
                                        }
                                    }
                                }
                            }
                            NovelViewMode.BILINGUAL -> {
                                if (searchQuery.isBlank()) {
                                    Text(
                                        text = para.original,
                                        fontFamily = InterSansFont,
                                        fontSize = (settings.novelFontSizeSp - 4).coerceAtLeast(12).sp,
                                        lineHeight = ((settings.novelFontSizeSp - 4).coerceAtLeast(12) * 1.45f).sp,
                                        color = mutedInk
                                    )
                                } else {
                                    Text(
                                        text = highlightQuery(para.original, searchQuery, p.accent),
                                        fontFamily = InterSansFont,
                                        fontSize = (settings.novelFontSizeSp - 4).coerceAtLeast(12).sp,
                                        lineHeight = ((settings.novelFontSizeSp - 4).coerceAtLeast(12) * 1.45f).sp,
                                        color = mutedInk
                                    )
                                }
                                if (!para.translated.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(5.dp))
                                    if (searchQuery.isBlank()) {
                                        Text(
                                            text = para.translated,
                                            fontFamily = NewsreaderFont,
                                            fontSize = settings.novelFontSizeSp.sp,
                                            lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                            color = textInk
                                        )
                                    } else {
                                        Text(
                                            text = highlightQuery(para.translated, searchQuery, p.accent),
                                            fontFamily = NewsreaderFont,
                                            fontSize = settings.novelFontSizeSp.sp,
                                            lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                            color = textInk
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "footer") {
                    val prevAct = chapter.prevAction?.takeIf { it.isActionable }
                        ?: chapter.prevChapterUrl?.takeIf { it.isNotBlank() }?.let { com.quietleaf.android.engine.chapter.ChapterNavAction(url = it) }
                    val nextAct = chapter.nextAction?.takeIf { it.isActionable }
                        ?: chapter.nextChapterUrl?.takeIf { it.isNotBlank() }?.let { com.quietleaf.android.engine.chapter.ChapterNavAction(url = it) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                        Spacer(modifier = Modifier.height(8.dp))
                        val footerBanner = statusBanner?.takeIf {
                            isSwitchingChapter ||
                                it.contains("Не удалось", ignoreCase = true) ||
                                it.contains("закрыта", ignoreCase = true) ||
                                it.contains("CAPTCHA", ignoreCase = true) ||
                                it.contains("ожидания", ignoreCase = true) ||
                                it.contains("ограничил", ignoreCase = true)
                        }
                        if (!footerBanner.isNullOrBlank()) {
                            Text(
                                text = footerBanner,
                                fontFamily = InterSansFont,
                                fontSize = 12.5.sp,
                                color = if (isSwitchingChapter) mutedInk else p.accent,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = chipBg,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 46.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = prevAct != null && !isSwitchingChapter) {
                                        prevAct?.let(onNavigateChapterAction)
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "← Пред. глава",
                                        fontFamily = InterSansFont,
                                        fontSize = 14.sp,
                                        color = if (prevAct != null) textInk else mutedInk.copy(alpha = 0.5f)
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (nextAct != null) textInk else chipBg,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 46.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = nextAct != null && !isSwitchingChapter) {
                                        nextAct?.let(onNavigateChapterAction)
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "След. глава →",
                                        fontFamily = InterSansFont,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (nextAct != null) canvasBg else mutedInk.copy(alpha = 0.5f)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = chipBg,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = onOpenBrowser)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("В браузере", fontFamily = InterSansFont, fontSize = 13.sp, color = mutedInk)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = chipBg,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = !isTranslating) { onTranslateChapter(true) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("Перевести заново", fontFamily = InterSansFont, fontSize = 13.sp, color = p.accent)
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = chipBg,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { showChapterListSheet = true }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (chapter.chapterList.isNotEmpty()) {
                                        "Список глав (${chapter.chapterList.size})"
                                    } else {
                                        "Выбрать главу / ссылка"
                                    },
                                    fontFamily = InterSansFont,
                                    fontSize = 13.5.sp,
                                    color = textInk
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = chipBg,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onCloseChapter)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("Закрыть главу", fontFamily = InterSansFont, fontSize = 13.sp, color = mutedInk)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showChapterListSheet && chapter != null) {
        val sheetTitle = when (settings.novelViewMode) {
            NovelViewMode.ORIGINAL -> chapter.title
            NovelViewMode.TRANSLATED, NovelViewMode.BILINGUAL -> chapter.translatedTitle ?: chapter.title
        }
        ChapterListSheet(
            currentTitle = sheetTitle,
            currentUrl = chapter.sourceUrl,
            currentLabel = chapter.currentChapterLabel,
            strategy = chapter.navigationStrategy,
            chapters = chapter.chapterList,
            onDismiss = { showChapterListSheet = false },
            onSelectChapterUrl = onNavigateChapterUrl,
            onSelectChapterAction = onNavigateChapterAction,
            onOpenInBrowser = onOpenBrowser
        )
    }

    if (showAppearanceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAppearanceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = p.bg,
            dragHandle = null,
            shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassCircle(size = 40.dp, onClick = { showAppearanceSheet = false }) {
                        QuietLeafIcons.CloseX(tint = p.ink, size = 15.dp)
                    }
                    Text(
                        text = "Оформление чтения",
                        fontFamily = InterSansFont,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = p.ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.size(40.dp))
                }

                // Mode selector
                Surface(shape = RoundedCornerShape(28.dp), color = p.panel, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (mode in NovelViewMode.entries) {
                            val sel = settings.novelViewMode == mode
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = if (sel) p.pillBg else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .clickable { onSetViewMode(mode) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = mode.label,
                                        fontFamily = InterSansFont,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal,
                                        color = if (sel) p.ink else p.secondary
                                    )
                                }
                            }
                        }
                    }
                }

                // Font size stepper
                Surface(shape = RoundedCornerShape(28.dp), color = p.panel, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Размер шрифта", fontFamily = InterSansFont, fontSize = 15.sp, color = p.ink)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LiquidGlassCircle(size = 36.dp, onClick = { onSetFontSize(settings.novelFontSizeSp - 1) }) {
                                Text("−", fontSize = 18.sp, color = p.ink)
                            }
                            Text(
                                text = "${settings.novelFontSizeSp}",
                                fontFamily = InterSansFont,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = p.ink
                            )
                            LiquidGlassCircle(size = 36.dp, onClick = { onSetFontSize(settings.novelFontSizeSp + 1) }) {
                                Text("+", fontSize = 18.sp, color = p.ink)
                            }
                        }
                    }
                }

                // Tint selector
                Surface(shape = RoundedCornerShape(28.dp), color = p.panel, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (tint in NovelThemeTint.entries) {
                            val sel = settings.novelTint == tint
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = if (sel) p.pillBg else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .clickable { onSetTint(tint) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = tint.label,
                                        fontFamily = InterSansFont,
                                        fontSize = 13.sp,
                                        color = if (sel) p.ink else p.secondary
                                    )
                                }
                            }
                        }
                    }
                }

                // Library quick actions: Favorite & Bookmark
                if (chapter != null) {
                    Surface(shape = RoundedCornerShape(28.dp), color = p.panel, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = if (isFavorite) p.pillBg else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .clickable(onClick = onToggleFavorite)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    QuietLeafIcons.StarFavorite(
                                        tint = if (isFavorite) p.accent else p.secondary,
                                        filled = isFavorite,
                                        size = 16.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isFavorite) "В избранном" else "Избранное",
                                        fontFamily = InterSansFont,
                                        fontSize = 13.5.sp,
                                        color = p.ink
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = if (isBookmarked) p.pillBg else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .clickable(onClick = onToggleBookmark)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    QuietLeafIcons.BookmarkRibbon(
                                        tint = if (isBookmarked) Color(0xFF0A84FF) else p.secondary,
                                        filled = isBookmarked,
                                        size = 16.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isBookmarked) "В закладках" else "Закладка",
                                        fontFamily = InterSansFont,
                                        fontSize = 13.5.sp,
                                        color = p.ink
                                    )
                                }
                            }
                        }
                    }

                    // Chapter Export (SAF TXT / EPUB 3.0)
                    Surface(shape = RoundedCornerShape(28.dp), color = p.panel, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                QuietLeafIcons.ShareExport(tint = p.secondary, size = 16.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Экспорт главы", fontFamily = InterSansFont, fontSize = 14.5.sp, color = p.ink)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (m in ExportContentMode.entries) {
                                    val sel = exportMode == m
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (sel) p.pillBg else Color.Transparent,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(34.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .clickable { exportMode = m }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = m.label,
                                                fontFamily = InterSansFont,
                                                fontSize = 12.5.sp,
                                                color = if (sel) p.ink else p.secondary
                                            )
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = p.primaryBtnBg,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            showAppearanceSheet = false
                                            onExportChapter(ExportFormat.TXT, exportMode)
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("TXT (UTF-8)", fontFamily = InterSansFont, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.primaryBtnFg)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = p.pillBg,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            showAppearanceSheet = false
                                            onExportChapter(ExportFormat.EPUB, exportMode)
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("EPUB 3.0", fontFamily = InterSansFont, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.ink)
                                    }
                                }
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = p.panel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp))
                        .clickable {
                            showAppearanceSheet = false
                            onOpenSettings()
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "API модель: ${settings.apiProvider.label}",
                            fontFamily = InterSansFont,
                            fontSize = 14.5.sp,
                            color = p.ink,
                            modifier = Modifier.weight(1f)
                        )
                        QuietLeafIcons.ChevronRight(tint = p.secondary, size = 14.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaPill(text: String, bg: Color, fg: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bg
    ) {
        Text(
            text = text,
            fontFamily = InterSansFont,
            fontSize = 12.sp,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

private fun highlightQuery(text: String, query: String, accent: Color): AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return AnnotatedString(text)
    val lowerText = text.lowercase()
    val lowerQuery = q.lowercase()
    if (!lowerText.contains(lowerQuery)) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        var start = 0
        while (start < lowerText.length) {
            val idx = lowerText.indexOf(lowerQuery, start)
            if (idx < 0) break
            addStyle(
                style = SpanStyle(
                    background = accent.copy(alpha = 0.35f),
                    fontWeight = FontWeight.Medium
                ),
                start = idx,
                end = (idx + lowerQuery.length).coerceAtMost(text.length)
            )
            start = idx + lowerQuery.length
        }
    }
}

@Composable
private fun NovelInlineIllustration(
    imageUrl: String,
    referer: String,
    chipBg: Color,
    mutedInk: Color,
    accent: Color
) {
    val context = LocalContext.current
    var retryToken by remember(imageUrl) { mutableStateOf(0) }
    var bitmap by remember(imageUrl) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var isLoading by remember(imageUrl, retryToken) { mutableStateOf(true) }
    var failed by remember(imageUrl, retryToken) { mutableStateOf(false) }

    LaunchedEffect(imageUrl, referer, retryToken) {
        isLoading = true
        failed = false
        val loaded = NovelImageLoader.loadBitmap(
            rawUrl = imageUrl,
            referer = referer,
            context = context
        )
        bitmap = loaded
        failed = loaded == null
        isLoading = false
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Иллюстрация главы",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
            )
        } else if (isLoading) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = chipBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = accent
                    )
                }
            }
        } else if (failed) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = chipBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { retryToken++ }
            ) {
                Text(
                    text = "Не удалось загрузить изображение · Повторить",
                    fontFamily = InterSansFont,
                    fontSize = 13.sp,
                    color = mutedInk,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                )
            }
        }
    }
}
