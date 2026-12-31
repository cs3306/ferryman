package app.freeferry.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import app.freeferry.core.Band
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val From = Color(0xFF64DAA8)
private val To = Color(0xFFC5FFDF)

/** 340 × 300 的画布，弧从左下转 270° 到右下。part＝走到哪儿（0..1），小于 0 就不画指针。 */
@Composable
private fun Face(part: Float, modifier: Modifier) = Spacer(modifier.drawWithCache {
    val k = size.width / 340f
    val sweep = Brush.linearGradient(listOf(From, To), Offset(-124f, 124f) * k, Offset(124f, -124f) * k)
    val glow = Brush.radialGradient(0f to From.copy(alpha = .12f), .82f to From.copy(alpha = .02f), 1f to Color.Transparent, center = Offset.Zero, radius = 140f * k)
    onDrawBehind {
        translate(170f * k, 170f * k) {
            drawCircle(glow, 140f * k, Offset.Zero)
            for (i in 0..100) rotate(-135f + i * 2.7f, Offset.Zero) {
                val major = i % 5 == 0
                drawLine(Color(0xFFDEFFF8).copy(alpha = if (major) .73f else .46f), Offset(0f, -146f) * k, Offset(0f, if (major) -163f else -154f) * k, (if (major) 2.5f else 1.65f) * k, StrokeCap.Round)
            }
            val box = Offset(-124f, -124f) * k; val span = Size(248f, 248f) * k; val pen = Stroke(18f * k, cap = StrokeCap.Round)
            drawArc(Color(0x1AFFFFFF), 135f, 270f, false, box, span, style = pen)
            if (part < 0f) return@translate
            val turn = 270f * part.coerceIn(0f, 1f)
            if (turn > .5f) drawArc(sweep, 135f, turn, false, box, span, style = pen)
            val a = (135f + turn) * PI.toFloat() / 180f
            val tip = Offset(cos(a), sin(a)) * (124f * k)
            drawCircle(From, 14.2f * k, tip); drawCircle(Color.White, 9.8f * k, tip)
        }
    }
})

/** 带宽表盘。 */
@Composable
internal fun Dial(band: Band, size: Dp, big: TextUnit, modifier: Modifier = Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val speed = when (band) { is Band.Running -> band.mbps; is Band.Done -> band.mbps; else -> null }
    val top = listOf(100, 200, 500, 1000).firstOrNull { (speed ?: 0f) <= it } ?: 2000
    val now = counted(speed ?: 0f, if (band is Band.Running) 260 else 900)
    Box(Modifier.size(size, size * .882f)) {
        Face(if (speed == null) -1f else now / top, Modifier.size(size, size * .882f))
        Column(Modifier.align(Alignment.TopCenter).offset(y = size * .32f), horizontalAlignment = Alignment.CenterHorizontally) {
            if (band == Band.Failed) Txt("超时", big * .62f, Modifier.padding(top = size * .06f), weight = 540)
            else {
                Txt(if (speed == null) "—" else short(now), big, weight = 540, spacing = -.045f)
                Txt("Mbps", big * .345f, color = Soft)
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).offset(y = size * .04f).width(size * .63f), Arrangement.SpaceBetween) {
            Txt("0", big * .32f, color = Soft); Txt("$top", big * .32f, color = Soft)
        }
    }
}
