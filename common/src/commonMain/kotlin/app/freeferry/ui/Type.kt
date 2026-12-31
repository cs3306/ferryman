package app.freeferry.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import app.freeferry.res.Res
import app.freeferry.res.ui
import org.jetbrains.compose.resources.Font

/** 自带一套字体：电视的中文只有一个粗细。包里没有的生僻字落到系统字体。 */
private val WEIGHTS = intArrayOf(440, 500, 540, 590, 630)
private val LocalFonts = staticCompositionLocalOf<List<FontFamily>> { error("没有字体") }

@Composable
fun WithFonts(content: @Composable () -> Unit) {
    val fonts = WEIGHTS.map { FontFamily(Font(Res.font.ui, FontWeight(it), FontStyle.Normal, FontVariation.Settings(FontVariation.weight(it)))) }
    CompositionLocalProvider(LocalFonts provides fonts, content = content)
}

val White = Color(0xFFF8FFFD)
val Soft = Color(0xBDE4F4F0)
val Ink = Color(0xFF0B241E)
val InkSoft = Color(0xFF385850)
val Alarm = Color(0xFFFFB4AA)
val Gold = Color(0xFFFFD381)

@Composable
fun textStyle(size: TextUnit, color: Color = White, weight: Int = 440, align: TextAlign = TextAlign.Start, spacing: Float = 0f): TextStyle {
    val i = WEIGHTS.indices.minBy { kotlin.math.abs(WEIGHTS[it] - weight) }
    return TextStyle(color, size, FontWeight(WEIGHTS[i]), fontFamily = LocalFonts.current[i], textAlign = align, lineHeight = size * 1.3f, letterSpacing = spacing.em)
}

@Composable
fun Txt(
    text: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = White,
    weight: Int = 440, align: TextAlign = TextAlign.Start, spacing: Float = 0f, lines: Int = 1,
) = BasicText(text, modifier, textStyle(size, color, weight, align, spacing), maxLines = lines, overflow = TextOverflow.Ellipsis)
