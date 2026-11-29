package dev.kira.ui.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira

/** Crisp pure-Compose vector icons for every Kira R1 destination and action (zero external icon-font deps). */
enum class KiraIconKind {
    CHAT,
    SEARCH,
    MEMORY,
    MACHINES,
    VOICE,
    INBOX,
    SETTINGS,
    MCP,
    PLUS,
    ARROW_UP,
    STOP,
    ATTACH,
    MIC,
    SPARKLES,
    SHIELD,
    SUN,
    MOON,
    GLOBE,
    CLOCK,
    CHECK,
    CHEVRON_RIGHT,
    TERMINAL,
    TRANSLATE,
    LAYERS,
    LOCK,
    BACK,
    CLOSE,
    MUTE,
    MORE,
    PANEL_RIGHT,
}

/** Minimal geometric Kira brand mark: clean cobalt tile with crisp white 4-point spark. */
@Composable
fun KiraLogoMark(
    size: Dp = 26.dp,
    modifier: Modifier = Modifier,
) {
    val bg = Kira.colors.navPill
    val fg = Kira.colors.onNavPill
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.30f))
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.60f)) {
            val w = this.size.width
            val h = this.size.height
            val cx = w / 2f
            val cy = h / 2f
            val star = Path().apply {
                moveTo(cx, h * 0.06f)
                quadraticTo(cx + w * 0.08f, cy - h * 0.08f, w * 0.94f, cy)
                quadraticTo(cx + w * 0.08f, cy + h * 0.08f, cx, h * 0.94f)
                quadraticTo(cx - w * 0.08f, cy + h * 0.08f, w * 0.06f, cy)
                quadraticTo(cx - w * 0.08f, cy - h * 0.08f, cx, h * 0.06f)
                close()
            }
            drawPath(star, color = fg)
        }
    }
}

/** Razor-sharp 1.6dp-stroke geometric icon drawn in Compose Canvas for identical rendering on all 5 platforms. */
@Composable
fun KiraVectorIcon(
    kind: KiraIconKind,
    tint: Color = Kira.colors.onSurface,
    size: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            KiraIconKind.CHAT -> {
                val p = Path().apply {
                    moveTo(w * 0.16f, h * 0.22f)
                    lineTo(w * 0.84f, h * 0.22f)
                    quadraticTo(w * 0.90f, h * 0.22f, w * 0.90f, h * 0.30f)
                    lineTo(w * 0.90f, h * 0.66f)
                    quadraticTo(w * 0.90f, h * 0.74f, w * 0.82f, h * 0.74f)
                    lineTo(w * 0.42f, h * 0.74f)
                    lineTo(w * 0.22f, h * 0.88f)
                    lineTo(w * 0.22f, h * 0.74f)
                    lineTo(w * 0.18f, h * 0.74f)
                    quadraticTo(w * 0.10f, h * 0.74f, w * 0.10f, h * 0.66f)
                    lineTo(w * 0.10f, h * 0.30f)
                    quadraticTo(w * 0.10f, h * 0.22f, w * 0.16f, h * 0.22f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            KiraIconKind.SEARCH -> {
                drawCircle(color = tint, radius = w * 0.30f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(color = tint, start = Offset(w * 0.66f, h * 0.66f), end = Offset(w * 0.88f, h * 0.88f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KiraIconKind.MEMORY -> {
                // Neural diamond + 3 nodes
                drawCircle(color = tint, radius = w * 0.10f, center = Offset(w * 0.50f, h * 0.20f), style = stroke)
                drawCircle(color = tint, radius = w * 0.10f, center = Offset(w * 0.22f, h * 0.72f), style = stroke)
                drawCircle(color = tint, radius = w * 0.10f, center = Offset(w * 0.78f, h * 0.72f), style = stroke)
                drawLine(tint, Offset(w * 0.44f, h * 0.28f), Offset(w * 0.27f, h * 0.63f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.56f, h * 0.28f), Offset(w * 0.73f, h * 0.63f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.72f), Offset(w * 0.68f, h * 0.72f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.MACHINES, KiraIconKind.TERMINAL -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.16f),
                    size = Size(w * 0.80f, h * 0.68f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                val chevron = Path().apply {
                    moveTo(w * 0.26f, h * 0.38f)
                    lineTo(w * 0.40f, h * 0.50f)
                    lineTo(w * 0.26f, h * 0.62f)
                }
                drawPath(chevron, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.48f, h * 0.62f), Offset(w * 0.72f, h * 0.62f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.VOICE -> {
                val bars = listOf(0.20f to 0.24f, 0.35f to 0.52f, 0.50f to 0.74f, 0.65f to 0.44f, 0.80f to 0.26f)
                bars.forEach { (x, bh) ->
                    val top = (1f - bh) / 2f
                    drawLine(tint, Offset(w * x, h * top), Offset(w * x, h * (1f - top)), stroke.width, StrokeCap.Round)
                }
            }

            KiraIconKind.INBOX -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.18f),
                    size = Size(w * 0.76f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                val tray = Path().apply {
                    moveTo(w * 0.12f, h * 0.56f)
                    lineTo(w * 0.34f, h * 0.56f)
                    lineTo(w * 0.41f, h * 0.66f)
                    lineTo(w * 0.59f, h * 0.66f)
                    lineTo(w * 0.66f, h * 0.56f)
                    lineTo(w * 0.88f, h * 0.56f)
                }
                drawPath(tray, color = tint, style = stroke)
            }

            KiraIconKind.SETTINGS -> {
                // Horizontal sliders (modern settings icon)
                drawLine(tint, Offset(w * 0.12f, h * 0.28f), Offset(w * 0.88f, h * 0.28f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.12f, h * 0.52f), Offset(w * 0.88f, h * 0.52f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.12f, h * 0.76f), Offset(w * 0.88f, h * 0.76f), stroke.width, StrokeCap.Round)
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.36f, h * 0.28f))
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.68f, h * 0.52f))
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.42f, h * 0.76f))
            }

            KiraIconKind.MCP -> {
                drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.26f, h * 0.50f), style = stroke)
                drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.74f, h * 0.26f), style = stroke)
                drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.74f, h * 0.74f), style = stroke)
                drawLine(tint, Offset(w * 0.39f, h * 0.44f), Offset(w * 0.61f, h * 0.32f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.39f, h * 0.56f), Offset(w * 0.61f, h * 0.68f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.PLUS -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.18f), Offset(w * 0.50f, h * 0.82f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.18f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.ARROW_UP -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.82f), Offset(w * 0.50f, h * 0.20f), stroke.width, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.26f, h * 0.44f)
                    lineTo(w * 0.50f, h * 0.20f)
                    lineTo(w * 0.74f, h * 0.44f)
                }
                drawPath(head, color = tint, style = stroke)
            }

            KiraIconKind.STOP -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.26f, h * 0.26f),
                    size = Size(w * 0.48f, h * 0.48f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                )
            }

            KiraIconKind.ATTACH -> {
                val p = Path().apply {
                    moveTo(w * 0.68f, h * 0.32f)
                    lineTo(w * 0.36f, h * 0.64f)
                    quadraticTo(w * 0.24f, h * 0.76f, w * 0.36f, h * 0.86f)
                    quadraticTo(w * 0.48f, h * 0.94f, w * 0.60f, h * 0.82f)
                    lineTo(w * 0.84f, h * 0.56f)
                    quadraticTo(w * 0.96f, h * 0.42f, w * 0.82f, h * 0.26f)
                    quadraticTo(w * 0.68f, h * 0.12f, w * 0.52f, h * 0.26f)
                    lineTo(w * 0.26f, h * 0.52f)
                }
                drawPath(p, color = tint, style = stroke)
            }

            KiraIconKind.MIC -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.36f, h * 0.12f),
                    size = Size(w * 0.28f, h * 0.46f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
                    style = stroke,
                )
                val arc = Path().apply {
                    moveTo(w * 0.22f, h * 0.46f)
                    quadraticTo(w * 0.22f, h * 0.74f, w * 0.50f, h * 0.74f)
                    quadraticTo(w * 0.78f, h * 0.74f, w * 0.78f, h * 0.46f)
                }
                drawPath(arc, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.74f), Offset(w * 0.50f, h * 0.90f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.SPARKLES -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.10f)
                    quadraticTo(w * 0.54f, h * 0.46f, w * 0.90f, h * 0.50f)
                    quadraticTo(w * 0.54f, h * 0.54f, w * 0.50f, h * 0.90f)
                    quadraticTo(w * 0.46f, h * 0.54f, w * 0.10f, h * 0.50f)
                    quadraticTo(w * 0.46f, h * 0.46f, w * 0.50f, h * 0.10f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            KiraIconKind.SHIELD -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.10f)
                    lineTo(w * 0.84f, h * 0.24f)
                    lineTo(w * 0.84f, h * 0.52f)
                    quadraticTo(w * 0.84f, h * 0.78f, w * 0.50f, h * 0.90f)
                    quadraticTo(w * 0.16f, h * 0.78f, w * 0.16f, h * 0.52f)
                    lineTo(w * 0.16f, h * 0.24f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            KiraIconKind.SUN -> {
                drawCircle(tint, radius = w * 0.20f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                val rays = listOf(
                    Offset(0.50f, 0.12f) to Offset(0.50f, 0.20f),
                    Offset(0.50f, 0.80f) to Offset(0.50f, 0.88f),
                    Offset(0.12f, 0.50f) to Offset(0.20f, 0.50f),
                    Offset(0.80f, 0.50f) to Offset(0.88f, 0.50f),
                    Offset(0.22f, 0.22f) to Offset(0.28f, 0.28f),
                    Offset(0.72f, 0.72f) to Offset(0.78f, 0.78f),
                    Offset(0.78f, 0.22f) to Offset(0.72f, 0.28f),
                    Offset(0.28f, 0.72f) to Offset(0.22f, 0.78f),
                )
                rays.forEach { (s, e) ->
                    drawLine(tint, Offset(w * s.x, h * s.y), Offset(w * e.x, h * e.y), stroke.width, StrokeCap.Round)
                }
            }

            KiraIconKind.MOON -> {
                val p = Path().apply {
                    moveTo(w * 0.62f, h * 0.14f)
                    quadraticTo(w * 0.20f, h * 0.20f, w * 0.22f, h * 0.56f)
                    quadraticTo(w * 0.24f, h * 0.88f, w * 0.64f, h * 0.86f)
                    quadraticTo(w * 0.80f, h * 0.84f, w * 0.86f, h * 0.70f)
                    quadraticTo(w * 0.54f, h * 0.74f, w * 0.48f, h * 0.48f)
                    quadraticTo(w * 0.44f, h * 0.28f, w * 0.62f, h * 0.14f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }

            KiraIconKind.GLOBE -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.86f, h * 0.50f), stroke.width * 0.85f)
                drawOval(tint, topLeft = Offset(w * 0.33f, h * 0.14f), size = Size(w * 0.34f, h * 0.72f), style = stroke)
            }

            KiraIconKind.CLOCK -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.30f), Offset(w * 0.50f, h * 0.52f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.52f), Offset(w * 0.66f, h * 0.60f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.CHECK -> {
                val p = Path().apply {
                    moveTo(w * 0.20f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.74f)
                    lineTo(w * 0.82f, h * 0.28f)
                }
                drawPath(p, color = tint, style = stroke)
            }

            KiraIconKind.CHEVRON_RIGHT -> {
                val p = Path().apply {
                    moveTo(w * 0.36f, h * 0.24f)
                    lineTo(w * 0.64f, h * 0.50f)
                    lineTo(w * 0.36f, h * 0.76f)
                }
                if (isRtl) {
                    withTransform({ scale(scaleX = -1f, scaleY = 1f, pivot = Offset(w / 2f, h / 2f)) }) {
                        drawPath(p, color = tint, style = stroke)
                    }
                } else {
                    drawPath(p, color = tint, style = stroke)
                }
            }

            KiraIconKind.TRANSLATE -> {
                drawLine(tint, Offset(w * 0.16f, h * 0.34f), Offset(w * 0.84f, h * 0.34f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.20f), Offset(w * 0.84f, h * 0.34f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.48f), Offset(w * 0.84f, h * 0.34f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.84f, h * 0.68f), Offset(w * 0.16f, h * 0.68f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.54f), Offset(w * 0.16f, h * 0.68f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.82f), Offset(w * 0.16f, h * 0.68f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.LAYERS -> {
                val top = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.88f, h * 0.36f)
                    lineTo(w * 0.50f, h * 0.56f)
                    lineTo(w * 0.12f, h * 0.36f)
                    close()
                }
                drawPath(top, color = tint, style = stroke)
                val mid = Path().apply {
                    moveTo(w * 0.14f, h * 0.56f)
                    lineTo(w * 0.50f, h * 0.74f)
                    lineTo(w * 0.86f, h * 0.56f)
                }
                drawPath(mid, color = tint, style = stroke)
                val bot = Path().apply {
                    moveTo(w * 0.14f, h * 0.72f)
                    lineTo(w * 0.50f, h * 0.90f)
                    lineTo(w * 0.86f, h * 0.72f)
                }
                drawPath(bot, color = tint, style = stroke)
            }

            KiraIconKind.LOCK -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.20f, h * 0.44f),
                    size = Size(w * 0.60f, h * 0.44f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke,
                )
                val shackle = Path().apply {
                    moveTo(w * 0.32f, h * 0.44f)
                    lineTo(w * 0.32f, h * 0.30f)
                    quadraticTo(w * 0.32f, h * 0.14f, w * 0.50f, h * 0.14f)
                    quadraticTo(w * 0.68f, h * 0.14f, w * 0.68f, h * 0.30f)
                    lineTo(w * 0.68f, h * 0.44f)
                }
                drawPath(shackle, color = tint, style = stroke)
            }

            KiraIconKind.BACK -> {
                val p = Path().apply {
                    moveTo(w * 0.62f, h * 0.22f)
                    lineTo(w * 0.34f, h * 0.50f)
                    lineTo(w * 0.62f, h * 0.78f)
                }
                if (isRtl) {
                    withTransform({ scale(scaleX = -1f, scaleY = 1f, pivot = Offset(w / 2f, h / 2f)) }) {
                        drawPath(p, color = tint, style = stroke)
                    }
                } else {
                    drawPath(p, color = tint, style = stroke)
                }
            }

            KiraIconKind.CLOSE -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.MUTE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.36f, h * 0.14f),
                    size = Size(w * 0.28f, h * 0.44f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.18f, h * 0.18f), Offset(w * 0.82f, h * 0.82f), stroke.width, StrokeCap.Round)
            }

            KiraIconKind.MORE -> {
                val r = w * 0.075f
                drawCircle(tint, radius = r, center = Offset(w * 0.22f, h * 0.50f))
                drawCircle(tint, radius = r, center = Offset(w * 0.50f, h * 0.50f))
                drawCircle(tint, radius = r, center = Offset(w * 0.78f, h * 0.50f))
            }

            KiraIconKind.PANEL_RIGHT -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.18f),
                    size = Size(w * 0.72f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.62f, h * 0.20f), Offset(w * 0.62f, h * 0.80f), stroke.width, StrokeCap.Round)
            }
        }
    }
}
