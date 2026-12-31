package app.freeferry.ui.touch

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.ui.Alarm
import app.freeferry.ui.Glyph
import app.freeferry.ui.Icon
import app.freeferry.ui.Soft
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.glyph
import app.freeferry.ui.textStyle
import app.freeferry.ui.topLine

/** 按下去缩一点，松开弹回来。用鼠标时悬停也算 [content] 里的 lit，右键等于长按。 */
@Composable
fun Press(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shrink: Float = .97f, onLong: (() -> Unit)? = null, content: @Composable BoxScope.(lit: Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val hovered by source.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (pressed) shrink else 1f, spring(.55f, 700f), label = "press")
    Box(modifier.graphicsLayer { scaleX = scale; scaleY = scale }.combinedClickable(source, null, enabled, onLongClick = onLong, onClick = onClick).then(if (onLong == null) Modifier else Modifier.onSecondary(onLong))) { content(pressed || hovered) }
}

private fun Modifier.onSecondary(run: () -> Unit) = pointerInput(run) {
    awaitPointerEventScope { while (true) { val event = awaitPointerEvent(); if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) run() } }
}

/** 白色的主按钮，一屏最多一个。 */
@Composable
internal fun Primary(text: String, modifier: Modifier = Modifier, glyph: Glyph? = null, enabled: Boolean = true, onClick: () -> Unit) =
    Press(onClick, modifier.height(56.dp), enabled) {
        Row(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFFFCFDFF), Color(0xFFE5EAF1))), CircleShape).graphicsLayer { alpha = if (enabled) 1f else .5f },
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            val ink = Color(0xFF1B2028)
            if (glyph != null) Icon(glyph, 21.dp, ink, bold = 2.3f)
            Txt(text, 18.sp, color = ink, weight = 630)
        }
    }

@Composable
internal fun Symbol(glyph: Glyph, tint: Color, size: Dp = 37.dp) =
    Box(Modifier.size(size).background(tint.copy(alpha = .13f), RoundedCornerShape(size * .32f)), Alignment.Center) { Icon(glyph, size * .6f, tint, bold = 1.75f) }

/** 图标、标题、说明，右边放什么由外面给。 */
@Composable
internal fun Entry(
    glyph: Glyph, title: String, tint: Color, note: String? = null, divided: Boolean = false, warn: Boolean = false,
    end: @Composable RowScope.() -> Unit = { Icon(Glyph.Next, 15.dp, Soft, bold = 2.3f) }, onClick: () -> Unit,
) = Press(onClick, Modifier.fillMaxWidth().topLine(66.dp, 18.dp, divided), shrink = .985f) { pressed ->
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (note == null) 60.dp else 72.dp).background(if (pressed) Color(0x0AFFFFFF) else Color.Transparent).padding(horizontal = 17.dp, vertical = 10.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Symbol(glyph, tint)
        Column(Modifier.weight(1f)) {
            Txt(title, 16.5.sp, weight = 540)
            if (note != null) Txt(note, 13.sp, Modifier.padding(top = 3.dp), if (warn) Alarm else Soft, lines = 2)
        }
        end()
    }
}

/** 输入框。搜索用药丸形，贴链接用方一点的。 */
@Composable
internal fun Field(
    text: TextFieldState, hint: String, glyph: Glyph, modifier: Modifier, size: TextUnit = 15.sp, radius: Dp = 100.dp, lines: Int = 1,
    action: ImeAction = ImeAction.Search, onDone: () -> Unit = {},
) {
    val focus = LocalFocusManager.current
    BasicTextField(
        text, modifier.drawBehind {
            val r = CornerRadius(minOf(radius.toPx(), this.size.height / 2)); val w = .8.dp.toPx()
            drawRoundRect(Color(0x33060A10), cornerRadius = r)
            drawRoundRect(Color(0x24F0FFFC), Offset(w, w) / 2f, Size(this.size.width - w, this.size.height - w), r, style = Stroke(w))
        },
        lineLimits = if (lines == 1) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(1, lines),
        textStyle = textStyle(size, White, 500), cursorBrush = SolidColor(White),
        keyboardOptions = KeyboardOptions(imeAction = action), onKeyboardAction = { focus.clearFocus(); onDone() },
        decorator = { field ->
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                Icon(glyph, 20.dp, Soft, bold = 2f)
                Box(Modifier.weight(1f), Alignment.CenterStart) { if (text.text.isEmpty()) Txt(hint, size, color = Soft); field() }
            }
        },
    )
}
