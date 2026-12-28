package com.quietleaf.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quietleaf.android.BuildConfig
import com.quietleaf.android.engine.CacheCleanupReport
import com.quietleaf.android.model.ApiProfile
import com.quietleaf.android.model.ApiProvider
import com.quietleaf.android.model.AppSettings
import com.quietleaf.android.model.AppThemeMode
import com.quietleaf.android.model.GlossaryCategory
import com.quietleaf.android.model.GlossaryCodec
import com.quietleaf.android.model.GlossaryEntry
import com.quietleaf.android.model.NovelThemeTint
import com.quietleaf.android.model.NovelViewMode
import com.quietleaf.android.security.KeystoreStatus
import com.quietleaf.android.security.SecurityAuditSnapshot
import com.quietleaf.android.ui.components.QuietLeafIcons
import com.quietleaf.android.ui.theme.InterSansFont
import com.quietleaf.android.ui.theme.LiquidGlassCircle
import com.quietleaf.android.ui.theme.LocalQuietLeafPalette
import com.quietleaf.android.ui.theme.NewsreaderFont

private val SelectionBlue = Color(0xFF0A84FF)
private val DestructiveRed = Color(0xFFDB9696)
private val StatusGreen = Color(0xFF4ADE80)

private enum class SettingsSubPage(val title: String) {
    ROOT("Настройки"),
    API("API и модель"),
    LANGUAGE("Язык перевода"),
    GLOSSARY("Глоссарий"),
    NOVEL("Читалка новелл"),
    STORAGE("Память и кэш"),
    SECURITY("Безопасность"),
    ABOUT("О приложении")
}

/**
 * Grouped Settings screen with sub-pages for API, language, glossary, reader, storage, and security.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    temporarySession: Boolean,
    securitySnapshot: SecurityAuditSnapshot,
    cacheReport: CacheCleanupReport?,
    apiTestRunning: Boolean,
    apiTestStatus: String?,
    fetchedModelsByProvider: Map<ApiProvider, List<String>> = emptyMap(),
    modelPickerProvider: ApiProvider? = null,
    onOpenModelPicker: (ApiProvider) -> Unit = {},
    onDismissModelPicker: () -> Unit = {},
    onClose: () -> Unit,
    onSelectProvider: (ApiProvider) -> Unit,
    onSaveApiConfig: (provider: ApiProvider, baseUrl: String, apiKey: String, model: String) -> Unit,
    onTestApi: (provider: ApiProvider, baseUrl: String, apiKey: String, model: String) -> Unit,
    onSetSourceLang: (String) -> Unit = {},
    onSetTargetLang: (String) -> Unit,
    onSaveGlossary: (String) -> Unit,
    onSetNovelViewMode: (NovelViewMode) -> Unit,
    onSetNovelFontSize: (Int) -> Unit,
    onSetNovelTint: (NovelThemeTint) -> Unit,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetScreenSecurity: (Boolean) -> Unit,
    onSetAllowInsecureLocalHttp: (Boolean) -> Unit,
    onResetKeystore: () -> Unit,
    onSetAutoCleanCacheMb: (Int) -> Unit,
    onWipePrivacyData: () -> Unit,
    onClearCache: () -> Unit
) {
    val p = LocalQuietLeafPalette.current
    var subPage by remember { mutableStateOf(SettingsSubPage.ROOT) }

    val mbText = cacheReport?.let { "%.1f МБ".format(it.remainingBytes / (1024.0 * 1024.0)) } ?: "0.0 МБ"
    val glossaryCount = remember(settings.glossaryText) {
        GlossaryCodec.parse(settings.glossaryText).size
    }
    val shortModel = remember(settings.apiModel, settings.apiKey, settings.apiProvider) {
        val visible = if (settings.apiKey.isBlank() && settings.apiModel == settings.apiProvider.defaultModel) {
            ""
        } else {
            settings.apiModel
        }
        visible.substringAfterLast('/').ifBlank { "Модель не выбрана" }
    }

    var editingProvider by remember { mutableStateOf(settings.apiProvider) }
    val activeProfile = settings.profileFor(editingProvider)
    val fetchedModelsForEditing = fetchedModelsByProvider[editingProvider].orEmpty()
    var baseUrl by remember(editingProvider) { mutableStateOf(activeProfile.baseUrl) }
    var apiKey by remember(editingProvider) { mutableStateOf(activeProfile.apiKey) }
    var modelName by remember(editingProvider) {
        mutableStateOf(
            if (activeProfile.apiKey.isBlank() && activeProfile.model == editingProvider.defaultModel) {
                ""
            } else {
                activeProfile.model
            }
        )
    }
    var isApiDirty by remember(editingProvider) { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    var modelSearchQuery by remember(modelPickerProvider) { mutableStateOf("") }
    var glossaryDraft by remember { mutableStateOf(settings.glossaryText) }
    var glossaryRawMode by remember { mutableStateOf(false) }
    var newTermSource by remember { mutableStateOf("") }
    var newTermTarget by remember { mutableStateOf("") }
    var newTermCategory by remember { mutableStateOf(GlossaryCategory.CHARACTER) }

    LaunchedEffect(settings.apiProvider) {
        if (!isApiDirty) {
            editingProvider = settings.apiProvider
        }
    }
    LaunchedEffect(settings.apiProfiles, editingProvider, isApiDirty) {
        if (!isApiDirty) {
            val prof = settings.profileFor(editingProvider)
            baseUrl = prof.baseUrl
            apiKey = prof.apiKey
            modelName = if (prof.apiKey.isBlank() && prof.model == editingProvider.defaultModel) "" else prof.model
        }
    }
    LaunchedEffect(settings.glossaryText) {
        if (glossaryDraft.isEmpty() && settings.glossaryText.isNotEmpty()) {
            glossaryDraft = settings.glossaryText
        }
    }

    BackHandler(enabled = subPage != SettingsSubPage.ROOT) {
        subPage = SettingsSubPage.ROOT
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (p.isDark) Color.Black else Color(0xFFE8E8E6))
            .statusBarsPadding()
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp),
            color = p.bg,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 6.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
        // Settings header: 44.dp glass circles flanking centered 17.sp SemiBold title
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidGlassCircle(
                size = 44.dp,
                onClick = {
                    if (subPage == SettingsSubPage.ROOT) {
                        if (isApiDirty) {
                            onSaveApiConfig(editingProvider, baseUrl, apiKey, modelName)
                            isApiDirty = false
                        }
                        if (glossaryDraft != settings.glossaryText) {
                            onSaveGlossary(glossaryDraft)
                        }
                        onClose()
                    } else {
                        subPage = SettingsSubPage.ROOT
                    }
                }
            ) {
                if (subPage == SettingsSubPage.ROOT) {
                    QuietLeafIcons.CloseX(tint = p.ink, size = 18.dp)
                } else {
                    QuietLeafIcons.ChevronLeft(tint = p.ink, size = 18.dp)
                }
            }

            Text(
                text = subPage.title,
                fontFamily = InterSansFont,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = p.ink,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            )

            when (subPage) {
                SettingsSubPage.ROOT -> {
                    LiquidGlassCircle(
                        size = 44.dp,
                        onClick = { subPage = SettingsSubPage.ABOUT }
                    ) {
                        QuietLeafIcons.InfoCircle(tint = p.ink, size = 19.dp)
                    }
                }
                SettingsSubPage.API -> {
                    LiquidGlassCircle(
                        size = 44.dp,
                        bgColor = if (p.isDark) Color(0x38FFFFFF) else Color(0xE6FFFFFF),
                        onClick = {
                            onSaveApiConfig(editingProvider, baseUrl, apiKey, modelName)
                            isApiDirty = false
                            subPage = SettingsSubPage.ROOT
                        }
                    ) {
                        QuietLeafIcons.CheckMark(tint = p.ink, size = 18.dp)
                    }
                }
                SettingsSubPage.GLOSSARY -> {
                    LiquidGlassCircle(
                        size = 44.dp,
                        bgColor = if (p.isDark) Color(0x38FFFFFF) else Color(0xE6FFFFFF),
                        onClick = {
                            onSaveGlossary(glossaryDraft)
                            subPage = SettingsSubPage.ROOT
                        }
                    ) {
                        QuietLeafIcons.CheckMark(tint = p.ink, size = 18.dp)
                    }
                }
                else -> Spacer(modifier = Modifier.size(44.dp))
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            when (subPage) {
                SettingsSubPage.ROOT -> {
                    // 1. Active API profile summary card
                    val hasKey = settings.apiKey.isNotBlank()
                    RowGroup {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(70.dp)
                                .clickable { subPage = SettingsSubPage.API }
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(p.readerBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "ТЛ",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = p.ink
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = settings.apiProvider.label,
                                    fontFamily = InterSansFont,
                                    fontSize = 17.sp,
                                    color = p.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    QuietLeafIcons.PersonMini(tint = p.secondary, size = 14.dp)
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "$shortModel · ${if (hasKey) "Ключ задан" else "Нет ключа"}",
                                        fontFamily = InterSansFont,
                                        fontSize = 15.sp,
                                        color = p.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            QuietLeafIcons.ChevronRight(tint = p.secondary, size = 15.dp)
                        }
                        IndentedDivider(start = 64.dp)
                        SettingsNavRow(
                            title = "Настроить API ключ",
                            tint = SelectionBlue,
                            showChevron = false,
                            icon = { c -> QuietLeafIcons.PlusThin(tint = c, size = 19.dp) },
                            onClick = { subPage = SettingsSubPage.API }
                        )
                    }

                    // 2. Standalone quick-action card for API connectivity check
                    RowGroup {
                        SettingsNavRow(
                            title = "Проверить соединение API",
                            tint = SelectionBlue,
                            showChevron = false,
                            icon = { c ->
                                if (apiTestRunning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(17.dp),
                                        strokeWidth = 2.dp,
                                        color = SelectionBlue
                                    )
                                } else {
                                    QuietLeafIcons.SparkTranslate(tint = c, size = 19.dp)
                                }
                            },
                            onClick = {
                                val textProf = settings.effectiveTextProfile()
                                val canTestWithoutKey = textProf.provider == ApiProvider.CUSTOM && textProf.baseUrl.isNotBlank()
                                if (textProf.apiKey.isNotBlank() || canTestWithoutKey) {
                                    onTestApi(textProf.provider, textProf.baseUrl, textProf.apiKey, textProf.model)
                                } else {
                                    subPage = SettingsSubPage.API
                                }
                            }
                        )
                    }

                    if (!apiTestStatus.isNullOrBlank()) {
                        Text(
                            text = apiTestStatus,
                            fontFamily = InterSansFont,
                            fontSize = 13.sp,
                            color = if (apiTestStatus.startsWith("Ошибка")) p.accent else StatusGreen,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }

                    // 2. Translation section
                    SectionLabel("Перевод")
                    RowGroup {
                        SettingsNavRow(
                            title = "API и модель",
                            value = settings.apiProvider.label,
                            icon = { c -> QuietLeafIcons.SparkTranslate(tint = c, size = 20.dp) },
                            onClick = { subPage = SettingsSubPage.API }
                        )
                        IndentedDivider()
                        SettingsNavRow(
                            title = "Язык перевода",
                            value = settings.targetLang,
                            icon = { c -> QuietLeafIcons.CompassGlobe(tint = c, size = 20.dp) },
                            onClick = { subPage = SettingsSubPage.LANGUAGE }
                        )
                        IndentedDivider()
                        SettingsNavRow(
                            title = "Глоссарий имён",
                            value = glossaryCount.toString(),
                            icon = { c -> QuietLeafIcons.GlossaryBook(tint = c, size = 20.dp) },
                            onClick = { subPage = SettingsSubPage.GLOSSARY }
                        )
                    }

                    // 3. App section
                    SectionLabel("Приложение")
                    RowGroup {
                        SettingsNavRow(
                            title = "Читалка новелл",
                            value = "${settings.novelViewMode.label} · ${settings.novelFontSizeSp}sp",
                            icon = { c -> QuietLeafIcons.BookOpen(tint = c, size = 20.dp) },
                            onClick = { subPage = SettingsSubPage.NOVEL }
                        )
                        IndentedDivider()
                        SettingsNavRow(
                            title = "Память и кэш",
                            value = mbText,
                            icon = { c -> QuietLeafIcons.GearSliders(tint = c, size = 20.dp) },
                            onClick = { subPage = SettingsSubPage.STORAGE }
                        )
                        IndentedDivider()
                        SettingsNavRow(
                            title = "Безопасность",
                            value = if (securitySnapshot.warnings.isEmpty()) "OK" else "${securitySnapshot.warnings.size} пред.",
                            icon = { c -> QuietLeafIcons.ShieldLock(tint = c, size = 20.dp) },
                            onClick = { subPage = SettingsSubPage.SECURITY }
                        )
                        IndentedDivider()
                        val bilingualOn = settings.novelViewMode == NovelViewMode.BILINGUAL
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .clickable {
                                    onSetNovelViewMode(
                                        if (bilingualOn) NovelViewMode.TRANSLATED else NovelViewMode.BILINGUAL
                                    )
                                }
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.width(26.dp), contentAlignment = Alignment.Center) {
                                QuietLeafIcons.FontAa(tint = p.ink.copy(alpha = 0.78f), size = 20.dp)
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "Билингва в новеллах",
                                fontFamily = InterSansFont,
                                fontSize = 17.sp,
                                color = p.ink,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = bilingualOn,
                                onCheckedChange = { checked ->
                                    onSetNovelViewMode(
                                        if (checked) NovelViewMode.BILINGUAL else NovelViewMode.TRANSLATED
                                    )
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = SelectionBlue,
                                    checkedBorderColor = SelectionBlue,
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = p.pillBg,
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                    }

                    // 4. Appearance section (3-tile Light/Dark/System selector)
                    SectionLabel("Оформление")
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = p.panel,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            for (choice in AppThemeMode.entries) {
                                val selected = settings.themeMode == choice
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { onSetThemeMode(choice) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(9.dp)
                                ) {
                                    ThemeThumbnail(
                                        mode = choice,
                                        selected = selected,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(68.dp)
                                    )
                                    Text(
                                        text = choice.label,
                                        fontFamily = InterSansFont,
                                        fontSize = 14.sp,
                                        color = if (selected) SelectionBlue else p.secondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // 5. Bottom destructive card for clearing cache
                    RowGroup {
                        SettingsNavRow(
                            title = "Очистить кэш ($mbText)",
                            tint = DestructiveRed,
                            showChevron = false,
                            icon = { c -> QuietLeafIcons.TrashBin(tint = c, size = 19.dp) },
                            onClick = onClearCache
                        )
                    }
                }

                SettingsSubPage.API -> {
                    SectionLabel("Профили провайдеров")
                    RowGroup {
                        ApiProvider.entries.forEachIndexed { idx, prov ->
                            val selected = settings.apiProvider == prov
                            val prof = settings.profileFor(prov)
                            val profHasKey = prof.apiKey.isNotBlank()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isApiDirty && editingProvider != prov) {
                                            onSaveApiConfig(editingProvider, baseUrl, apiKey, modelName)
                                        }
                                        val nextProf = settings.profileFor(prov)
                                        editingProvider = prov
                                        baseUrl = nextProf.baseUrl
                                        apiKey = nextProf.apiKey
                                        modelName = if (nextProf.apiKey.isBlank() && nextProf.model == prov.defaultModel) "" else nextProf.model
                                        isApiDirty = false
                                        onSelectProvider(prov)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = prov.label,
                                        fontFamily = InterSansFont,
                                        fontSize = 16.5.sp,
                                        color = p.ink
                                    )
                                    val profModelLabel = if (!profHasKey && prof.model == prov.defaultModel) {
                                        "Модель не выбрана"
                                    } else {
                                        prof.model.ifBlank { "Модель не выбрана" }
                                    }
                                    val statusLabel = when {
                                        prov == ApiProvider.CUSTOM && prof.baseUrl.isBlank() -> "URL не задан"
                                        profHasKey -> "Ключ задан"
                                        else -> "Нет ключа"
                                    }
                                    Text(
                                        text = "$profModelLabel · $statusLabel",
                                        fontFamily = InterSansFont,
                                        fontSize = 12.5.sp,
                                        color = if (profHasKey) StatusGreen else p.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 18.dp)
                                }
                            }
                            if (idx < ApiProvider.entries.lastIndex) {
                                IndentedDivider(start = 16.dp)
                            }
                        }
                    }

                    SectionLabel("Подключение: ${editingProvider.label}")
                    RowGroup {
                        SettingsFieldRow(
                            label = "Base URL",
                            value = baseUrl,
                            onValueChange = {
                                baseUrl = it
                                isApiDirty = true
                            },
                            placeholder = editingProvider.defaultBaseUrl.ifBlank { "https://..." },
                            trailing = if (editingProvider == ApiProvider.CUSTOM && baseUrl.isNotEmpty()) {
                                {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                baseUrl = ""
                                                isApiDirty = true
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        QuietLeafIcons.CloseX(tint = p.secondary, size = 14.dp)
                                    }
                                }
                            } else null
                        )
                        if (editingProvider.defaultBaseUrl.isNotBlank() && baseUrl.trim() != editingProvider.defaultBaseUrl) {
                            IndentedDivider(start = 16.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        baseUrl = editingProvider.defaultBaseUrl
                                        isApiDirty = true
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Сбросить URL по умолчанию (${editingProvider.label})",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.sp,
                                    color = SelectionBlue
                                )
                            }
                        }
                        IndentedDivider(start = 16.dp)
                        SettingsFieldRow(
                            label = "API Key",
                            value = apiKey,
                            onValueChange = {
                                apiKey = it
                                isApiDirty = true
                            },
                            placeholder = "sk-...",
                            isPassword = !showKey,
                            trailing = {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .clickable { showKey = !showKey },
                                    contentAlignment = Alignment.Center
                                ) {
                                    QuietLeafIcons.EyeToggle(tint = p.secondary, visible = showKey, size = 18.dp)
                                }
                            }
                        )
                        IndentedDivider(start = 16.dp)
                        SettingsFieldRow(
                            label = "Модель",
                            value = modelName,
                            onValueChange = {
                                modelName = it
                                isApiDirty = true
                            },
                            placeholder = "Нажмите «Проверить API» для списка моделей"
                        )
                        if (fetchedModelsForEditing.isNotEmpty()) {
                            IndentedDivider(start = 16.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenModelPicker(editingProvider) }
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Выбрать модель из списка (${fetchedModelsForEditing.size})",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SelectionBlue,
                                    modifier = Modifier.weight(1f)
                                )
                                QuietLeafIcons.ChevronRight(tint = SelectionBlue, size = 14.dp)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = p.primaryBtnBg,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(enabled = !apiTestRunning) {
                                    if (modelName.isNotBlank()) {
                                        onSaveApiConfig(editingProvider, baseUrl, apiKey, modelName)
                                        isApiDirty = false
                                    }
                                    onTestApi(editingProvider, baseUrl, apiKey, modelName)
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                if (apiTestRunning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = p.primaryBtnFg
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text(
                                    text = if (apiTestRunning) "Проверка…" else "Проверить API",
                                    fontFamily = InterSansFont,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = p.primaryBtnFg
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = p.panel,
                            modifier = Modifier
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    onSaveApiConfig(editingProvider, baseUrl, apiKey, modelName)
                                    isApiDirty = false
                                }
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Сохранить",
                                    fontFamily = InterSansFont,
                                    fontSize = 14.5.sp,
                                    color = p.ink
                                )
                            }
                        }
                    }

                    if (!apiTestStatus.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = p.panel,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = apiTestStatus,
                                fontFamily = InterSansFont,
                                fontSize = 13.5.sp,
                                color = if (apiTestStatus.startsWith("Ошибка")) p.accent else StatusGreen,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }
                    }

                    if (baseUrl.trim().lowercase().startsWith("http://")) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = p.panel,
                            border = BorderStroke(0.7.dp, p.accent.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Внимание: указан незашифрованный HTTP. Разрешён только для локальных серверов (Ollama/LAN) при включённой опции в разделе «Безопасность».",
                                fontFamily = InterSansFont,
                                fontSize = 13.sp,
                                color = p.accent,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }
                    }

                    Text(
                        text = "Ключ хранится зашифрованным в AndroidKeyStore (AES-256-GCM) и отправляется только на указанный Base URL без редиректов.",
                        fontFamily = InterSansFont,
                        fontSize = 13.sp,
                        color = p.secondary,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                SettingsSubPage.LANGUAGE -> {
                    val srcLanguages = listOf("Авто", "Корейский", "Японский", "Китайский", "Английский")
                    SectionLabel("Язык оригинала")
                    RowGroup {
                        srcLanguages.forEachIndexed { idx, lang ->
                            val selected = settings.sourceLang == lang
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .clickable { onSetSourceLang(lang) }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = lang,
                                    fontFamily = InterSansFont,
                                    fontSize = 16.5.sp,
                                    color = p.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 18.dp)
                                }
                            }
                            if (idx < srcLanguages.lastIndex) {
                                IndentedDivider(start = 16.dp)
                            }
                        }
                    }
                    val languages = listOf("Русский", "English", "Українська", "Қазақша")
                    SectionLabel("Целевой язык")
                    RowGroup {
                        languages.forEachIndexed { idx, lang ->
                            val selected = settings.targetLang == lang
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .clickable { onSetTargetLang(lang) }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = lang,
                                    fontFamily = InterSansFont,
                                    fontSize = 17.sp,
                                    color = p.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 18.dp)
                                }
                            }
                            if (idx < languages.lastIndex) {
                                IndentedDivider(start = 16.dp)
                            }
                        }
                    }
                    Text(
                        text = "Используется при переводе глав новелл через LLM API.",
                        fontFamily = InterSansFont,
                        fontSize = 13.sp,
                        color = p.secondary,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                SettingsSubPage.GLOSSARY -> {
                    val parsedEntries = remember(glossaryDraft) { GlossaryCodec.parse(glossaryDraft) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (glossaryRawMode) "Текстовый режим" else "Структурированный глоссарий (${parsedEntries.size})",
                            fontFamily = InterSansFont,
                            fontSize = 14.5.sp,
                            color = p.secondary
                        )
                        Text(
                            text = if (glossaryRawMode) "Карточки" else "Как текст",
                            fontFamily = InterSansFont,
                            fontSize = 13.5.sp,
                            color = SelectionBlue,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { glossaryRawMode = !glossaryRawMode }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    if (glossaryRawMode) {
                        RowGroup {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                            ) {
                                if (glossaryDraft.isEmpty()) {
                                    Text(
                                        text = "[Имя] 성진우 = Сон Джинву\n[Термин] Hunter = Охотник",
                                        fontFamily = InterSansFont,
                                        fontSize = 15.5.sp,
                                        lineHeight = 23.sp,
                                        color = p.secondary
                                    )
                                }
                                BasicTextField(
                                    value = glossaryDraft,
                                    onValueChange = { glossaryDraft = it },
                                    minLines = 8,
                                    maxLines = 18,
                                    textStyle = TextStyle(
                                        fontFamily = InterSansFont,
                                        fontSize = 15.5.sp,
                                        lineHeight = 23.sp,
                                        color = p.ink
                                    ),
                                    cursorBrush = SolidColor(p.accent),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    } else {
                        // Quick add card
                        RowGroup {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (cat in GlossaryCategory.entries) {
                                        val sel = newTermCategory == cat
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = if (sel) p.pillBg else Color.Transparent,
                                            border = if (sel) null else BorderStroke(0.6.dp, p.divider),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(34.dp)
                                                .clip(RoundedCornerShape(999.dp))
                                                .clickable { newTermCategory = cat }
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(cat.label, fontFamily = InterSansFont, fontSize = 13.sp, color = if (sel) p.ink else p.secondary)
                                            }
                                        }
                                    }
                                }
                                SettingsFieldRow(
                                    label = "Оригинал",
                                    value = newTermSource,
                                    onValueChange = { newTermSource = it },
                                    placeholder = "성진우"
                                )
                                IndentedDivider(start = 16.dp)
                                SettingsFieldRow(
                                    label = "Перевод",
                                    value = newTermTarget,
                                    onValueChange = { newTermTarget = it },
                                    placeholder = "Сон Джинву"
                                )
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = p.primaryBtnBg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable(enabled = newTermSource.isNotBlank() && newTermTarget.isNotBlank()) {
                                            val updated = GlossaryCodec.upsert(
                                                glossaryDraft,
                                                GlossaryEntry(newTermSource, newTermTarget, newTermCategory)
                                            )
                                            glossaryDraft = updated
                                            onSaveGlossary(updated)
                                            newTermSource = ""
                                            newTermTarget = ""
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            "+ Добавить термин",
                                            fontFamily = InterSansFont,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = p.primaryBtnFg
                                        )
                                    }
                                }
                            }
                        }

                        if (parsedEntries.isNotEmpty()) {
                            RowGroup {
                                parsedEntries.forEachIndexed { idx, entry ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${entry.source} → ${entry.target}",
                                                fontFamily = InterSansFont,
                                                fontSize = 15.5.sp,
                                                color = p.ink
                                            )
                                            Text(
                                                text = entry.category.label,
                                                fontFamily = InterSansFont,
                                                fontSize = 12.sp,
                                                color = p.secondary
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    val updated = GlossaryCodec.remove(glossaryDraft, entry.source)
                                                    glossaryDraft = updated
                                                    onSaveGlossary(updated)
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            QuietLeafIcons.TrashBin(tint = DestructiveRed, size = 16.dp)
                                        }
                                    }
                                    if (idx < parsedEntries.lastIndex) {
                                        IndentedDivider(start = 16.dp)
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = "Глоссарий передаётся в каждый запрос перевода новелл. Нажмите галочку вверху справа, чтобы сохранить.",
                        fontFamily = InterSansFont,
                        fontSize = 13.sp,
                        color = p.secondary,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                SettingsSubPage.NOVEL -> {
                    SectionLabel("Предпросмотр")
                    RowGroup {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (settings.novelViewMode == NovelViewMode.BILINGUAL) {
                                Text(
                                    text = "The evening wind carried the scent of rain across the courtyard.",
                                    fontFamily = InterSansFont,
                                    fontSize = (settings.novelFontSizeSp - 4).coerceAtLeast(12).sp,
                                    color = p.secondary
                                )
                            }
                            Text(
                                text = "Вечерний ветер донёс через двор запах дождя.",
                                fontFamily = NewsreaderFont,
                                fontSize = settings.novelFontSizeSp.sp,
                                lineHeight = (settings.novelFontSizeSp * settings.novelLineHeightMul).sp,
                                color = p.ink
                            )
                        }
                    }

                    SectionLabel("Режим отображения")
                    RowGroup {
                        NovelViewMode.entries.forEachIndexed { idx, mode ->
                            val selected = settings.novelViewMode == mode
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(51.dp)
                                    .clickable { onSetNovelViewMode(mode) }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = mode.label,
                                    fontFamily = InterSansFont,
                                    fontSize = 17.sp,
                                    color = p.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 18.dp)
                                }
                            }
                            if (idx < NovelViewMode.entries.lastIndex) {
                                IndentedDivider(start = 16.dp)
                            }
                        }
                    }

                    SectionLabel("Шрифт")
                    RowGroup {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Размер текста",
                                fontFamily = InterSansFont,
                                fontSize = 17.sp,
                                color = p.ink
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                LiquidGlassCircle(
                                    size = 34.dp,
                                    onClick = { onSetNovelFontSize(settings.novelFontSizeSp - 1) }
                                ) {
                                    Text("−", fontSize = 18.sp, color = p.ink)
                                }
                                Text(
                                    text = "${settings.novelFontSizeSp} sp",
                                    fontFamily = InterSansFont,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = p.ink
                                )
                                LiquidGlassCircle(
                                    size = 34.dp,
                                    onClick = { onSetNovelFontSize(settings.novelFontSizeSp + 1) }
                                ) {
                                    Text("+", fontSize = 18.sp, color = p.ink)
                                }
                            }
                        }
                    }

                    SectionLabel("Фон страницы")
                    RowGroup {
                        NovelThemeTint.entries.forEachIndexed { idx, tint ->
                            val selected = settings.novelTint == tint
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(51.dp)
                                    .clickable { onSetNovelTint(tint) }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = tint.label,
                                    fontFamily = InterSansFont,
                                    fontSize = 17.sp,
                                    color = p.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 18.dp)
                                }
                            }
                            if (idx < NovelThemeTint.entries.lastIndex) {
                                IndentedDivider(start = 16.dp)
                            }
                        }
                    }
                }

                SettingsSubPage.STORAGE -> {
                    SectionLabel("Кэш")
                    RowGroup {
                        InfoValueRow(title = "Занято данными", value = mbText)
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(title = "Лимит автоочистки", value = "${settings.autoCleanCacheMb} МБ")
                    }
                    SectionLabel("Лимит диска")
                    RowGroup {
                        val quotas = listOf(60, 120, 250, 500)
                        quotas.forEachIndexed { idx, mb ->
                            val selected = settings.autoCleanCacheMb == mb
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .clickable { onSetAutoCleanCacheMb(mb) }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "$mb МБ",
                                    fontFamily = InterSansFont,
                                    fontSize = 17.sp,
                                    color = p.ink,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 18.dp)
                                }
                            }
                            if (idx < quotas.lastIndex) {
                                IndentedDivider(start = 16.dp)
                            }
                        }
                    }
                    RowGroup {
                        SettingsNavRow(
                            title = "Очистить кэш сейчас",
                            tint = DestructiveRed,
                            showChevron = false,
                            icon = { c -> QuietLeafIcons.TrashBin(tint = c, size = 19.dp) },
                            onClick = onClearCache
                        )
                    }
                    Text(
                        text = "Сохранённые переводы глав новелл хранятся локально; старые файлы автоматически удаляются при превышении лимита диска.",
                        fontFamily = InterSansFont,
                        fontSize = 13.sp,
                        color = p.secondary,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                SettingsSubPage.SECURITY -> {
                    val ksLabel = securitySnapshot.keystoreStatus.label
                    val buildLabel = if (securitySnapshot.isDebugBuild) "Debug" else "Release (R8 Full)"
                    SectionLabel("Реальный статус защиты")
                    RowGroup {
                        InfoValueRow(title = "AndroidKeyStore", value = ksLabel)
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(title = "Сборка", value = buildLabel)
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(title = "Подпись APK", value = securitySnapshot.signingCertShortSha256)
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(
                            title = "Приватная сессия",
                            value = if (temporarySession) "Включена" else "Выкл."
                        )
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(title = "Облачный бэкап", value = "Отключён")
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(
                            title = "Сетевая защита",
                            value = if (settings.allowInsecureLocalHttp) "HTTPS + LAN HTTP" else "Только HTTPS"
                        )
                    }

                    if (securitySnapshot.warnings.isNotEmpty()) {
                        SectionLabel("Обнаруженные замечания (${securitySnapshot.warnings.size})")
                        RowGroup {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (w in securitySnapshot.warnings) {
                                    Text(
                                        text = "• $w",
                                        fontFamily = InterSansFont,
                                        fontSize = 13.5.sp,
                                        lineHeight = 19.sp,
                                        color = p.accent
                                    )
                                }
                            }
                        }
                    }

                    if (securitySnapshot.keystoreStatus == KeystoreStatus.CORRUPTED_OR_INVALIDATED) {
                        RowGroup {
                            SettingsNavRow(
                                title = "Сбросить и пересоздать Keystore",
                                tint = SelectionBlue,
                                showChevron = false,
                                icon = { c -> QuietLeafIcons.ShieldLock(tint = c, size = 19.dp) },
                                onClick = onResetKeystore
                            )
                        }
                    }

                    SectionLabel("Политики безопасности")
                    RowGroup {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 54.dp)
                                .clickable { onSetScreenSecurity(!settings.screenSecurityEnabled) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Защита от скриншотов",
                                fontFamily = InterSansFont,
                                fontSize = 17.sp,
                                color = p.ink,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = settings.screenSecurityEnabled,
                                onCheckedChange = onSetScreenSecurity,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = SelectionBlue,
                                    checkedBorderColor = SelectionBlue,
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = p.pillBg,
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                        IndentedDivider(start = 16.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 54.dp)
                                .clickable { onSetAllowInsecureLocalHttp(!settings.allowInsecureLocalHttp) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Разрешить локальный HTTP",
                                    fontFamily = InterSansFont,
                                    fontSize = 16.5.sp,
                                    color = p.ink
                                )
                                Text(
                                    text = "Только Ollama / LAN без шифрования",
                                    fontFamily = InterSansFont,
                                    fontSize = 12.sp,
                                    color = p.secondary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = settings.allowInsecureLocalHttp,
                                onCheckedChange = onSetAllowInsecureLocalHttp,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = SelectionBlue,
                                    checkedBorderColor = SelectionBlue,
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = p.pillBg,
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                    }

                    RowGroup {
                        SettingsNavRow(
                            title = "Очистить историю, cookies и кэш",
                            tint = DestructiveRed,
                            showChevron = false,
                            icon = { c -> QuietLeafIcons.TrashBin(tint = c, size = 19.dp) },
                            onClick = onWipePrivacyData
                        )
                    }
                    Text(
                        text = "Проверки root и динамического анализа носят информационный характер и не блокируют обычных пользователей. Для максимальной защиты устанавливайте подписанную release-сборку.",
                        fontFamily = InterSansFont,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = p.secondary,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                SettingsSubPage.ABOUT -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        QuietLeafIcons.QuietLeafEmblem(tint = p.accent, cutColor = p.bg, size = 48.dp)
                        Text(
                            text = "Тихий лист",
                            fontFamily = NewsreaderFont,
                            fontSize = 28.sp,
                            color = p.ink
                        )
                        Text(
                            text = "Версия ${BuildConfig.VERSION_NAME}",
                            fontFamily = InterSansFont,
                            fontSize = 14.sp,
                            color = p.secondary
                        )
                    }
                    RowGroup {
                        InfoValueRow(title = "Движок перевода", value = "LLM API")
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(title = "Режимы", value = "Новеллы · Браузер")
                        IndentedDivider(start = 16.dp)
                        InfoValueRow(title = "Шрифты", value = "Newsreader · Inter")
                    }
                }
            }
        }
            }
        }
    }

    if (modelPickerProvider == editingProvider && fetchedModelsForEditing.isNotEmpty()) {
        val filteredModels = remember(fetchedModelsForEditing, modelSearchQuery) {
            val q = modelSearchQuery.trim().lowercase()
            if (q.isEmpty()) fetchedModelsForEditing
            else fetchedModelsForEditing.filter { it.lowercase().contains(q) }
        }
        ModalBottomSheet(
            onDismissRequest = onDismissModelPicker,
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
                    LiquidGlassCircle(size = 40.dp, onClick = onDismissModelPicker) {
                        QuietLeafIcons.CloseX(tint = p.ink, size = 15.dp)
                    }
                    Text(
                        text = "Модели · ${editingProvider.label} (${fetchedModelsForEditing.size})",
                        fontFamily = InterSansFont,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.size(40.dp))
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = p.panel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QuietLeafIcons.SearchGlass(tint = p.secondary, size = 14.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (modelSearchQuery.isEmpty()) {
                                Text(
                                    text = "Поиск по моделям…",
                                    fontFamily = InterSansFont,
                                    fontSize = 13.5.sp,
                                    color = p.secondary
                                )
                            }
                            BasicTextField(
                                value = modelSearchQuery,
                                onValueChange = { modelSearchQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 13.5.sp, color = p.ink),
                                cursorBrush = SolidColor(p.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = p.panel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                ) {
                    LazyColumn {
                        items(filteredModels, key = { it }) { candidate ->
                            val isChosen = modelName.trim() == candidate
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        modelName = candidate
                                        isApiDirty = false
                                        onSaveApiConfig(editingProvider, baseUrl, apiKey, candidate)
                                        onDismissModelPicker()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = candidate,
                                    fontFamily = InterSansFont,
                                    fontSize = 14.5.sp,
                                    fontWeight = if (isChosen) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isChosen) SelectionBlue else p.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isChosen) {
                                    QuietLeafIcons.CheckMark(tint = SelectionBlue, size = 16.dp)
                                }
                            }
                            IndentedDivider(start = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowGroup(content: @Composable ColumnScope.() -> Unit) {
    val p = LocalQuietLeafPalette.current
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = p.panel,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(content = content)
    }
}

@Composable
private fun IndentedDivider(start: Dp = 56.dp) {
    val p = LocalQuietLeafPalette.current
    HorizontalDivider(
        thickness = 0.5.dp,
        color = p.divider,
        modifier = Modifier.padding(start = start, end = 16.dp)
    )
}

@Composable
private fun SectionLabel(title: String) {
    val p = LocalQuietLeafPalette.current
    Text(
        text = title,
        fontFamily = InterSansFont,
        fontSize = 15.sp,
        color = p.secondary,
        modifier = Modifier.padding(start = 16.dp, top = 6.dp, bottom = 0.dp)
    )
}

@Composable
private fun SettingsNavRow(
    title: String,
    value: String = "",
    tint: Color? = null,
    showChevron: Boolean = true,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit
) {
    val p = LocalQuietLeafPalette.current
    val textColor = tint ?: p.ink
    val iconColor = tint ?: p.ink.copy(alpha = 0.78f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(51.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.width(26.dp),
            contentAlignment = Alignment.Center
        ) {
            icon(iconColor)
        }
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = title,
            fontFamily = InterSansFont,
            fontSize = 17.sp,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (value.isNotEmpty()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = value,
                fontFamily = InterSansFont,
                fontSize = 16.sp,
                color = p.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (showChevron) {
            Spacer(modifier = Modifier.width(8.dp))
            QuietLeafIcons.ChevronRight(tint = p.secondary, size = 15.dp)
        }
    }
}

@Composable
private fun InfoValueRow(title: String, value: String) {
    val p = LocalQuietLeafPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 51.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontFamily = InterSansFont,
            fontSize = 16.sp,
            color = p.ink,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            fontFamily = InterSansFont,
            fontSize = 14.5.sp,
            color = p.secondary,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SettingsFieldRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isPassword: Boolean = false,
    trailing: @Composable (() -> Unit)? = null
) {
    val p = LocalQuietLeafPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontFamily = InterSansFont,
            fontSize = 15.sp,
            color = p.secondary,
            modifier = Modifier.width(84.dp)
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontFamily = InterSansFont,
                    fontSize = 14.5.sp,
                    lineHeight = 19.sp,
                    color = p.secondary.copy(alpha = 0.6f)
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                textStyle = TextStyle(fontFamily = InterSansFont, fontSize = 15.sp, color = p.ink),
                cursorBrush = SolidColor(p.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
        trailing?.invoke()
    }
}

/** Light / Dark / System theme thumbnail preview. */
@Composable
private fun ThemeThumbnail(
    mode: AppThemeMode,
    selected: Boolean,
    modifier: Modifier = Modifier
) {
    val baseBg = if (mode == AppThemeMode.DARK) Color(0xFF141414) else Color.White
    val borderColor = if (selected) SelectionBlue else Color.Gray.copy(alpha = 0.25f)
    val borderWidth = if (selected) 2.dp else 0.7.dp

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = baseBg,
        border = BorderStroke(borderWidth, borderColor),
        modifier = modifier
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            if (mode == AppThemeMode.SYSTEM) {
                val diag = Path().apply {
                    moveTo(w, 0f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(diag, color = Color(0xFF141414))
            }

            val inset = 8.dp.toPx()
            drawRoundRect(
                color = Color.Gray.copy(alpha = 0.32f),
                topLeft = Offset(inset, inset),
                size = Size((w - inset * 2f).coerceAtLeast(1f), (h - inset * 2f).coerceAtLeast(1f)),
                cornerRadius = CornerRadius(9.dp.toPx()),
                style = Stroke(width = 0.8.dp.toPx())
            )

            val pad = 15.dp.toPx()
            val barH = 3.dp.toPx()
            drawRoundRect(
                color = Color.Gray.copy(alpha = 0.82f),
                topLeft = Offset(pad, pad),
                size = Size(34.dp.toPx().coerceAtMost(w * 0.48f), barH),
                cornerRadius = CornerRadius(barH / 2f)
            )
            drawRoundRect(
                color = Color.Gray.copy(alpha = 0.65f),
                topLeft = Offset(pad, pad + 7.dp.toPx()),
                size = Size(24.dp.toPx().coerceAtMost(w * 0.35f), barH),
                cornerRadius = CornerRadius(barH / 2f)
            )

            drawCircle(
                color = Color(0xFFD97757),
                radius = 5.5.dp.toPx(),
                center = Offset(w - 18.dp.toPx(), h - 18.dp.toPx())
            )
        }
    }
}
