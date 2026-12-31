package app.freeferry.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.freeferry.core.FerryState
import app.freeferry.core.Speed
import app.freeferry.res.Res
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 整个控件宽 588 单位，球半径 235。玻璃是预先画好的图层，水面在这里实时画。 */
private const val UNIT = 588f
private const val WALL = 235f
private const val BACK = 392f
private const val FRONT = 244f

private class Glass(val back: ImageBitmap, val deep: ImageBitmap?, val front: ImageBitmap)

private suspend fun load(mood: Mood, side: Float): Glass = withContext(Dispatchers.Default) {
    suspend fun image(layer: String, half: Float) = decode(Res.readBytes("files/orb/${mood.name.lowercase()}_$layer.webp"), (side * half * 2 / UNIT).roundToInt())
    // 没连上时球里没有水，也就没有折光那层
    Glass(image("back", BACK), if (mood == Mood.Off) null else image("deep", FRONT), image("front", FRONT))
}

/** 水面高低看网速：没流量也过半，10 MB/s 往上接近满。 */
internal fun levelOf(state: FerryState, speed: Speed): Float = when (state) {
    is FerryState.Open -> (.55f + .02f * ln(1f + speed.down / 65536f)).coerceAtMost(.7f)
    FerryState.Opening -> .33f
    is FerryState.Retrying -> .3f
    is FerryState.Broken -> .18f
    FerryState.Closed -> 0f
}

@Composable
internal fun Orb(state: FerryState, speed: Speed, shift: Shift, side: Dp, focused: Boolean = false, modifier: Modifier = Modifier) {
    val open = state is FerryState.Open
    val busy = state is FerryState.Opening || state is FerryState.Retrying
    val watched = watched()
    // 没人看的时候水面不跟着网速走，不然弹簧一直停不下来
    val level = remember { floatArrayOf(0f) }
    if (watched || !open) level[0] = levelOf(state, speed)
    val height by animateFloatAsState(level[0], if (open) spring(.62f, 22f) else tween(1100), label = "level")
    val ring by animateFloatAsState(if (focused) 1f else 0f, tween(160), label = "ring")
    val arc by animateFloatAsState(if (busy) 1f else 0f, tween(300), label = "arc")
    // 刚连上那一下：浪高一阵，一道光沿着球边走一圈
    val surge = remember { Animatable(1f) }
    val wasBusy = remember { booleanArrayOf(false) }
    LaunchedEffect(open, busy) {
        if (open && wasBusy[0]) { surge.snapTo(0f); surge.animateTo(1f, tween(1900, easing = FastOutSlowInEasing)) }
        wasBusy[0] = busy
    }
    var time by remember { mutableFloatStateOf(0f) }
    val flow = open || busy
    val moving = busy || open && watched
    val pace = remember { floatArrayOf(1f) }
    LaunchedEffect(flow, moving) {
        if (!flow) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (moving || pace[0] > .02f) {
            // 等着的时候不要帧，不然每一帧都会把整屏重画一遍
            delay(FRAME_GAP)
            withFrameNanos {
                val step = ((it - last) / 1e9f).coerceAtMost(.1f); last = it
                pace[0] += ((if (moving) 1f else 0f) - pace[0]) * (step * 4f).coerceAtMost(1f)
                time += step * pace[0]
            }
        }
    }
    val px = with(LocalDensity.current) { side.toPx() }
    val made = remember(px) { mutableStateMapOf<Mood, Glass>() }
    LaunchedEffect(shift.to, px) {
        if (shift.to !in made) made[shift.to] = load(shift.to, px)
        // 一组图层十几兆，只留用得着的
        made.keys.filter { it != shift.to && it != shift.from }.forEach(made::remove)
    }
    val shown by animateFloatAsState(if (made.isEmpty()) 0f else 1f, tween(260), label = "shown")
    val front = remember { Path() }
    val wave = remember { Path() }
    Spacer(modifier.size(side).drawBehind {
        val k = size.width / UNIT
        val next = made[shift.to]; val past = made[shift.from]
        // 新的一层还没解出来，就接着画旧的，不会闪一下空的
        val t = if (next == null) 0f else if (past == null) 1f else shift.t
        translate(center.x, center.y) {
            fun both(half: Float, pick: (Glass) -> ImageBitmap?) {
                if (t < 1f) past?.let(pick)?.let { paste(it, half * k, (1f - t) * shown) }
                next?.let(pick)?.let { paste(it, half * k, t * shown) }
            }
            both(BACK, Glass::back)
            if (height > .01f) scale(k, Offset.Zero) {
                val top = WALL - 2 * WALL * height
                val high = 1f + 1.5f * (1f - surge.value) * sin(surge.value * PI.toFloat()).coerceAtLeast(0f)
                val surf = shift.mix(Mood::surf); val water = shift.mix(Mood::water); val body = shift.mix(Mood::body); val deep = shift.mix(Mood::deep)
                water(wave, top - 2f, time * .9f + 1.7f, 1.05f, high)
                drawPath(wave, Brush.horizontalGradient(listOf(surf.copy(alpha = .4f), surf.copy(alpha = .9f), water.copy(alpha = .8f), surf.copy(alpha = .72f), water.copy(alpha = .3f)), -WALL, WALL))
                water(wave, top + 7f, -time * .7f + .4f, 1.3f, high)
                drawPath(wave, Brush.horizontalGradient(listOf(Color.White.copy(alpha = .7f), surf.copy(alpha = .9f), water.copy(alpha = .55f), Color.White.copy(alpha = .5f)), -WALL, WALL))
                water(front, top, -time * 1.15f, .92f, high)
                drawPath(front, Brush.verticalGradient(0f to surf, .1f to water, .29f to body, .53f to deep, .72f to body, .86f to water, 1f to deep, startY = top - 28f, endY = top + 415f))
                clipPath(front) { scale(1f / k, Offset.Zero) { both(FRONT, Glass::deep) } }
                bubbles(time, top, surf)
                crest(wave, top, -time * 1.15f, .92f, high, 6f)
                drawPath(wave, surf.copy(alpha = .28f))
                crest(wave, top, -time * 1.15f, .92f, high, 2.4f)
                drawPath(wave, Brush.horizontalGradient(listOf(water.copy(alpha = .5f), Color.White, surf.copy(alpha = .65f), Color.White, surf.copy(alpha = .8f)), -WALL, WALL))
            }
            both(FRONT, Glass::front)
            if (ring > 0f) drawCircle(Color.White.copy(alpha = ring), 249f * k, Offset.Zero, style = Stroke(5.5f * k))
            val box = Offset(-261f, -261f) * k; val span = Size(522f, 522f) * k; val pen = Stroke(5f * k, cap = StrokeCap.Round)
            if (arc > 0f) drawArc(shift.tint.copy(alpha = arc), time * 150f - 90f, 88f, false, box, span, style = pen)
            if (surge.value < 1f) rotate(surge.value * 360f - 90f, Offset.Zero) {
                val fade = (1f - surge.value).coerceAtMost(.5f) * 2f
                drawArc(Brush.sweepGradient(.55f to Color.Transparent, 1f to Color.White.copy(alpha = fade), center = Offset.Zero), 200f, 160f, false, box, span, style = pen)
            }
        }
    })
}

private fun DrawScope.paste(image: ImageBitmap, half: Float, alpha: Float) {
    val side = (half * 2).roundToInt()
    drawImage(image, dstOffset = IntOffset(-side / 2, -side / 2), dstSize = IntSize(side, side), alpha = alpha, filterQuality = FilterQuality.Low)
}

/** 清空，并占住一个固定的外框。会动的线条外框一直变的话，显卡每次都新开一张画布，电视盒子上能攒到两百多兆。 */
internal fun Path.hold(left: Float, top: Float, right: Float, bottom: Float) {
    rewind()
    moveTo(left, top); lineTo(left, top); close()
    moveTo(right, bottom); lineTo(right, bottom); close()
}

/** 外框上下按这么高一格取整，水位升降、起大浪的时候也只变几回。 */
private const val SHELF = 60f
private fun peak(top: Float, high: Float) = floor((top - 28f * high) / SHELF) * SHELF
private fun trough(top: Float, high: Float) = ceil((top + 28f * high) / SHELF) * SHELF

/** 水面上那道亮边，画成一条细带。用描边的话外框占不住。 */
private fun crest(path: Path, top: Float, phase: Float, turns: Float, high: Float, thick: Float) {
    path.hold(-WALL, peak(top, high), WALL, trough(top, high))
    var started = false
    for (side in floatArrayOf(-thick / 2, thick / 2)) for (n in 0..STEPS) {
        val i = if (side < 0) n else STEPS - n
        val x = -WALL + 2 * WALL * i / STEPS
        val y = top + swell(x, phase, turns) * high
        if (x * x + y * y > WALL * WALL) continue
        if (started) path.lineTo(x, y + side) else { path.moveTo(x, y + side); started = true }
    }
    if (started) path.close()
}

/** 水面只在球里这么宽，所以两头正好落在球壁上，不用再裁一次圆。 */
private fun water(path: Path, top: Float, phase: Float, turns: Float, high: Float) {
    path.hold(-WALL, peak(top, high), WALL, WALL)
    var first = 0f; var last = 0f; var started = false
    for (i in 0..STEPS) {
        val x = -WALL + 2 * WALL * i / STEPS
        val y = top + swell(x, phase, turns) * high
        if (x * x + y * y > WALL * WALL) continue
        if (started) path.lineTo(x, y) else { path.moveTo(x, y); started = true; first = angle(x, y) }
        last = angle(x, y)
    }
    if (!started) return
    // 沿着球壁从右边绕到底，再回到左边
    path.arcTo(Rect(-WALL, -WALL, WALL, WALL), last, (first - last + 360f) % 360f, false)
    path.close()
}

private const val STEPS = 56
private fun angle(x: Float, y: Float) = atan2(y, x) * 180f / PI.toFloat()

private fun swell(x: Float, phase: Float, turns: Float): Float {
    val a = PI.toFloat() * (x / WALL + 1f) * turns
    return 19f * sin(a + phase) + 7f * sin(a * 2.1f - phase * 1.3f)
}

/** 贴着球壁往上冒，绕开中间的字。每颗的位置、大小、快慢写死，看着自然就行。 */
private fun DrawScope.bubbles(time: Float, top: Float, color: Color) {
    for ((i, b) in BUBBLES.withIndex()) {
        val rise = (time * b[2] + b[3]) % 1f
        val y = 170f + (top + 26f - 170f) * rise
        val x = b[0] + 5f * sin(time * 1.4f + i)
        if (x * x + y * y > 215f * 215f) continue
        val seen = (rise * 6f).coerceAtMost(1f) * ((1f - rise) * 5f).coerceAtMost(1f)
        drawCircle(color.copy(alpha = .16f * seen), b[1], Offset(x, y))
        drawCircle(Color.White.copy(alpha = .5f * seen), b[1], Offset(x, y), style = Stroke(1f))
    }
}

private val BUBBLES = arrayOf(
    floatArrayOf(-178f, 3.4f, .1f, .1f), floatArrayOf(-160f, 2f, .14f, .55f), floatArrayOf(-190f, 4.4f, .075f, .72f), floatArrayOf(-138f, 1.6f, .17f, .3f),
    floatArrayOf(148f, 3.6f, .09f, .4f), floatArrayOf(166f, 2.4f, .13f, .85f), floatArrayOf(190f, 4.2f, .08f, .05f), floatArrayOf(134f, 1.6f, .18f, .62f),
)
