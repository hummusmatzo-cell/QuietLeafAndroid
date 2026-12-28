package com.quietleaf.android.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quietleaf.android.R

@Immutable
data class QuietLeafPalette(
    val bg: Color,
    val sidebarBg: Color,
    val readerBg: Color,
    val panel: Color,
    val composer: Color,
    val composerBorder: Color,
    val pillBg: Color,
    val glassBg: Color,
    val glassBorder: Color,
    val ink: Color,
    val greeting: Color,
    val secondary: Color,
    val divider: Color,
    val accent: Color,
    val accentAction: Color,
    val primaryBtnBg: Color,
    val primaryBtnFg: Color,
    val isDark: Boolean
)

/** Default dark color palette for QuietLeaf Android. */
val QuietLeafDarkPalette = QuietLeafPalette(
    bg = Color(0xFF141414),
    sidebarBg = Color(0xFF111111),
    readerBg = Color(0xFF0A0A0A),
    panel = Color(0xFF212121),
    composer = Color(0xFF303030),
    composerBorder = Color(0xFF4A4A4A),
    pillBg = Color(0xFF3D3D3D),
    glassBg = Color(0xFF242424),
    glassBorder = Color(0x36FFFFFF),
    ink = Color(0xFFEDEDED),
    greeting = Color(0xFFC2C2C2),
    secondary = Color(0xFF8F8F8F),
    divider = Color(0x16FFFFFF),
    accent = Color(0xFFD97757),
    accentAction = Color(0xFFCC5C3B),
    primaryBtnBg = Color(0xFFF2F2F2),
    primaryBtnFg = Color(0xFF141414),
    isDark = true
)

/** Default light color palette for QuietLeaf Android. */
val QuietLeafLightPalette = QuietLeafPalette(
    bg = Color(0xFFF9F9F7),
    sidebarBg = Color(0xFFF5F5F5),
    readerBg = Color(0xFFFAFAFA),
    panel = Color(0xFFFFFFFF),
    composer = Color(0xFFFCFCFC),
    composerBorder = Color(0xFFC9C9C9),
    pillBg = Color(0xFFF0F0F0),
    glassBg = Color(0xEBFFFFFF),
    glassBorder = Color(0x1E000000),
    ink = Color(0xFF212121),
    greeting = Color(0xFF3D3D3D),
    secondary = Color(0xFF8F8F8F),
    divider = Color(0x12000000),
    accent = Color(0xFFCC5C3B),
    accentAction = Color(0xFFCC5C3B),
    primaryBtnBg = Color(0xFF141414),
    primaryBtnFg = Color(0xFFFFFFFF),
    isDark = false
)

val LocalQuietLeafPalette = staticCompositionLocalOf { QuietLeafDarkPalette }

val NewsreaderFont = FontFamily(
    Font(R.font.newsreader_regular, FontWeight.Normal),
    Font(R.font.newsreader_italic, FontWeight.Normal, FontStyle.Italic)
)

val InterSansFont = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium)
)

private val QuietLeafTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = NewsreaderFont,
        fontWeight = FontWeight.Normal,
        fontSize = 25.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = NewsreaderFont,
        fontWeight = FontWeight.Normal,
        fontSize = 27.sp,
        lineHeight = 33.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = NewsreaderFont,
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.35).sp
    ),
    titleMedium = TextStyle(
        fontFamily = InterSansFont,
        fontWeight = FontWeight.Medium,
        fontSize = 17.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = InterSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = InterSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = InterSansFont,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

@Composable
fun LiquidGlassCircle(
    size: Dp = 44.dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bgColor: Color = LocalQuietLeafPalette.current.glassBg,
    borderColor: Color = LocalQuietLeafPalette.current.glassBorder,
    contentDescription: String? = null,
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        shape = CircleShape,
        color = bgColor,
        border = BorderStroke(
            0.8.dp,
            Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.28f)))
        ),
        modifier = modifier
            .size(size)
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            }
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center, content = content)
    }
}

@Composable
fun LiquidGlassCapsule(
    height: Dp = 44.dp,
    modifier: Modifier = Modifier,
    bgColor: Color = LocalQuietLeafPalette.current.glassBg,
    borderColor: Color = LocalQuietLeafPalette.current.glassBorder,
    content: @Composable RowScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        border = BorderStroke(
            0.8.dp,
            Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.28f)))
        ),
        modifier = modifier.height(height)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
fun QuietLeafTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) QuietLeafDarkPalette else QuietLeafLightPalette
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent,
            background = palette.bg,
            surface = palette.panel,
            onBackground = palette.ink,
            onSurface = palette.ink,
            outline = palette.composerBorder
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            background = palette.bg,
            surface = palette.panel,
            onBackground = palette.ink,
            onSurface = palette.ink,
            outline = palette.composerBorder
        )
    }

    CompositionLocalProvider(LocalQuietLeafPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = QuietLeafTypography,
            content = content
        )
    }
}
