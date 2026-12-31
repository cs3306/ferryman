package app.freeferry.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import app.freeferry.core.Ferry
import app.freeferry.core.FerryState
import app.freeferry.core.Speed
import kotlin.math.max
import kotlinx.coroutines.delay

private const val HISTORY = 60
private val NONE = Speed(0, 0)
val Upward = Color(0xFFACBFFF)

/** 最近一分钟的网速。放在最外层，切到别的页再回来，曲线还在。 */
class Traffic {
    val history = mutableStateListOf<Speed>()
    var now by mutableStateOf(NONE)
        private set

    internal fun add(speed: Speed) {
        now = speed
        if (history.size == HISTORY) history.removeAt(0)
        history.add(speed)
    }
}

@Composable
fun rememberTraffic(ferry: Ferry, state: FerryState): Traffic {
    val traffic = remember { Traffic() }
    val open = state is FerryState.Open
    LaunchedEffect(open) {
        if (open) ferry.speed.collect(traffic::add)
        // 断了以后曲线接着往左走，走完就停
        while (traffic.history.any { it != NONE }) { traffic.add(NONE); delay(1_000) }
        traffic.history.clear()
    }
    return traffic
}

/** 主数字从 0 数到位，之后跟着变。 */
@Composable
internal fun counted(target: Float, ms: Int = 900): Float {
    val now = remember { Animatable(0f) }
    val watched = watched()
    LaunchedEffect(target) { if (!watched) now.snapTo(target) else now.animateTo(target, tween(ms, easing = CubicBezierEasing(.16f, 1f, .3f, 1f))) }
    return now.value
}

@Composable
internal fun minutesSince(ms: Long): Long {
    var now by remember { mutableLongStateOf(nowMs()) }
    LaunchedEffect(ms) { while (true) { now = nowMs(); delay(15_000) } }
    return ((now - ms) / 60_000).coerceAtLeast(0)
}

/** 下载填色，上传细线，末端两个点是现在。inset＝两头留多少，线和点都不出这个范围。 */
@Composable
fun SpeedChart(history: List<Speed>, live: Boolean, tint: Color, inset: Dp, thick: Dp, modifier: Modifier = Modifier) {
    val line = remember { Path() }
    val fill = remember { Path() }
    Canvas(modifier) {
        val w = thick.toPx(); val dot = w * 1.55f
        val left = inset.toPx(); val right = size.width - left - if (live) dot * 1.6f else 0f
        val base = size.height - 1f; val tall = base - dot * 2
        for (y in listOf(base, base - tall / 2, base - tall)) drawLine(Color.White.copy(alpha = if (live) .09f else .054f), Offset(left, y), Offset(size.width - left, y))
        if (history.size < 2 || history.all { it == NONE }) {
            drawLine(tint.copy(alpha = .44f), Offset(left, base), Offset(size.width - left, base), w * .5f)
            return@Canvas
        }
        val peak = max(history.maxOf { max(it.down, it.up) }, 512L * 1024) * 1.08f
        val step = (right - left) / (HISTORY - 1)
        val start = right - step * (history.size - 1)
        fun draw(color: Color, width: Float, wash: Float, value: (Speed) -> Long) {
            fun y(i: Int) = base - value(history[i]) / peak * tall
            line.rewind(); line.moveTo(start, y(0))
            for (i in 1 until history.size) { val x = start + step * i; val m = x - step / 2; line.cubicTo(m, y(i - 1), m, y(i), x, y(i)) }
            fill.hold(left, base - tall, right, base); fill.addPath(line); fill.lineTo(right, base); fill.lineTo(start, base); fill.close()
            drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = wash), color.copy(alpha = 0f)), base - tall, base))
            drawPath(line, color.copy(alpha = if (live) .97f else .44f), style = Stroke(width, cap = StrokeCap.Round))
            if (!live) return
            val end = Offset(right, y(history.lastIndex))
            if (wash > .1f) drawLine(color.copy(alpha = .38f), end, Offset(right, base), w / 2, pathEffect = PathEffect.dashPathEffect(floatArrayOf(w * 1.4f, w * 1.9f)))
            val r = dot * width / w
            drawCircle(color.copy(alpha = .16f), r * 2, end)
            drawCircle(White, r * 1.2f, end)
            drawCircle(color, r * .82f, end)
        }
        draw(if (live) Upward else tint, w * .72f, .09f) { it.up }
        draw(tint, w, .32f) { it.down }
    }
}
