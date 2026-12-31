package app.freeferry.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.freeferry.core.FerryState

/** 整屏颜色就是状态：绿＝已连接，灰＝未连接，青＝正在连接，琥珀＝正在重连，红＝连接失败。前四个是底色，由亮到暗。 */
enum class Mood(val glow: Color, val mid: Color, val low: Color, val edge: Color, val tint: Color, val surf: Color, val water: Color, val body: Color, val deep: Color) {
    On(0x216a56, 0x103c35, 0x0a2423, 0x061618, 0x86ebc2, 0x95ecd2, 0x18a786, 0x0a725b, 0x053e35),
    Off(0x535960, 0x30353b, 0x1e2127, 0x101215, 0xc3c8d1, 0xf0f5ff, 0xa2acb8, 0x606a77, 0x32373f),
    Wait(0x296861, 0x113d3b, 0x0e2729, 0x08191e, 0x94ebdb, 0x98f4e2, 0x35b5a2, 0x09736f, 0x033a3a),
    Retry(0x855324, 0x482e1c, 0x2d2119, 0x191310, 0xffce82, 0xffdf97, 0xf5a940, 0xb05b15, 0x522604),
    Fail(0x733235, 0x451e25, 0x30191f, 0x1b1015, 0xffa39b, 0xffb2a2, 0xdf5958, 0xa32739, 0x550f1b);

    constructor(vararg c: Int) : this(c.rgb(0), c.rgb(1), c.rgb(2), c.rgb(3), c.rgb(4), c.rgb(5), c.rgb(6), c.rgb(7), c.rgb(8))
}

private fun IntArray.rgb(i: Int) = Color(0xFF000000.toInt() or this[i])

fun moodOf(state: FerryState) = when (state) {
    is FerryState.Open -> Mood.On
    FerryState.Opening -> Mood.Wait
    is FerryState.Retrying -> Mood.Retry
    is FerryState.Broken -> Mood.Fail
    FerryState.Closed -> Mood.Off
}

/** 从一种状态淡到另一种。图层按 t 叠，颜色按 t 混。 */
class Shift(val from: Mood, val to: Mood, val t: Float) {
    fun mix(pick: (Mood) -> Color) = if (t == 1f) pick(to) else lerp(pick(from), pick(to), t)
    val tint = mix(Mood::tint)
}

@Composable
fun shifting(target: Mood): Shift {
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val step = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (target == to) return@LaunchedEffect
        // 变到一半又变，从已经更像的那个接着走，不会闪
        from = if (step.value > .5f) to else from
        to = target
        step.snapTo(0f); step.animateTo(1f, tween(700))
    }
    return Shift(from, to, step.value)
}
