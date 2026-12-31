package app.freeferry.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

/** 解成边长 [side] 像素的图。图层很大，按屏幕上要用的大小解，省内存。 */
internal expect fun decode(bytes: ByteArray, side: Int): ImageBitmap

/** 水面画完一帧，歇多少毫秒再要下一帧。 */
internal expect val FRAME_GAP: Long

/** 有没有人在看。电脑上窗口退到后面，水就慢慢停下来，不白费电。 */
@Composable
internal expect fun watched(): Boolean
