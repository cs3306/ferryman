package app.freeferry.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal actual fun decode(bytes: ByteArray, side: Int): ImageBitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    options.inJustDecodeBounds = false
    if (options.outWidth > side) { options.inScaled = true; options.inDensity = options.outWidth; options.inTargetDensity = side }
    return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)).apply { prepareToDraw() }.asImageBitmap()
}

// 120 赫兹的屏上隔一帧画一次，60 赫兹的不掉帧。再慢省不了多少（78% 降到 62%），显卡降速反而掉帧
internal actual val FRAME_GAP = 9L

@Composable
internal actual fun watched() = true
