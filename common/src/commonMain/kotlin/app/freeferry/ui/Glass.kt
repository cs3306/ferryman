package app.freeferry.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Line = Color(0x18EFFFFF)

/** 玻璃面板：斜着一点光，一圈细边，上沿亮一些。lit＝选中，染上状态色。 */
fun Modifier.glass(radius: Dp, lit: Color? = null) = drawBehind { pane(radius.toPx(), lit, 0f, size.height) }

/** 里面有几行可以按的。行亮起来时也跟着圆角走。 */
fun Modifier.card(radius: Dp) = glass(radius).clip(RoundedCornerShape(radius))

/** 列表里的一行，几行拼成一整块玻璃。first / last 才有圆角。 */
internal fun Modifier.slice(radius: Dp, first: Boolean, last: Boolean): Modifier {
    val top = if (first) radius else 0.dp; val bottom = if (last) radius else 0.dp
    return clip(RoundedCornerShape(top, top, bottom, bottom)).drawBehind {
        val r = radius.toPx()
        pane(r, null, if (first) 0f else -2 * r, if (last) size.height else size.height + 2 * r)
    }
}

private fun DrawScope.pane(radius: Float, lit: Color?, top: Float, bottom: Float) {
    val fill = if (lit == null) listOf(Color(0x16FFFFFF), Color(0x0CFFFFFF)) else listOf(lit.copy(alpha = .19f), lit.copy(alpha = .09f))
    drawRoundRect(Brush.linearGradient(fill, Offset(0f, 0f), Offset(size.width, size.height)), Offset(0f, top), Size(size.width, bottom - top), CornerRadius(radius))
    rim(radius, lit, top, bottom)
}

internal fun DrawScope.rim(radius: Float, lit: Color?, top: Float, bottom: Float) {
    val w = .8.dp.toPx()
    val edge = if (lit == null) listOf(Color(0x2BFFFFFF), Color(0x12FFFFFF)) else listOf(lit.copy(alpha = .5f), lit.copy(alpha = .3f))
    drawRoundRect(Brush.verticalGradient(edge, top, top + radius * 2), Offset(w / 2, top + w / 2), Size(size.width - w, bottom - top - w), CornerRadius(radius), style = Stroke(w))
}

/** 行和行之间的细线，让开图标。 */
internal fun Modifier.topLine(start: Dp, end: Dp, show: Boolean = true) = if (!show) this else drawBehind { drawLine(Line, Offset(start.toPx(), 0f), Offset(size.width - end.toPx(), 0f), .8.dp.toPx()) }

/** 弹层的底：中性的深灰，不跟着状态变色。 */
internal val Panel = Brush.linearGradient(listOf(Color(0xFF343940), Color(0xFF272A31), Color(0xFF1D2026)))

/** 做完一件事的一句回话，过一会儿自己消失。 */
@Composable
internal fun Toast(text: String?, modifier: Modifier) = AnimatedVisibility(text != null, modifier, fadeIn() + slideInVertically { it / 2 }, fadeOut() + slideOutVertically { it / 2 }) {
    var kept by remember { mutableStateOf("") }
    if (text != null) kept = text
    Box(Modifier.background(Color(0xF2F7FBFA), CircleShape).padding(horizontal = 20.dp, vertical = 11.dp)) { Txt(kept, 15.sp, color = Color(0xFF16241F), weight = 540) }
}
