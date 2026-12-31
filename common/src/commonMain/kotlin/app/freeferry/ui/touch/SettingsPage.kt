package app.freeferry.ui.touch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.Band
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Icon
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Txt
import app.freeferry.ui.card
import app.freeferry.ui.nameOf
import app.freeferry.ui.release
import app.freeferry.ui.short
import app.freeferry.ui.update
import app.freeferry.ui.wordsOf

@Composable
internal fun SettingsPage(host: Host, tint: Color, wide: Boolean, room: PaddingValues, show: (Overlay) -> Unit) {
    val sources by host.ferry.sources.collectAsState()
    val settings by host.ferry.settings.collectAsState()
    val band by host.ferry.band.collectAsState()
    val update = host.update()
    val haptic = LocalHapticFeedback.current
    val title = if (wide) 21.sp else 18.sp
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = room.calculateTopPadding(), bottom = room.calculateBottomPadding())) {
        Txt("订阅", title, Modifier.padding(start = 3.dp, bottom = 12.dp), weight = 630)
        Column(Modifier.card(22.dp)) {
            sources.forEachIndexed { i, source ->
                Entry(Glyph.Globe, nameOf(source), tint, listOfNotNull(wordsOf(source), wordsOf(source.quota)).joinToString("\n"), i > 0, source.problem != null && !source.updating) { show(Overlay.Manage(source.id)) }
            }
            Entry(Glyph.Plus, "添加订阅", tint, divided = sources.isNotEmpty(), end = {}) { show(Overlay.Add) }
        }
        Txt("连接", title, Modifier.padding(start = 3.dp, top = 24.dp, bottom = 12.dp), weight = 630)
        Column(Modifier.card(22.dp), Arrangement.Top) {
            // 手机版能开机自启，电脑版是登录后
            val boot = if (host.ferry.desk != null) "登录后自动连接" else if (host.apps != null) "开机自动连接" else null
            if (boot != null) Entry(Glyph.Power, boot, tint, end = { Switch(settings.openOnBoot, if (host.ferry.desk != null) 39.dp else 50.dp) }) {
                haptic.performHapticFeedback(HapticFeedbackType.ToggleOn); host.ferry.setOpenOnBoot(!settings.openOnBoot)
            }
            Entry(Glyph.Gauge, "带宽测试", tint, divided = boot != null, end = {
                (band as? Band.Done)?.let { Txt("${short(it.mbps)} Mbps", 15.sp, color = Soft) }
                Icon(Glyph.Next, 15.dp, Soft, bold = 2.3f)
            }) { show(Overlay.Bandwidth) }
        }
        Box(Modifier.padding(top = 24.dp).card(22.dp)) {
            Entry(Glyph.Info, "关于", tint, end = { Txt(if (update?.release != null) wordsOf(update) else host.version, 15.sp, color = if (update?.release != null) tint else Soft); Icon(Glyph.Next, 15.dp, Soft, bold = 2.3f) }) { show(Overlay.About) }
        }
    }
}
