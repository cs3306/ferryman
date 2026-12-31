package app.freeferry.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Dp
import app.freeferry.res.Res
import kotlinx.coroutines.CancellationException

/** 同一面旗只解一次。没有这面旗也记下来，不反复去找。 */
private val flags = mutableStateMapOf<String, ImageBitmap?>()

@Composable
internal fun Flag(region: String?, size: Dp, soft: Color) {
    val image = region?.let(flags::get)
    if (region != null && region !in flags) LaunchedEffect(region) {
        flags[region] = try { decode(Res.readBytes("files/flags/${region.lowercase()}.webp"), 96) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    if (image != null) Image(image, null, Modifier.size(size))
    // 认不出地区的给地球，不猜
    else Box(Modifier.size(size), Alignment.Center) { if (region == null || region in flags) Icon(Glyph.Globe, size * .88f, soft, bold = 1.3f) }
}
