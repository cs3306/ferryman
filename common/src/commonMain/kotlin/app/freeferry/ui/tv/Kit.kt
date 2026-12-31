package app.freeferry.ui.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.freeferry.ui.Glyph
import app.freeferry.ui.Icon
import app.freeferry.ui.Ink
import app.freeferry.ui.InkSoft
import app.freeferry.ui.Soft
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.glass
import app.freeferry.ui.glyph
import app.freeferry.ui.textStyle

/** 焦点落在白底上时，状态色要深一些才看得清。 */
internal val Deep = Color(0xFF157B5E)

/** 所有能按的方块都用它：焦点到了变白、放大。 */
@Composable
internal fun Tile(
    onClick: () -> Unit, modifier: Modifier = Modifier, focus: FocusRequester? = null, enabled: Boolean = true,
    lit: Color? = null, bare: Boolean = false, radius: Dp = 15.dp, grow: Float = 1.03f, onLong: (() -> Unit)? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) grow else 1f, spring(.7f, 600f), label = "tile")
    val shape = RoundedCornerShape(radius)
    Box(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer { scaleX = scale; scaleY = scale; if (scale > 1f) { shadowElevation = 14.dp.toPx() * ((scale - 1f) / (grow - 1f)).coerceAtMost(1f); this.shape = shape } }
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .then(if (focused) Modifier.background(Color(0xFFFAFDFC), shape) else if (bare) Modifier else Modifier.glass(radius, lit))
            .combinedClickable(null, null, enabled, onLongClick = onLong, onClick = onClick),
    ) { content(focused) }
}

/** 列表里的一行：图标、标题、说明，右边放什么由外面给。 */
@Composable
internal fun Line(
    glyph: Glyph, title: String, tint: Color, modifier: Modifier = Modifier, focus: FocusRequester? = null, note: String? = null, warn: Color? = null,
    end: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) = Tile(onClick, modifier.fillMaxWidth().height(60.dp), focus, bare = true, grow = 1.025f) { on ->
    Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.size(29.dp).background(if (on) Deep else tint.copy(alpha = .12f), RoundedCornerShape(8.5.dp)), Alignment.Center) { Icon(glyph, 17.dp, if (on) White else tint, bold = 1.8f) }
        Column(Modifier.weight(1f)) {
            Txt(title, 15.5.sp, color = if (on) Ink else White, weight = if (on) 630 else 500)
            if (note != null) Txt(note, 12.5.sp, Modifier.padding(top = 1.dp), if (on) InkSoft else warn ?: Soft)
        }
        if (end != null) end() else Icon(Glyph.Next, 14.dp, if (on) Ink else Soft, bold = 2.3f)
    }
}

/** 主按钮，焦点一到就是白的。 */
@Composable
internal fun Button(text: String, modifier: Modifier, focus: FocusRequester? = null, glyph: Glyph? = null, enabled: Boolean = true, onClick: () -> Unit) =
    Tile(onClick, modifier.height(43.dp), focus, enabled, radius = 22.dp, grow = 1.04f) { on ->
        Row(Modifier.fillMaxSize(), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (glyph != null) Icon(glyph, 18.dp, if (on) Ink else White, bold = 1.9f)
            Txt(text, 16.sp, color = if (on) Ink else White, weight = 630)
        }
    }

/** 走到上面不弹键盘，按了确认键才开始输入。 */
@Composable
internal fun Field(text: TextFieldState, hint: String, glyph: Glyph, modifier: Modifier, focus: FocusRequester? = null, size: TextUnit = 14.sp, action: ImeAction = ImeAction.Search, onDone: () -> Unit = {}) {
    var typing by remember { mutableStateOf(false) }
    val input = remember { FocusRequester() }
    val tile = focus ?: remember { FocusRequester() }
    Box(modifier) {
        if (!typing) Tile({ typing = true }, Modifier.fillMaxSize(), tile, radius = 22.dp, grow = 1.02f) { on ->
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                Icon(glyph, 17.dp, if (on) Ink else Soft, bold = 2f)
                val now = text.text.toString()
                Txt(now.ifEmpty { hint }, size, color = if (on) Ink else if (now.isEmpty()) Soft else White, weight = 500)
            }
        } else {
            var held by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { input.requestFocus() }
            BasicTextField(
                text, Modifier.fillMaxSize().focusRequester(input).onFocusChanged { if (it.isFocused) held = true else if (held) typing = false }.glass(22.dp, White),
                lineLimits = TextFieldLineLimits.SingleLine, textStyle = textStyle(size, White, 500), cursorBrush = SolidColor(White),
                keyboardOptions = KeyboardOptions(imeAction = action), onKeyboardAction = { typing = false; onDone() },
                decorator = { field ->
                    Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                        Icon(glyph, 17.dp, White, bold = 2f)
                        Box(Modifier.weight(1f), Alignment.CenterStart) { if (text.text.isEmpty()) Txt(hint, size, color = Soft); field() }
                    }
                },
            )
        }
    }
    // 输完了，焦点回到原来那一格
    var was by remember { mutableStateOf(false) }
    LaunchedEffect(typing) { if (was && !typing) runCatching { tile.requestFocus() }; was = typing }
}
