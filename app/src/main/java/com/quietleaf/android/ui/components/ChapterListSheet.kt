package com.quietleaf.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quietleaf.android.engine.BrowserSessionController
import com.quietleaf.android.engine.PageContentClassifier
import com.quietleaf.android.engine.chapter.ChapterListItem
import com.quietleaf.android.engine.chapter.ChapterNavAction
import com.quietleaf.android.engine.chapter.NavigationStrategyKind
import com.quietleaf.android.security.SecurityGuard
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LiquidGlassCircle
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette

/**
 * Chapter list sheet for Novel Reader:
 * - Shows the real extracted TOC FIRST with chapter number, title, current-chapter highlight,
 *   live search, and auto-scroll to the active chapter.
 * - Keeps manual URL entry strictly as a secondary fallback (collapsed when a list is available).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChapterListSheet(
    currentTitle: String,
    currentUrl: String,
    currentLabel: String?,
    strategy: NavigationStrategyKind,
    chapters: List<ChapterListItem>,
    onDismiss: () -> Unit,
    onSelectChapterUrl: (String) -> Unit,
    onOpenInBrowser: () -> Unit,
    onSelectChapterAction: (ChapterNavAction) -> Unit = { act -> act.url?.let(onSelectChapterUrl) }
) {
    val p = LocalQuietLeafPalette.current
    val normalizedCurrent = remember(currentUrl) {
        BrowserSessionController.normalizeCompareUrl(currentUrl)
    }
    var query by remember { mutableStateOf("") }
    var manualUrl by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf<String?>(null) }
    var showManualInput by remember(chapters.isEmpty()) { mutableStateOf(chapters.isEmpty()) }

    val filtered = remember(chapters, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) chapters
        else chapters.filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(chapters, normalizedCurrent) {
        if (chapters.isNotEmpty() && query.isEmpty()) {
            val curIdx = chapters.indexOfFirst {
                it.isCurrent || BrowserSessionController.normalizeCompareUrl(it.url) == normalizedCurrent
            }
            if (curIdx > 2) {
                listState.scrollToItem((curIdx - 2).coerceAtLeast(0))
            }
        }
    }

    fun submitManualUrl() {
        val trimmed = manualUrl.trim()
        if (trimmed.isEmpty()) return
        if (!SecurityGuard.isSafeWebUrl(trimmed) || PageContentClassifier.isBlockedExternalAppUrl(trimmed)) {
            urlError = "Укажите корректную http/https ссылку на главу"
            return
        }
        urlError = null
        onDismiss()
        onSelectChapterUrl(trimmed)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.bg,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiquidGlassCircle(size = 40.dp, onClick = onDismiss) {
                    QuietLeafIcons.CloseX(tint = p.ink, size = 15.dp)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (chapters.isNotEmpty()) "Список глав (${chapters.size})" else "Список глав",
                        fontFamily = InterSansFont,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.ink
                    )
                    Text(
                        text = buildString {
                            append(currentLabel?.takeIf { it.isNotBlank() } ?: currentTitle.take(28))
                            append(" · ")
                            append(strategy.label)
                        },
                        fontFamily = InterSansFont,
                        fontSize = 11.5.sp,
                        color = p.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.size(40.dp))
            }

            if (chapters.size > 6) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = p.panel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QuietLeafIcons.SearchGlass(tint = p.secondary, size = 14.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Поиск по главам (${chapters.size})…",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.sp,
                                    color = p.secondary
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 13.sp, color = p.ink),
                                cursorBrush = SolidColor(p.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // Primary section: Real chapter list OR clear explanation when unavailable
            if (chapters.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = p.panel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Оглавление на этой странице недоступно (сайт загружает список отдельно или требуется авторизация). Откройте оглавление в браузере или вставьте ссылку вручную ниже.",
                            fontFamily = InterSansFont,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            color = p.secondary,
                            textAlign = TextAlign.Center
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = p.pillBg,
                            modifier = Modifier
                                .height(38.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    onDismiss()
                                    onOpenInBrowser()
                                }
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Открыть оглавление в браузере",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.sp,
                                    color = p.ink
                                )
                            }
                        }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = p.panel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                ) {
                    LazyColumn(state = listState) {
                        items(filtered, key = { it.stableKey() }) { item ->
                            val isCur = item.isCurrent ||
                                (item.url.isNotBlank() && BrowserSessionController.normalizeCompareUrl(item.url) == normalizedCurrent)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        if (!isCur) {
                                            val act = item.toNavAction()
                                            if (act.isActionable) onSelectChapterAction(act)
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                item.number?.let { num ->
                                    val labelNum = if (num % 1.0 == 0.0) num.toInt().toString() else num.toString()
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isCur) p.accent.copy(alpha = 0.16f) else p.pillBg
                                    ) {
                                        Text(
                                            text = labelNum,
                                            fontFamily = InterSansFont,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isCur) p.accent else p.secondary,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                }
                                Text(
                                    text = item.title,
                                    fontFamily = InterSansFont,
                                    fontSize = 14.5.sp,
                                    fontWeight = if (isCur) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isCur) p.accent else p.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isCur) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Текущая",
                                        fontFamily = InterSansFont,
                                        fontSize = 11.5.sp,
                                        color = p.accent
                                    )
                                }
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = p.divider,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }
                    }
                }
            }

            // Secondary fallback: manual chapter URL input
            if (showManualInput) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = p.panel,
                    border = BorderStroke(0.6.dp, p.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (manualUrl.isEmpty()) {
                                Text(
                                    text = "Вставьте ссылку на главу…",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.5.sp,
                                    color = p.secondary
                                )
                            }
                            BasicTextField(
                                value = manualUrl,
                                onValueChange = {
                                    manualUrl = it
                                    urlError = null
                                },
                                singleLine = true,
                                textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 13.5.sp, color = p.ink),
                                cursorBrush = SolidColor(p.accent),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { submitManualUrl() }),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = p.primaryBtnBg,
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { submitManualUrl() }
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Открыть",
                                    fontFamily = InterSansFont,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = p.primaryBtnFg
                                )
                            }
                        }
                    }
                }
                if (!urlError.isNullOrBlank()) {
                    Text(
                        text = urlError.orEmpty(),
                        fontFamily = InterSansFont,
                        fontSize = 12.sp,
                        color = p.accent,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
            } else {
                Text(
                    text = "Ввести ссылку вручную (резервный способ)",
                    fontFamily = InterSansFont,
                    fontSize = 12.5.sp,
                    color = p.secondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showManualInput = true }
                        .padding(vertical = 4.dp)
                )
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = p.pillBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onDismiss)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Вернуться к текущей главе",
                        fontFamily = InterSansFont,
                        fontSize = 13.5.sp,
                        color = p.ink
                    )
                }
            }
        }
    }
}
