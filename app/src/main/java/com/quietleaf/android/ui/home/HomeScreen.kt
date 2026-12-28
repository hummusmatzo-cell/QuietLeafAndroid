package com.quietleaf.android.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.SavedReadingRef
import com.quietleaf.android.ui.components.QuietLeafIcons
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LiquidGlassCircle
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette
import com.quietleaf.android.ui.theme.NewsreaderFont

private val SelectionBlue = Color(0xFF0A84FF)

/**
 * Home screen:
 * - Clean header with `UnequalMenu` and `GhostIncognito` Liquid Glass circles
 * - Centered QuietLeaf botanical mark + Newsreader greeting (no extra chips)
 * - Exact `27.dp` bottom composer with `+` sheet button, model capsule, Browser, and Send
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    settings: AppSettings,
    temporarySession: Boolean,
    resumableNovel: SavedReadingRef? = null,
    onOpenSidebar: () -> Unit,
    onToggleTemporary: () -> Unit,
    onOpenGlossary: () -> Unit,
    onOpenDestination: (AppDestination) -> Unit,
    onOpenBrowser: () -> Unit,
    onResumeNovel: () -> Unit = {},
    onSelectProvider: (ApiProvider) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val p = LocalQuietLeafPalette.current
    val clipboard = LocalClipboardManager.current
    var draft by remember { mutableStateOf("") }
    var showModelSheet by remember { mutableStateOf(false) }
    var showActionsSheet by remember { mutableStateOf(false) }

    val shortModel = remember(settings.apiModel, settings.apiKey, settings.apiProvider) {
        if (settings.apiKey.isBlank() && settings.apiModel == settings.apiProvider.defaultModel) {
            ""
        } else {
            settings.apiModel.substringAfterLast('/').take(18)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Header bar: menu button on the left, private session toggle on the right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            LiquidGlassCircle(
                size = 48.dp,
                onClick = onOpenSidebar,
                contentDescription = "Открыть меню"
            ) {
                QuietLeafIcons.UnequalMenu(tint = p.ink.copy(alpha = 0.85f), size = 20.dp)
            }

            LiquidGlassCircle(
                size = 48.dp,
                onClick = onToggleTemporary,
                contentDescription = if (temporarySession) "Выключить приватную сессию" else "Приватная сессия"
            ) {
                QuietLeafIcons.GhostIncognito(
                    tint = if (temporarySession) p.accentAction else p.ink.copy(alpha = 0.85f),
                    size = 22.dp
                )
            }
        }

        // Exact centered mark + Newsreader greeting (zero clutter)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            QuietLeafIcons.QuietLeafEmblem(tint = p.accent, cutColor = p.bg, size = 44.dp)
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = if (temporarySession) "Приватная сессия без истории" else "Добрый вечер, что почитаем?",
                fontFamily = NewsreaderFont,
                fontSize = 27.sp,
                lineHeight = 33.sp,
                color = p.greeting,
                textAlign = TextAlign.Center
            )
        }

        // Exact bottom Composer (`cornerRadius = 29.dp`, raised higher from bottom matching banner.png)
        Surface(
            shape = RoundedCornerShape(29.dp),
            color = p.composer,
            border = BorderStroke(0.7.dp, p.composerBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Ссылка на главу или запрос…",
                            fontFamily = InterSansFont,
                            fontSize = 18.5.sp,
                            color = p.secondary
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        maxLines = 4,
                        textStyle = TextStyle(
                            fontFamily = InterSansFont,
                            fontSize = 18.5.sp,
                            color = p.ink
                        ),
                        cursorBrush = SolidColor(p.ink),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = draft.trim()
                                if (target.isNotEmpty()) onOpenUrl(target) else onOpenBrowser()
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Left group: '+' button + adaptive model capsule (shrinks cleanly with ellipsis)
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = p.pillBg,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .clickable { showActionsSheet = true }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuietLeafIcons.PlusThin(tint = p.ink, size = 20.dp)
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = p.pillBg,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .height(42.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { showModelSheet = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = settings.apiProvider.label,
                                    fontFamily = InterSansFont,
                                    fontSize = 14.5.sp,
                                    color = p.ink,
                                    maxLines = 1
                                )
                                if (shortModel.isNotEmpty()) {
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = shortModel,
                                        fontFamily = InterSansFont,
                                        fontSize = 14.5.sp,
                                        color = p.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                }
                            }
                        }
                    }

                    // Right group: Browser + Primary Send button with guaranteed spacing
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = p.pillBg,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onOpenBrowser)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuietLeafIcons.CompassGlobe(tint = p.ink, size = 20.dp)
                            }
                        }

                        val hasText = draft.isNotBlank()
                        Surface(
                            shape = CircleShape,
                            color = if (hasText) p.accentAction else p.primaryBtnBg,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .clickable {
                                    val target = draft.trim()
                                    if (target.isNotEmpty()) onOpenUrl(target) else onOpenBrowser()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuietLeafIcons.ArrowUpGo(
                                    tint = if (hasText) Color.White else p.primaryBtnFg,
                                    size = 20.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Quick actions sheet (`38.dp` top corners, `28.dp` grouped cards)
    if (showActionsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showActionsSheet = false },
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassCircle(
                        size = 42.dp,
                        onClick = { showActionsSheet = false },
                        contentDescription = "Закрыть"
                    ) {
                        QuietLeafIcons.CloseX(tint = p.ink, size = 17.dp)
                    }
                    Text(
                        text = "Добавить в сессию",
                        fontFamily = InterSansFont,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.size(42.dp))
                }

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = p.panel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SheetActionRow(
                            title = "Открыть браузер",
                            icon = { c -> QuietLeafIcons.CompassGlobe(tint = c, size = 20.dp) },
                            onClick = {
                                showActionsSheet = false
                                onOpenBrowser()
                            }
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = p.divider,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        SheetActionRow(
                            title = "Вставить ссылку из буфера",
                            icon = { c -> QuietLeafIcons.ArrowUpGo(tint = c, size = 19.dp) },
                            onClick = {
                                val clip = clipboard.getText()?.text?.trim().orEmpty()
                                showActionsSheet = false
                                if (clip.isNotEmpty()) {
                                    onOpenUrl(clip)
                                } else {
                                    onOpenBrowser()
                                }
                            }
                        )
                        if (resumableNovel != null) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = p.divider,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                            SheetActionRow(
                                title = "Продолжить новеллу",
                                icon = { c -> QuietLeafIcons.BookOpen(tint = c, size = 20.dp) },
                                onClick = {
                                    showActionsSheet = false
                                    onResumeNovel()
                                }
                            )
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = p.divider,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        SheetActionRow(
                            title = "Читалка новелл",
                            icon = { c -> QuietLeafIcons.BookOpen(tint = c, size = 20.dp) },
                            onClick = {
                                showActionsSheet = false
                                onOpenDestination(AppDestination.NOVEL_READER)
                            }
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = p.divider,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        SheetActionRow(
                            title = "Глоссарий имён",
                            icon = { c -> QuietLeafIcons.GlossaryBook(tint = c, size = 20.dp) },
                            onClick = {
                                showActionsSheet = false
                                onOpenGlossary()
                            }
                        )
                    }
                }
            }
        }
    }

    // Model picker sheet (`38.dp` top corners, `28.dp` grouped cards)
    if (showModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassCircle(
                        size = 42.dp,
                        onClick = { showModelSheet = false },
                        contentDescription = "Закрыть"
                    ) {
                        QuietLeafIcons.CloseX(tint = p.ink, size = 17.dp)
                    }
                    Text(
                        text = "Выбор модели",
                        fontFamily = InterSansFont,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.size(42.dp))
                }

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = p.panel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        ApiProvider.entries.forEachIndexed { idx, provider ->
                            val selected = settings.apiProvider == provider
                            val prof = settings.profileFor(provider)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectProvider(provider)
                                        showModelSheet = false
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = provider.label,
                                        fontFamily = InterSansFont,
                                        fontSize = 17.sp,
                                        color = p.ink
                                    )
                                    val profHasKey = prof.apiKey.isNotBlank()
                                    val profModelLabel = if (!profHasKey && prof.model == provider.defaultModel) {
                                        "Модель не выбрана"
                                    } else {
                                        prof.model.ifBlank { "Модель не выбрана" }
                                    }
                                    Text(
                                        text = "$profModelLabel · ${if (profHasKey) "Ключ задан" else "Нет ключа"}",
                                        fontFamily = InterSansFont,
                                        fontSize = 13.sp,
                                        color = p.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 19.dp)
                                }
                            }
                            if (idx < ApiProvider.entries.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = p.divider,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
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
                            showModelSheet = false
                            onOpenDestination(AppDestination.SETTINGS)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Настроить API и глоссарий",
                            fontFamily = InterSansFont,
                            fontSize = 16.5.sp,
                            color = p.ink,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (settings.apiKey.isBlank()) "Нет ключа" else "Ключ задан",
                            fontFamily = InterSansFont,
                            fontSize = 14.sp,
                            color = if (settings.apiKey.isBlank()) p.accent else p.secondary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        QuietLeafIcons.ChevronRight(tint = p.secondary, size = 15.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    title: String,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit
) {
    val p = LocalQuietLeafPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            icon(p.ink.copy(alpha = 0.78f))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = title,
            fontFamily = InterSansFont,
            fontSize = 17.sp,
            color = p.ink,
            modifier = Modifier.weight(1f)
        )
        QuietLeafIcons.ChevronRight(tint = p.secondary, size = 15.dp)
    }
}
