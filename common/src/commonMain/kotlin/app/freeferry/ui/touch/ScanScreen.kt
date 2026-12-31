package app.freeferry.ui.touch

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.ui.Glyph
import app.freeferry.ui.Icon
import app.freeferry.ui.Mood
import app.freeferry.ui.Txt
import app.freeferry.ui.White

/** 取景框。相机画面由平台给。 */
@Composable
fun ScanScreen(note: String, close: () -> Unit, album: () -> Unit, camera: @Composable (Modifier) -> Unit) = Box(Modifier.fillMaxSize().background(Color.Black)) {
    camera(Modifier.fillMaxSize())
    val tint = Mood.On.tint
    val sweep by rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Reverse))
    Spacer(Modifier.fillMaxSize().drawBehind {
        val side = minOf(size.width * .72f, size.height * .5f)
        val box = Rect(Offset((size.width - side) / 2, (size.height - side) * .42f), Size(side, side))
        val r = 30.dp.toPx()
        drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, size)); addRoundRect(RoundRect(box, CornerRadius(r))) }, Color(0x99040A0A))
        val pen = Stroke(4.dp.toPx(), cap = StrokeCap.Round); val arm = side * .1f; val d = r * 2
        // 四个角
        for ((i, at) in listOf(box.topLeft, Offset(box.right - d, box.top), Offset(box.right - d, box.bottom - d), Offset(box.left, box.bottom - d)).withIndex()) drawArc(tint, 180f + 90f * i, 90f, false, at, Size(d, d), style = pen)
        fun line(x: Float, y: Float, dx: Float, dy: Float) = drawLine(tint, Offset(x, y), Offset(x + dx, y + dy), pen.width, StrokeCap.Round)
        line(box.left + r, box.top, arm, 0f); line(box.right - r, box.top, -arm, 0f); line(box.left + r, box.bottom, arm, 0f); line(box.right - r, box.bottom, -arm, 0f)
        line(box.left, box.top + r, 0f, arm); line(box.right, box.top + r, 0f, arm); line(box.left, box.bottom - r, 0f, -arm); line(box.right, box.bottom - r, 0f, -arm)
        val y = box.top + 24.dp.toPx() + (side - 48.dp.toPx()) * sweep
        drawLine(Brush.horizontalGradient(listOf(Color.Transparent, tint, Color.Transparent), box.left, box.right), Offset(box.left + 14.dp.toPx(), y), Offset(box.right - 14.dp.toPx(), y), 2.dp.toPx())
    })
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Press(close, Modifier.padding(12.dp).size(48.dp)) { Box(Modifier.align(Alignment.Center).size(40.dp).background(Color(0x66101818), CircleShape), Alignment.Center) { Icon(Glyph.Close, 21.dp, White, bold = 2.2f) } }
        Txt("扫描二维码", 19.sp, Modifier.align(Alignment.TopCenter).offset(y = 23.dp), weight = 630)
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp), Arrangement.spacedBy(26.dp), Alignment.CenterHorizontally) {
            Txt(note, 16.sp, color = Color(0xE6F0FFFB), weight = 500)
            Press(album, Modifier.width(150.dp).height(48.dp)) {
                Row(Modifier.fillMaxSize().background(Color(0x99233230), CircleShape), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Icon(Glyph.Picture, 20.dp, White); Txt("从相册选取", 15.5.sp, weight = 540) }
            }
        }
    }
}
