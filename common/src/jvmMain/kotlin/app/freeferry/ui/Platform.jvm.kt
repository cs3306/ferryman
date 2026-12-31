package app.freeferry.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.asComposeImageBitmap
import app.freeferry.core.isWindows
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

internal actual fun decode(bytes: ByteArray, side: Int): ImageBitmap {
    val whole = Image.makeFromEncoded(bytes)
    val small = Bitmap().apply { allocN32Pixels(minOf(side, whole.width), minOf(side, whole.height)) }
    Canvas(small).drawImageRect(whole, Rect.makeWH(whole.width.toFloat(), whole.height.toFloat()), Rect.makeWH(small.width.toFloat(), small.height.toFloat()), SamplingMode.MITCHELL, null, true)
    whole.close()
    // 不声明「不会再变」，每画一帧都要重新传给显卡
    return small.apply { setImmutable() }.asComposeImageBitmap()
}

// 电脑上整窗重画比手机贵，水走得慢，30 帧看着是一样的
internal actual val FRAME_GAP = 18L

@Composable
internal actual fun watched() = LocalWindowInfo.current.isWindowFocused

/** 截图时能换着看，所以是 var。 */
internal var onWindows = isWindows
