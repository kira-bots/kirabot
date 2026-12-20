package dev.kira.ui.designsystem.components

import androidx.compose.foundation.Image
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.kira_character
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.PathParser
import io.github.apdelrahman1911.kira.sf.symbols.SFSymbol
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
enum class KiraIconKind(internal val iosSymbol: String, internal val outline: String? = null) {
    CHAT(SFSymbol.bubbleLeftAndBubbleRight),
    SEARCH(SFSymbol.magnifyingglass),
    MEMORY(SFSymbol.bookmark),
    MACHINES(SFSymbol.desktopcomputer),
    VOICE(SFSymbol.waveform),
    INBOX(SFSymbol.tray),
    SETTINGS(SFSymbol.gearshape),
    MCP(SFSymbol.link),
    PLUS(SFSymbol.plus),
    ARROW_UP(SFSymbol.arrowUp),
    STOP(SFSymbol.stopFill),
    ATTACH(SFSymbol.paperclip),
    MIC("mic"),
    SPARKLES(SFSymbol.sparkles),
    SHIELD(SFSymbol.shield),
    SUN(SFSymbol.sunMax),
    MOON(SFSymbol.moon),
    GLOBE(SFSymbol.globe),
    CLOCK(SFSymbol.clock),
    CHECK(SFSymbol.checkmark),
    CHEVRON_RIGHT(SFSymbol.chevronForward),
    TERMINAL(SFSymbol.chevronLeftForwardslashChevronRight),
    TRANSLATE(SFSymbol.characterBubble),
    LAYERS(SFSymbol.square3Layers3d),
    LOCK(SFSymbol.lock),
    BACK(SFSymbol.chevronBackward),
    CLOSE(SFSymbol.xmark),
    MUTE("mic.slash"),
    MORE(SFSymbol.ellipsis),
    PANEL_RIGHT(SFSymbol.sidebarTrailing),
    EDIT(SFSymbol.pencil, "M4 20 L5 15 L16 4 Q17 3 18 4 L20 6 Q21 7 20 8 L9 19 Z M14 6 L18 10"),
    DELETE(SFSymbol.trash, "M3 7 H21 M9 7 V4 H15 V7 M6 7 L7 20 H17 L18 7 M10 10 V17 M14 10 V17"),
    COPY("doc.on.doc", "M8 8 H20 V21 H8 Z M15 5 V3 H4 V16 H5"),
    REFRESH(SFSymbol.arrowClockwise, "M20 4 V10 H14 M20 10 A8 8 0 1 0 20 15"),
    HISTORY("clock.arrow.circlepath", "M3 4 V9 H8 M3.5 9 A8.5 8.5 0 1 1 3.5 15 M12 7 V12 L15 14"),
    ARCHIVE(SFSymbol.archivebox, "M3 4 H21 V9 H3 Z M5 9 V20 H19 V9 M9 13 H15"),
    RESTORE(SFSymbol.arrowUturnBackward, "M9 4 L4 9 L9 14 M5 9 H14 A6 6 0 0 1 14 21"),
    PIN(SFSymbol.pin, "M8 4 H16 L15 6 V10 L18 13 V15 H6 V13 L9 10 V6 Z M12 15 V21"),
    UNPIN(SFSymbol.pinSlash, "M9 4 H16 L15 6 V10 L18 13 M17 15 H6 V13 L9 10 M12 15 V21 M3 3 L21 21"),
    DOWNLOAD(SFSymbol.squareAndArrowDown, "M12 3 V14 M7 10 L12 15 L17 10 M4 14 V20 H20 V14"),
    SHARE(SFSymbol.squareAndArrowUp, "M12 15 V3 M7 8 L12 3 L17 8 M7 10 H4 V21 H20 V10 H17"),
    PLAY(SFSymbol.playFill, "M6 3 L21 12 L6 21 Z"),
    MENU("line.3.horizontal", "M4 6 H20 M4 12 H20 M4 18 H20"),
    ARROW_DOWN("arrow.down", "M12 4 V20 M6 14 L12 20 L18 14"),
    CHEVRON_DOWN("chevron.down", "M6 9 L12 15 L18 9"),
    CHEVRON_UP("chevron.up", "M6 15 L12 9 L18 15"),
    EYE("eye", "M2 12 C5 6 19 6 22 12 C19 18 5 18 2 12 Z M12 9 A3 3 0 1 0 12 15 A3 3 0 1 0 12 9"),
    VOLUME("speaker.wave.2", "M11 5 L6 9 H3 V15 H6 L11 19 Z M15.5 8.5 A5 5 0 0 1 15.5 15.5 M18.5 5.5 A9 9 0 0 1 18.5 18.5"),
    CAMERA("camera", "M4 8 H7 L9 5 H15 L17 8 H20 Q21 8 21 9 V18 Q21 19 20 19 H4 Q3 19 3 18 V9 Q3 8 4 8 Z M12 10 A3.5 3.5 0 1 0 12 17 A3.5 3.5 0 1 0 12 10"),
    PHOTO("photo.on.rectangle.angled", "M4 5 H20 Q21 5 21 6 V18 Q21 19 20 19 H4 Q3 19 3 18 V6 Q3 5 4 5 Z M4 16 L9 11 L13 15 L16 12 L20 16 M8.5 8.5 A1.2 1.2 0 1 0 8.5 10.9 A1.2 1.2 0 1 0 8.5 8.5"),
    DOCUMENT("doc", "M6 3 H14 L19 8 V20 Q19 21 18 21 H6 Q5 21 5 20 V4 Q5 3 6 3 Z M14 3 V8 H19 M8 13 H16 M8 17 H13"),
    THREADS("list.bullet.indent", "M4 6 H20 M9 12 H20 M9 18 H20 M4 11 L6.5 13 L4 15"),
    HOME(SFSymbol.house, "M3 10.5 L12 3 L21 10.5 M5.5 8.5 V20 H10 V14.5 H14 V20 H18.5 V8.5"),
}

/** The same listening character used on the system launcher. The surrounding heading names Kira. */
@Composable
fun KiraLogoMark(size: Dp = 26.dp, modifier: Modifier = Modifier) {
    Image(painterResource(Res.drawable.kira_character), contentDescription = null, modifier = modifier.size(size))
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
    val outline = remember(kind) { kind.outline?.let { PathParser().parsePathString(it).toPath() } }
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
                val dividerX = w * if (isRtl) 0.38f else 0.62f
                drawLine(tint, Offset(dividerX, h * 0.20f), Offset(dividerX, h * 0.80f), stroke.width, StrokeCap.Round)
            }
            KiraIconKind.EDIT, KiraIconKind.DELETE, KiraIconKind.COPY, KiraIconKind.REFRESH,
            KiraIconKind.HISTORY, KiraIconKind.ARCHIVE, KiraIconKind.RESTORE, KiraIconKind.PIN,
            KiraIconKind.UNPIN, KiraIconKind.DOWNLOAD, KiraIconKind.SHARE, KiraIconKind.PLAY,
            KiraIconKind.MENU, KiraIconKind.ARROW_DOWN, KiraIconKind.CHEVRON_DOWN, KiraIconKind.CHEVRON_UP,
            KiraIconKind.EYE, KiraIconKind.VOLUME, KiraIconKind.CAMERA, KiraIconKind.PHOTO,
            KiraIconKind.DOCUMENT, KiraIconKind.THREADS, KiraIconKind.HOME -> {
                withTransform({
                    if (isRtl && (kind == KiraIconKind.RESTORE || kind == KiraIconKind.THREADS)) {
                        scale(-1f, 1f, Offset(w / 2f, h / 2f))
                    }
                    scale(w / 24f, h / 24f, Offset.Zero)
                }) {
                    drawPath(requireNotNull(outline), tint, style = if (kind == KiraIconKind.PLAY) androidx.compose.ui.graphics.drawscope.Fill else Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}
