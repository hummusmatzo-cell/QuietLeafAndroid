package com.quietleaf.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quietleaf.android.model.AppDestination
import com.quietleaf.android.model.ChatSession
import com.quietleaf.android.model.LibraryEntry
import com.quietleaf.android.model.LibraryKind
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LiquidGlassCircle
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette
import com.quietleaf.android.ui.theme.NewsreaderFont

/**
 * Slide-reveal navigation sidebar:
 * rendered behind the sliding foreground screen at 82% viewport width.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuietLeafSidebar(
    width: Dp,
    active: AppDestination,
    chats: List<ChatSession>,
    library: List<LibraryEntry>,
    activeChatId: String?,
    onSelect: (AppDestination) -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenGlossary: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenChat: (ChatSession) -> Unit,
    onOpenLibraryEntry: (LibraryEntry) -> Unit,
    onRemoveLibraryEntry: (String) -> Unit,
    onDeleteChats: (Set<String>) -> Unit,
    onClearHistory: () -> Unit = {},
    onNewChat: () -> Unit
) {
    val p = LocalQuietLeafPalette.current
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var searchQuery by remember { mutableStateOf("") }
    var libFilter by remember { mutableStateOf(0) } // 0=Все, 1=Избранное, 2=Закладки

    val filteredLibrary = remember(library, searchQuery, libFilter) {
        val q = searchQuery.trim().lowercase()
        library.filter { entry ->
            val passFilter = when (libFilter) {
                1 -> entry.isFavorite
                2 -> entry.isBookmarked
                else -> true
            }
            val passQuery = q.isEmpty() || entry.title.lowercase().contains(q) || entry.url.lowercase().contains(q)
            passFilter && passQuery
        }
    }
    val filteredChats = remember(chats, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) chats
        else chats.filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
    }

    Column(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .background(p.sidebarBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 8.dp, bottom = 10.dp)
    ) {
        // Top header row: Newsreader title + circular Liquid Glass Search & Theme buttons
        if (selectMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LiquidGlassCircle(
                        size = 42.dp,
                        onClick = {
                            selectMode = false
                            selectedIds = emptySet()
                        }
                    ) {
                        QuietLeafIcons.CloseX(tint = p.ink, size = 16.dp)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Выбрано: ${selectedIds.size}",
                        fontFamily = InterSansFont,
                        color = p.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                LiquidGlassCircle(
                    size = 42.dp,
                    onClick = {
                        if (selectedIds.isNotEmpty()) {
                            onDeleteChats(selectedIds)
                            selectedIds = emptySet()
                            selectMode = false
                        }
                    }
                ) {
                    QuietLeafIcons.TrashBin(
                        tint = if (selectedIds.isNotEmpty()) Color(0xFFE05252) else p.secondary,
                        size = 18.dp
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Тихий лист",
                    fontFamily = NewsreaderFont,
                    fontSize = 27.sp,
                    color = p.ink,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.weight(1f))
                LiquidGlassCircle(size = 44.dp, onClick = onToggleTheme) {
                    QuietLeafIcons.ThemeMoonSun(tint = p.ink, isDark = p.isDark, size = 18.dp)
                }
                Spacer(modifier = Modifier.width(8.dp))
                LiquidGlassCircle(size = 44.dp, onClick = onOpenBrowser) {
                    QuietLeafIcons.SearchGlass(tint = p.ink, size = 18.dp)
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Scrollable navigation + recent chats
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
        ) {
            SidebarNavRow(
                label = "Новеллы",
                selected = active == AppDestination.NOVEL_READER,
                onClick = { onSelect(AppDestination.NOVEL_READER) }
            ) { c -> QuietLeafIcons.BookOpen(tint = c, size = 19.dp) }

            SidebarNavRow(
                label = "Браузер",
                selected = active == AppDestination.BROWSER,
                onClick = onOpenBrowser
            ) { c -> QuietLeafIcons.CompassGlobe(tint = c, size = 19.dp) }

            SidebarNavRow(
                label = "Глоссарий",
                selected = false,
                onClick = onOpenGlossary
            ) { c -> QuietLeafIcons.GlossaryBook(tint = c, size = 19.dp) }

            Spacer(modifier = Modifier.height(10.dp))

            // Compact live search across Library & Recents
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = p.panel,
                border = BorderStroke(0.6.dp, p.divider),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    QuietLeafIcons.SearchGlass(tint = p.secondary, size = 15.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Поиск по библиотеке и истории…",
                                fontFamily = InterSansFont,
                                fontSize = 13.5.sp,
                                color = p.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 13.5.sp, color = p.ink),
                            cursorBrush = SolidColor(p.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable { searchQuery = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            QuietLeafIcons.CloseX(tint = p.secondary, size = 12.dp)
                        }
                    }
                }
            }

            if (library.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Библиотека",
                    fontFamily = InterSansFont,
                    fontSize = 15.sp,
                    color = p.secondary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Все", "Избранное", "Закладки").forEachIndexed { idx, label ->
                        val activeChip = libFilter == idx
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (activeChip) p.pillBg else Color.Transparent,
                            border = if (activeChip) null else BorderStroke(0.6.dp, p.divider),
                            modifier = Modifier
                                .height(28.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { libFilter = idx }
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontFamily = InterSansFont,
                                    fontSize = 12.sp,
                                    color = if (activeChip) p.ink else p.secondary
                                )
                            }
                        }
                    }
                }
                if (filteredLibrary.isEmpty()) {
                    Text(
                        text = "Ничего не найдено",
                        fontFamily = InterSansFont,
                        fontSize = 13.5.sp,
                        color = p.secondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                    )
                } else {
                    for (entry in filteredLibrary.take(12)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenLibraryEntry(entry) }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            QuietLeafIcons.BookOpen(tint = p.secondary, size = 15.dp)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = entry.title,
                                fontFamily = InterSansFont,
                                color = p.ink,
                                fontSize = 15.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (entry.isFavorite) {
                                QuietLeafIcons.StarFavorite(tint = p.accent, filled = true, size = 13.dp)
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            if (entry.isBookmarked) {
                                QuietLeafIcons.BookmarkRibbon(tint = Color(0xFF0A84FF), filled = true, size = 13.dp)
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            if (selectMode) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .clickable { onRemoveLibraryEntry(entry.url) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    QuietLeafIcons.CloseX(tint = Color(0xFFE05252), size = 12.dp)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 'Недавние' header + filter/delete toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Недавние",
                    fontFamily = InterSansFont,
                    fontSize = 15.sp,
                    color = p.secondary
                )
                if (chats.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!selectMode) {
                            Text(
                                text = "Очистить",
                                fontFamily = InterSansFont,
                                fontSize = 13.sp,
                                color = p.secondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onClearHistory)
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    selectMode = !selectMode
                                    if (!selectMode) selectedIds = emptySet()
                                }
                                .padding(4.dp)
                        ) {
                            QuietLeafIcons.FilterLines(
                                tint = if (selectMode) p.ink else p.secondary,
                                size = 17.dp
                            )
                        }
                    }
                }
            }

            if (filteredChats.isEmpty()) {
                Text(
                    text = if (searchQuery.isBlank()) "Пока нет сессий" else "Нет совпадений",
                    fontFamily = InterSansFont,
                    fontSize = 15.sp,
                    color = p.secondary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp)
                )
            } else {
                for (chat in filteredChats) {
                    val isChecked = chat.id in selectedIds
                    val isActive = chat.id == activeChatId && !selectMode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isActive) p.panel else Color.Transparent)
                            .combinedClickable(
                                onClick = {
                                    if (selectMode) {
                                        selectedIds = if (isChecked) selectedIds - chat.id else selectedIds + chat.id
                                    } else {
                                        onOpenChat(chat)
                                    }
                                },
                                onLongClick = {
                                    selectMode = true
                                    selectedIds = selectedIds + chat.id
                                }
                            )
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selectMode) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (isChecked) p.accentAction else Color.Transparent,
                                border = if (isChecked) null else BorderStroke(1.4.dp, p.secondary),
                                modifier = Modifier.size(20.dp)
                            ) {
                                if (isChecked) {
                                    Box(contentAlignment = Alignment.Center) {
                                        QuietLeafIcons.CheckMark(tint = Color.White, size = 13.dp)
                                    }
                                }
                            }
                        } else {
                            when (chat.kind) {
                                "novel" -> QuietLeafIcons.BookOpen(tint = p.secondary, size = 16.dp)
                                else -> QuietLeafIcons.CompassGlobe(tint = p.secondary, size = 16.dp)
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = chat.title,
                            fontFamily = InterSansFont,
                            color = p.ink,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Sidebar footer: circular Settings button on the left, primary action capsule on the right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidGlassCircle(
                size = 48.dp,
                onClick = {
                    selectMode = false
                    selectedIds = emptySet()
                    onSelect(AppDestination.SETTINGS)
                }
            ) {
                Text(
                    text = "ТЛ",
                    fontFamily = InterSansFont,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.ink
                )
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = p.primaryBtnBg,
                modifier = Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable {
                        selectMode = false
                        selectedIds = emptySet()
                        onNewChat()
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 17.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    QuietLeafIcons.PlusThin(tint = p.primaryBtnFg, size = 16.dp)
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = "Новый чат",
                        fontFamily = InterSansFont,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = p.primaryBtnFg
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarNavRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    val p = LocalQuietLeafPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) p.panel else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon(if (selected) p.ink else p.ink.copy(alpha = 0.85f))
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            fontFamily = InterSansFont,
            fontSize = 18.sp,
            color = p.ink
        )
    }
}
