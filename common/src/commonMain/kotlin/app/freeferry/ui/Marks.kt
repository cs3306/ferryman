package app.freeferry.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import app.freeferry.core.Delay

/** 图标都是 24 × 24。data 描边，solid 填色。 */
enum class Glyph(data: String, solid: String? = null) {
    Power("M12 2v9m-5.2-6a9.1 9.1 0 1 0 10.4 0"),
    Globe("M2.4 12a9.6 9.6 0 1 0 19.2 0a9.6 9.6 0 1 0 -19.2 0zM7.75 12a4.25 9.6 0 1 0 8.5 0a4.25 9.6 0 1 0 -8.5 0zM2.55 12h18.9"),
    Grid(listOf(2.6f, 14f).flatMap { x -> listOf(2.6f, 14f).map { y -> "M${x + 2.2f} ${y}h3a2.2 2.2 0 0 1 2.2 2.2v3a2.2 2.2 0 0 1 -2.2 2.2h-3a2.2 2.2 0 0 1 -2.2 -2.2v-3a2.2 2.2 0 0 1 2.2 -2.2z" } }.joinToString("")),
    Gear("M9.3 3.2Q9.5 2 10.6 2h2.8q1.1 0 1.3 1.2l.35 1.5 1.6.94 1.51-.49q1.1-.36 1.64.6l1.35 2.42q.55.98-.29 1.76l-1.17 1.08v2l1.17 1.08q.84.78.29 1.76l-1.35 2.42q-.54.96-1.64.6l-1.51-.49-1.6.94-.35 1.5Q14.5 22 13.4 22h-2.8q-1.1 0-1.3-1.2l-.35-1.5-1.6-.94-1.51.49q-1.1.36-1.64-.6l-1.35-2.42q-.55-.98.29-1.76l1.17-1.08v-2L3.14 9.93q-.84-.78-.29-1.76l1.35-2.42q.54-.96 1.64-.6l1.51.49 1.6-.94ZM8.8 12a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0z"),
    Down("M12 3v17m-7-7 7 7 7-7"),
    Up("M12 21V4m-7 7 7-7 7 7"),
    Data("M5 20v-5m7 5V4m7 16V9"),
    Check("m5.4 12.4 4.4 4.4L19 7.3"),
    Search("M3.1 10.5a7.4 7.4 0 1 0 14.8 0a7.4 7.4 0 1 0 -14.8 0zM16 16l5.2 5.2"),
    Next("m9 5 7 7-7 7"),
    Back("m15 4.5-7.5 7.5L15 19.5"),
    Update("M3 10a9.16 9.16 0 0 1 16.7-3L21 9M21 4v5h-5M21 14a9.16 9.16 0 0 1-16.7 3L3 15m0 5v-5h5"),
    Ping("M1.5 12.5h4.3l3.3-9 5.4 17 3.15-8h4.85"),
    Sort("M7 4v16m-4-4 4 4 4-4M17 20V4m-4 4 4-4 4 4"),
    Gauge("M4 19.5a10 10 0 1 1 16 0zM12 15l5.3-7.3M5 14h1.4M7 9l1 1m4-4v1.4M19 14h-1.4M10.75 15a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0z"),
    Info("M2.55 12a9.45 9.45 0 1 0 18.9 0a9.45 9.45 0 1 0 -18.9 0zM11 11.1h1.2V17M11 17h2.4M12 7v.22"),
    Plus("M12 4v16M4 12h16"),
    Close("m6.7 6.7 10.6 10.6m0-10.6L6.7 17.3"),
    Link("m9.6 14.4 4.8-4.8m-3.7-1.6 3.5-3.6a4 4 0 0 1 5.7 5.7l-3.6 3.5m-2.9 2.6-3.6 3.5A4 4 0 1 1 4.2 14l3.5-3.5"),
    Paste("M9.7 2.3h4.6a1.8 1.8 0 0 1 1.8 1.8v.8a1.8 1.8 0 0 1 -1.8 1.8h-4.6a1.8 1.8 0 0 1 -1.8 -1.8v-.8a1.8 1.8 0 0 1 1.8 -1.8zM7.7 4.4H6a2.3 2.3 0 0 0-2.3 2.3v12.6A2.3 2.3 0 0 0 6 21.6h12a2.3 2.3 0 0 0 2.3-2.3V6.7A2.3 2.3 0 0 0 18 4.4h-1.7M8 11h8m-8 4h5.5"),
    Scan(
        "M3 8V5.5A2.5 2.5 0 0 1 5.5 3H8m8 0h2.5A2.5 2.5 0 0 1 21 5.5V8M3 16v2.5A2.5 2.5 0 0 0 5.5 21H8m8 0h2.5a2.5 2.5 0 0 0 2.5-2.5V16",
        "M6.4 6.4H11V11H6.4zm6.6 0h4.6V11H13zM6.4 13H11v4.6H6.4zm6.6 0h2.1v2.1H13zm2.5 2.5h2.1v2.1h-2.1zM13 16h1.6v1.6H13zm3-3h1.6v1.6H16z",
    ),
    Picture("M5.5 3.5h13a2.5 2.5 0 0 1 2.5 2.5v12a2.5 2.5 0 0 1 -2.5 2.5h-13a2.5 2.5 0 0 1 -2.5 -2.5v-12a2.5 2.5 0 0 1 2.5 -2.5zM3.4 17.4l4.8-5.2 3.9 4.2 3-2.8 5.5 5M14 8.6a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0z"),
    Folder("M2.2 7.1V6c0-1.2.9-2 2.2-2h4c1.1 0 1.5.3 2.3 1.3l1.1 1.4h7.6c1.6 0 2.4.9 2.4 2.3v8.8c0 1.5-.9 2.3-2.4 2.3H4.6c-1.5 0-2.4-.8-2.4-2.3V7.1ZM2.8 10h18.4"),
    Spark("M18.5 2v6m-3-3h6", "M10 3.8C11.3 10.5 11.4 11 18 12.8 11.6 14.2 11.3 15 10 21.6 8.5 15 8 14.3 2 12.8 8 11.3 8.5 10.7 10 3.8Z"),
    Remote("M10.3 1.5h3.4a4.1 4.1 0 0 1 4.1 4.1v12.8a4.1 4.1 0 0 1 -4.1 4.1h-3.4a4.1 4.1 0 0 1 -4.1 -4.1v-12.8a4.1 4.1 0 0 1 4.1 -4.1zM9 8.1a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM10 14.3h.2m3.6 0h.2M10 17.4h.2m3.6 0h.2"),
    Shield("M12 2.3C9.8 4 6.7 5 3.7 5.4v5.4c0 5 3.5 8.8 8.3 11 4.8-2.2 8.3-6 8.3-11V5.4C17.3 5 14.2 4 12 2.3ZM8.5 11.8l2.4 2.5 4.9-5.2"),
    Pen("M4 20l1-4.6L16.2 4.2a2 2 0 0 1 2.8 0l.8.8a2 2 0 0 1 0 2.8L8.6 19 4 20zM14 6.4 17.6 10"),
    Trash("M4 6.2h16M9.2 6V4.4a1.6 1.6 0 0 1 1.6-1.6h2.4a1.6 1.6 0 0 1 1.6 1.6V6M6 6.4l.9 12.7a2.2 2.2 0 0 0 2.2 2h5.8a2.2 2.2 0 0 0 2.2-2L18 6.4M10 10.4v6.4m4-6.4v6.4"),
    Side("M5.1 4h13.8A3.1 3.1 0 0 1 22 7.1v9.8a3.1 3.1 0 0 1 -3.1 3.1H5.1A3.1 3.1 0 0 1 2 16.9V7.1A3.1 3.1 0 0 1 5.1 4zM9 4.4v15.2M5.2 8h.7m-.7 3h.7"),
    Layers("M12 2.8 2.6 7.9 12 13l9.4-5.1zM3.4 12.3 12 17l8.6-4.7M3.4 16.5 12 21.2l8.6-4.7"),
    Terminal("M5.3 4h13.4A3.3 3.3 0 0 1 22 7.3v9.4a3.3 3.3 0 0 1 -3.3 3.3H5.3A3.3 3.3 0 0 1 2 16.7V7.3A3.3 3.3 0 0 1 5.3 4zM6.4 8.8 9.8 12l-3.4 3.2m6 .2h4.6"),
    Split("M2.5 12H8c5 0 4.5-6.2 9.5-6.2h3.7m-3.2-3.2 3.2 3.2-3.2 3.2M8 12c5 0 4.5 6.2 9.5 6.2h3.7m-3.2-3.2 3.2 3.2-3.2 3.2"),
    Star("", "M12 .7 14.64 8.36 22.75 8.51 16.28 13.39 18.64 21.14 12 16.5 5.36 21.14 7.72 13.39 1.25 8.51 9.36 8.36Z");

    internal val line = PathParser().parsePathString(data).toPath()
    internal val fill = solid?.let { PathParser().parsePathString(it).toPath() }
}

@Composable
fun Icon(glyph: Glyph, size: Dp, color: Color, modifier: Modifier = Modifier, bold: Float = 1.85f) = Canvas(modifier.size(size)) { glyph(glyph, color, bold) }

internal fun DrawScope.glyph(glyph: Glyph, color: Color, bold: Float) = scale(size.width / 24f, Offset.Zero) {
    glyph.fill?.let { drawPath(it, color) }
    drawPath(glyph.line, color, style = Stroke(bold, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun Tick(size: Dp, fill: Color, mark: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(size)) {
    drawCircle(fill)
    val inset = this.size.width * .11f
    translate(inset, inset) { scale(this@Canvas.size.width * .78f / 24f, Offset.Zero) { drawPath(Glyph.Check.line, mark, style = Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) } }
}

@Composable
fun Ring(size: Dp, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(size)) {
    val w = this.size.width / 16f
    drawCircle(color, this.size.width / 2 - w / 2, style = Stroke(w))
}

/** 亮几格信号。 */
internal fun strength(delay: Delay?) = if (delay !is Delay.Ms) 0 else when { delay.value < 70 -> 4; delay.value < 140 -> 3; delay.value < 200 -> 2; else -> 1 }

@Composable
fun Bars(on: Int, lit: Color, dim: Color, bar: Dp, modifier: Modifier = Modifier) = Canvas(modifier.size(bar * 8.7f, bar * 6.6f)) {
    val w = bar.toPx() * 1.42f
    for ((i, tall) in floatArrayOf(.34f, .55f, .78f, 1f).withIndex()) {
        val h = size.height * tall
        drawRoundRect(if (i < on) lit else dim, Offset(i * bar.toPx() * 2.42f, size.height - h), Size(w, h), CornerRadius(w / 2))
    }
}

@Composable
fun Switch(on: Boolean, width: Dp, height: Dp = width * .6f, modifier: Modifier = Modifier) {
    val t by animateFloatAsState(if (on) 1f else 0f, label = "switch")
    Canvas(modifier.size(width, height)) {
        drawRoundRect(lerp(Color(0xFF66797A), Color(0xFF2FC28F), t), cornerRadius = CornerRadius(size.height / 2))
        drawCircle(Color.White, size.height / 2 - size.height * .1f, Offset(size.height / 2 + (size.width - size.height) * t, size.height / 2))
    }
}

/** 状态灯。 */
@Composable
fun Light(color: Color, size: Dp, modifier: Modifier = Modifier) = Canvas(modifier.size(size * 1.86f)) {
    drawCircle(color.copy(alpha = .13f)); drawCircle(color, size.toPx() / 2)
}

