package com.quietleaf.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 100% original QuietLeaf emblem & unified thin-stroke icon set (1.4–1.5dp optical weight)
 * designed for the warm minimal reading aesthetic.
 */
object QuietLeafIcons {

    /**
     * Original QuietLeaf brand mark: organic asymmetric botanical leaf with curved midrib
     * cutout and a warm dewdrop accent (distinct from any third-party trademark).
     */
    @Composable
    fun QuietLeafEmblem(tint: Color, cutColor: Color, size: Dp = 42.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height

            val leaf = Path().apply {
                moveTo(w * 0.22f, h * 0.80f)
                cubicTo(w * 0.14f, h * 0.50f, w * 0.36f, h * 0.16f, w * 0.82f, h * 0.16f)
                cubicTo(w * 0.86f, h * 0.56f, w * 0.58f, h * 0.84f, w * 0.22f, h * 0.80f)
                close()
            }
            drawPath(leaf, color = tint)

            // Curved central midrib cutout
            val midrib = Path().apply {
                moveTo(w * 0.18f, h * 0.84f)
                quadraticTo(w * 0.44f, h * 0.56f, w * 0.67f, h * 0.33f)
            }
            drawPath(
                midrib,
                color = cutColor,
                style = Stroke(width = w * 0.068f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            // Subtle side vein cutout
            val vein = Path().apply {
                moveTo(w * 0.46f, h * 0.54f)
                quadraticTo(w * 0.50f, h * 0.64f, w * 0.61f, h * 0.64f)
            }
            drawPath(
                vein,
                color = cutColor,
                style = Stroke(width = w * 0.048f, cap = StrokeCap.Round)
            )

            // Small warm dewdrop accent
            drawCircle(
                color = tint.copy(alpha = 0.85f),
                radius = w * 0.068f,
                center = Offset(w * 0.28f, h * 0.26f)
            )
        }
    }

    /** Minimal 3-bar menu icon (100% / 100% / 55% bar widths). */
    @Composable
    fun UnequalMenu(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            drawLine(tint, Offset(w * 0.10f, h * 0.24f), Offset(w * 0.90f, h * 0.24f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.10f, h * 0.50f), Offset(w * 0.90f, h * 0.50f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.10f, h * 0.76f), Offset(w * 0.54f, h * 0.76f), sw, StrokeCap.Round)
        }
    }

    /** Open book icon for Novels mode. */
    @Composable
    fun BookOpen(tint: Color, size: Dp = 20.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val left = Path().apply {
                moveTo(w * 0.50f, h * 0.28f)
                quadraticTo(w * 0.30f, h * 0.18f, w * 0.12f, h * 0.25f)
                lineTo(w * 0.12f, h * 0.77f)
                quadraticTo(w * 0.30f, h * 0.70f, w * 0.50f, h * 0.80f)
                close()
            }
            val right = Path().apply {
                moveTo(w * 0.50f, h * 0.28f)
                quadraticTo(w * 0.70f, h * 0.18f, w * 0.88f, h * 0.25f)
                lineTo(w * 0.88f, h * 0.77f)
                quadraticTo(w * 0.70f, h * 0.70f, w * 0.50f, h * 0.80f)
                close()
            }
            drawPath(left, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(right, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    /** Compass globe icon for built-in Browser. */
    @Composable
    fun CompassGlobe(tint: Color, size: Dp = 20.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = w * 0.37f
            drawCircle(tint, radius = r, center = Offset(cx, cy), style = Stroke(sw))
            drawLine(tint, Offset(cx - r, cy), Offset(cx + r, cy), sw, StrokeCap.Round)
            drawOval(tint, Offset(cx - r * 0.48f, cy - r), Size(r * 0.96f, r * 2f), style = Stroke(sw))
        }
    }

    /** Glossary bookmark book icon. */
    @Composable
    fun GlossaryBook(tint: Color, size: Dp = 20.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            drawRoundRect(
                tint,
                Offset(w * 0.18f, h * 0.14f),
                Size(w * 0.64f, h * 0.72f),
                CornerRadius(3.dp.toPx()),
                style = Stroke(sw)
            )
            drawLine(tint, Offset(w * 0.34f, h * 0.38f), Offset(w * 0.66f, h * 0.38f), sw, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.34f, h * 0.54f), Offset(w * 0.58f, h * 0.54f), sw, StrokeCap.Round)
        }
    }

    /** Clean 4-point translation sparkle (minimal diamond star). */
    @Composable
    fun SparkTranslate(tint: Color, size: Dp = 20.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val star = Path().apply {
                moveTo(w * 0.48f, h * 0.14f)
                quadraticTo(w * 0.50f, h * 0.48f, w * 0.84f, h * 0.50f)
                quadraticTo(w * 0.50f, h * 0.52f, w * 0.48f, h * 0.86f)
                quadraticTo(w * 0.46f, h * 0.52f, w * 0.12f, h * 0.50f)
                quadraticTo(w * 0.46f, h * 0.48f, w * 0.48f, h * 0.14f)
                close()
            }
            drawPath(star, tint, style = Stroke(sw, join = StrokeJoin.Round))
            drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.78f, h * 0.22f))
        }
    }

    /** Moon/Sun theme toggle icon. */
    @Composable
    fun ThemeMoonSun(tint: Color, isDark: Boolean, size: Dp = 20.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val sw = 1.45.dp.toPx()
            if (isDark) {
                val sunR = w * 0.18f
                drawCircle(tint, radius = sunR, center = Offset(cx, cy), style = Stroke(sw))
                for (i in 0 until 8) {
                    val a = 2.0 * PI * i / 8.0
                    drawLine(
                        tint,
                        Offset(cx + (w * 0.29f * cos(a)).toFloat(), cy + (w * 0.29f * sin(a)).toFloat()),
                        Offset(cx + (w * 0.39f * cos(a)).toFloat(), cy + (w * 0.39f * sin(a)).toFloat()),
                        sw,
                        StrokeCap.Round
                    )
                }
            } else {
                val moon = Path().apply {
                    moveTo(w * 0.62f, h * 0.16f)
                    cubicTo(w * 0.28f, h * 0.20f, w * 0.16f, h * 0.58f, w * 0.42f, h * 0.78f)
                    cubicTo(w * 0.60f, h * 0.90f, w * 0.82f, h * 0.78f, w * 0.84f, h * 0.60f)
                    cubicTo(w * 0.64f, h * 0.66f, w * 0.46f, h * 0.50f, w * 0.52f, h * 0.30f)
                    cubicTo(w * 0.54f, h * 0.24f, w * 0.58f, h * 0.19f, w * 0.62f, h * 0.16f)
                    close()
                }
                drawPath(moon, tint, style = Stroke(sw, join = StrokeJoin.Round))
            }
        }
    }

    @Composable
    fun SearchGlass(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.5.dp.toPx()
            drawCircle(tint, radius = s * 0.28f, center = Offset(s * 0.43f, s * 0.43f), style = Stroke(sw))
            drawLine(tint, Offset(s * 0.64f, s * 0.64f), Offset(s * 0.85f, s * 0.85f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun ArrowUpGo(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.8.dp.toPx()
            drawLine(tint, Offset(s * 0.5f, s * 0.80f), Offset(s * 0.5f, s * 0.22f), sw, StrokeCap.Round)
            val head = Path().apply {
                moveTo(s * 0.26f, s * 0.45f)
                lineTo(s * 0.50f, s * 0.20f)
                lineTo(s * 0.74f, s * 0.45f)
            }
            drawPath(head, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    @Composable
    fun PlusThin(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.6.dp.toPx()
            drawLine(tint, Offset(s * 0.5f, s * 0.18f), Offset(s * 0.5f, s * 0.82f), sw, StrokeCap.Round)
            drawLine(tint, Offset(s * 0.18f, s * 0.5f), Offset(s * 0.82f, s * 0.5f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun CloseX(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.5.dp.toPx()
            drawLine(tint, Offset(s * 0.24f, s * 0.24f), Offset(s * 0.76f, s * 0.76f), sw, StrokeCap.Round)
            drawLine(tint, Offset(s * 0.76f, s * 0.24f), Offset(s * 0.24f, s * 0.76f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun ChevronLeft(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.55.dp.toPx()
            val p = Path().apply {
                moveTo(s * 0.64f, s * 0.20f)
                lineTo(s * 0.34f, s * 0.50f)
                lineTo(s * 0.64f, s * 0.80f)
            }
            drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    @Composable
    fun ChevronRight(tint: Color, size: Dp = 15.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            val p = Path().apply {
                moveTo(s * 0.36f, s * 0.22f)
                lineTo(s * 0.66f, s * 0.50f)
                lineTo(s * 0.36f, s * 0.78f)
            }
            drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    @Composable
    fun InfoCircle(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            drawCircle(tint, radius = s * 0.40f, style = Stroke(sw))
            drawCircle(tint, radius = s * 0.052f, center = Offset(s * 0.50f, s * 0.32f))
            drawLine(tint, Offset(s * 0.50f, s * 0.45f), Offset(s * 0.50f, s * 0.70f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun GearSliders(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            drawLine(tint, Offset(s * 0.14f, s * 0.32f), Offset(s * 0.86f, s * 0.32f), sw, StrokeCap.Round)
            drawLine(tint, Offset(s * 0.14f, s * 0.68f), Offset(s * 0.86f, s * 0.68f), sw, StrokeCap.Round)
            drawCircle(tint, radius = s * 0.10f, center = Offset(s * 0.36f, s * 0.32f))
            drawCircle(tint, radius = s * 0.10f, center = Offset(s * 0.64f, s * 0.68f))
        }
    }

    @Composable
    fun FilterLines(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            drawLine(tint, Offset(s * 0.14f, s * 0.26f), Offset(s * 0.86f, s * 0.26f), sw, StrokeCap.Round)
            drawLine(tint, Offset(s * 0.26f, s * 0.50f), Offset(s * 0.74f, s * 0.50f), sw, StrokeCap.Round)
            drawLine(tint, Offset(s * 0.38f, s * 0.74f), Offset(s * 0.62f, s * 0.74f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun TrashBin(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            drawLine(tint, Offset(s * 0.18f, s * 0.26f), Offset(s * 0.82f, s * 0.26f), sw, StrokeCap.Round)
            drawLine(tint, Offset(s * 0.38f, s * 0.16f), Offset(s * 0.62f, s * 0.16f), sw, StrokeCap.Round)
            val body = Path().apply {
                moveTo(s * 0.26f, s * 0.26f)
                lineTo(s * 0.31f, s * 0.82f)
                lineTo(s * 0.69f, s * 0.82f)
                lineTo(s * 0.74f, s * 0.26f)
            }
            drawPath(body, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    @Composable
    fun CheckMark(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.8.dp.toPx()
            val p = Path().apply {
                moveTo(s * 0.18f, s * 0.52f)
                lineTo(s * 0.40f, s * 0.74f)
                lineTo(s * 0.82f, s * 0.28f)
            }
            drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    @Composable
    fun FontAa(tint: Color, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            val capA = Path().apply {
                moveTo(s * 0.14f, s * 0.76f)
                lineTo(s * 0.34f, s * 0.24f)
                lineTo(s * 0.54f, s * 0.76f)
            }
            drawPath(capA, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawLine(tint, Offset(s * 0.22f, s * 0.58f), Offset(s * 0.46f, s * 0.58f), sw, StrokeCap.Round)
            drawCircle(tint, radius = s * 0.13f, center = Offset(s * 0.73f, s * 0.63f), style = Stroke(sw))
            drawLine(tint, Offset(s * 0.86f, s * 0.48f), Offset(s * 0.86f, s * 0.76f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun EyeToggle(tint: Color, visible: Boolean, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            val eye = Path().apply {
                moveTo(s * 0.10f, s * 0.50f)
                quadraticTo(s * 0.50f, s * 0.16f, s * 0.90f, s * 0.50f)
                quadraticTo(s * 0.50f, s * 0.84f, s * 0.10f, s * 0.50f)
                close()
            }
            drawPath(eye, tint, style = Stroke(sw, join = StrokeJoin.Round))
            drawCircle(tint, radius = s * 0.11f, center = Offset(s * 0.50f, s * 0.50f))
            if (!visible) {
                drawLine(tint, Offset(s * 0.18f, s * 0.82f), Offset(s * 0.82f, s * 0.18f), sw, StrokeCap.Round)
            }
        }
    }

    @Composable
    fun RefreshArrow(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.width
            val sw = 1.45.dp.toPx()
            drawArc(
                tint,
                startAngle = -35f,
                sweepAngle = 290f,
                useCenter = false,
                topLeft = Offset(s * 0.18f, s * 0.18f),
                size = Size(s * 0.64f, s * 0.64f),
                style = Stroke(sw, cap = StrokeCap.Round)
            )
            val head = Path().apply {
                moveTo(s * 0.66f, s * 0.18f)
                lineTo(s * 0.82f, s * 0.30f)
                lineTo(s * 0.64f, s * 0.38f)
            }
            drawPath(head, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    /** Minimal incognito ghost silhouette for private browsing sessions. */
    @Composable
    fun GhostIncognito(tint: Color, size: Dp = 22.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val ghost = Path().apply {
                moveTo(w * 0.12f, h * 0.92f)
                lineTo(w * 0.12f, h * 0.44f)
                cubicTo(w * 0.12f, h * 0.04f, w * 0.88f, h * 0.04f, w * 0.88f, h * 0.44f)
                lineTo(w * 0.88f, h * 0.92f)
                for (i in 3 downTo 0) {
                    val base = 0.12f + i * 0.19f
                    lineTo(w * (base + 0.095f), h * 0.81f)
                    lineTo(w * base, h * 0.92f)
                }
            }
            drawPath(ghost, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawLine(tint, Offset(w * 0.36f, h * 0.46f), Offset(w * 0.36f, h * 0.50f), sw * 1.15f, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.64f, h * 0.46f), Offset(w * 0.64f, h * 0.50f), sw * 1.15f, StrokeCap.Round)
        }
    }

    /** Minimal thin-stroke person icon matching the Settings account card subtitle. */
    @Composable
    fun PersonMini(tint: Color, size: Dp = 15.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.3.dp.toPx()
            drawCircle(tint, radius = w * 0.20f, center = Offset(w * 0.50f, h * 0.32f), style = Stroke(sw))
            val shoulders = Path().apply {
                moveTo(w * 0.16f, h * 0.86f)
                cubicTo(w * 0.16f, h * 0.58f, w * 0.84f, h * 0.58f, w * 0.84f, h * 0.86f)
            }
            drawPath(shoulders, tint, style = Stroke(sw, cap = StrokeCap.Round))
        }
    }

    /** Minimal thin-stroke security shield icon for Privacy & Security settings. */
    @Composable
    fun ShieldLock(tint: Color, size: Dp = 20.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val shield = Path().apply {
                moveTo(w * 0.50f, h * 0.12f)
                lineTo(w * 0.82f, h * 0.25f)
                lineTo(w * 0.82f, h * 0.50f)
                cubicTo(w * 0.82f, h * 0.72f, w * 0.66f, h * 0.84f, w * 0.50f, h * 0.90f)
                cubicTo(w * 0.34f, h * 0.84f, w * 0.18f, h * 0.72f, w * 0.18f, h * 0.50f)
                lineTo(w * 0.18f, h * 0.25f)
                close()
            }
            drawPath(shield, tint, style = Stroke(sw, join = StrokeJoin.Round))
            drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.50f, h * 0.46f), style = Stroke(sw))
            drawLine(tint, Offset(w * 0.50f, h * 0.54f), Offset(w * 0.50f, h * 0.66f), sw, StrokeCap.Round)
        }
    }

    /** Star icon for favorites. */
    @Composable
    fun StarFavorite(tint: Color, filled: Boolean = false, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val cx = w * 0.5f
            val cy = h * 0.52f
            val outer = w * 0.39f
            val inner = w * 0.17f
            val path = Path()
            for (i in 0 until 10) {
                val r = if (i % 2 == 0) outer else inner
                val angle = -PI / 2.0 + i * PI / 5.0
                val x = cx + (r * cos(angle)).toFloat()
                val y = cy + (r * sin(angle)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            if (filled) {
                drawPath(path, tint)
            } else {
                drawPath(path, tint, style = Stroke(1.45.dp.toPx(), join = StrokeJoin.Round))
            }
        }
    }

    /** Bookmark ribbon icon. */
    @Composable
    fun BookmarkRibbon(tint: Color, filled: Boolean = false, size: Dp = 19.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val path = Path().apply {
                moveTo(w * 0.24f, h * 0.14f)
                lineTo(w * 0.76f, h * 0.14f)
                lineTo(w * 0.76f, h * 0.86f)
                lineTo(w * 0.50f, h * 0.66f)
                lineTo(w * 0.24f, h * 0.86f)
                close()
            }
            if (filled) {
                drawPath(path, tint)
            } else {
                drawPath(path, tint, style = Stroke(1.45.dp.toPx(), join = StrokeJoin.Round))
            }
        }
    }

    /** Minimal export / share-out arrow icon. */
    @Composable
    fun ShareExport(tint: Color, size: Dp = 18.dp) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            drawLine(tint, Offset(w * 0.50f, h * 0.64f), Offset(w * 0.50f, h * 0.16f), sw, StrokeCap.Round)
            val arrow = Path().apply {
                moveTo(w * 0.30f, h * 0.34f)
                lineTo(w * 0.50f, h * 0.14f)
                lineTo(w * 0.70f, h * 0.34f)
            }
            drawPath(arrow, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            val tray = Path().apply {
                moveTo(w * 0.20f, h * 0.56f)
                lineTo(w * 0.20f, h * 0.82f)
                lineTo(w * 0.80f, h * 0.82f)
                lineTo(w * 0.80f, h * 0.56f)
            }
            drawPath(tray, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
