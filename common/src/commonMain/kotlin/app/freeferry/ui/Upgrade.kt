package app.freeferry.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.freeferry.core.Release
import app.freeferry.core.Update
import kotlinx.coroutines.delay

@Composable
internal fun Host.update(): Update? = ferry.updates?.state?.collectAsState()?.value

internal val Update.release: Release? get() = when (this) {
    is Update.Found -> release
    is Update.Loading -> release
    is Update.Installing -> release
    is Update.Failed -> release
    is Update.Latest, Update.Checking -> null
}

/** 每个新版本只主动弹一次。[wait] 是 null 就先不弹，等手头的弹层关了再说。 */
@Composable
internal fun Remind(host: Host, wait: Long?, show: () -> Unit) {
    val update = host.update()
    LaunchedEffect(update, wait) {
        if (wait == null || (update as? Update.Found)?.remind != true) return@LaunchedEffect
        delay(wait)
        host.ferry.updates?.later()
        show()
    }
}

/** 安卓装完不许应用自己打开，电脑可以。 */
internal val Host.installing get() = if (ferry.desk != null) "完成后会自动重新打开" else "请按系统提示安装，完成后重新打开应用"

/** 有新版时，「设置」的图标右上角有个小点。 */
@Composable
internal fun Modifier.badge(host: Host, tint: Color): Modifier {
    if (host.update()?.release == null) return this
    return drawWithContent { drawContent(); drawCircle(tint, 3.5.dp.toPx(), Offset(size.width + 1.dp.toPx(), 1.dp.toPx())) }
}

/** 「内核 Xray 26.12.22 → 27.1.5，mihomo 1.19.36」，没变的只写一个。 */
internal fun kernelOf(release: Release, now: String) = "内核 " + listOf("Xray" to release.xray, "mihomo" to release.mihomo).joinToString("，") { (name, next) ->
    val old = now.substringAfter("$name ", next).substringBefore(',')
    // 不断行的空格：放不下就整段换到下一行
    (if (old == next) "$name $next" else "$name $old → $next").replace(' ', '\u00A0')
}

@Composable
internal fun Notes(release: Release, size: TextUnit, tint: Color) = release.notes.forEach { note ->
    Row(Modifier.padding(bottom = 9.dp), Arrangement.spacedBy(11.dp)) {
        Canvas(Modifier.size(5.dp, (size.value * 1.3f).dp)) { drawCircle(tint, 2.5.dp.toPx(), center + Offset(0f, 1.dp.toPx())) }
        Txt(note, size, lines = 4)
    }
}

@Composable
internal fun Progress(value: Float, tint: Color, modifier: Modifier) {
    val t by animateFloatAsState(value, label = "progress")
    Canvas(modifier.height(6.dp)) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(Color(0x1FFFFFFF), cornerRadius = round)
        if (t > 0f) drawRoundRect(Brush.horizontalGradient(listOf(tint.copy(alpha = .7f), tint)), size = Size((size.width * t).coerceAtLeast(size.height), size.height), cornerRadius = round)
    }
}
