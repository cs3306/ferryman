package app.freeferry.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.ui.Alarm
import app.freeferry.ui.Dial
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Txt
import app.freeferry.ui.glass
import app.freeferry.ui.nameOf
import app.freeferry.ui.release
import app.freeferry.ui.rememberTests
import app.freeferry.ui.topLine
import app.freeferry.ui.update
import app.freeferry.ui.wordsOf

@Composable
internal fun SettingsPage(host: Host, tint: Color, first: FocusRequester, show: (Overlay) -> Unit) = Box(Modifier.fillMaxSize()) {
    val sources by host.ferry.sources.collectAsState()
    val settings by host.ferry.settings.collectAsState()
    val nodes by host.ferry.nodes.collectAsState()
    val current by host.ferry.current.collectAsState()
    val band by host.ferry.band.collectAsState()
    val tests = rememberTests(host.ferry)
    val update = host.update()
    // 四周留出放大的余地，不然焦点那一行会被滚动区裁掉一圈
    Column(Modifier.offset(34.dp, 84.dp).width(440.dp).height(456.dp).verticalScroll(rememberScrollState()).padding(14.dp, 14.dp, 14.dp, 40.dp), Arrangement.spacedBy(16.dp)) {
        Column(Modifier.glass(16.dp)) {
            sources.forEachIndexed { i, source ->
                Line(Glyph.Globe, nameOf(source), tint, Modifier.topLine(59.dp, 18.dp, i > 0), first.takeIf { i == 0 }, if (source.problem == null && !source.updating && source.quota != null) "${source.nodeCount} 个节点，${wordsOf(source.quota)}" else wordsOf(source), Alarm.takeIf { source.problem != null && !source.updating }) { show(Overlay.Manage(source.id)) }
            }
            Line(Glyph.Plus, "添加订阅", tint, Modifier.topLine(59.dp, 18.dp, sources.isNotEmpty()), first.takeIf { sources.isEmpty() }, end = {}) { show(Overlay.Add) }
        }
        Column(Modifier.glass(16.dp)) {
            Line(Glyph.Power, "开机自动连接", tint, end = { Switch(settings.openOnBoot, 38.dp, 23.dp) }) { host.ferry.setOpenOnBoot(!settings.openOnBoot) }
            Line(Glyph.Info, "关于", tint, Modifier.topLine(59.dp, 18.dp), note = if (update?.release != null) wordsOf(update) else host.version, warn = tint.takeIf { update?.release != null }) { show(Overlay.About) }
        }
    }
    Column(Modifier.offset(498.dp, 98.dp).width(414.dp).height(376.dp).glass(24.dp).padding(vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt("带宽测试", 18.sp, Modifier.fillMaxWidth().padding(start = 26.dp), weight = 630)
        Dial(band, 206.dp, 42.sp, Modifier.padding(top = 2.dp))
        Txt(nodes.find { it.id == current }?.name ?: "暂无节点", 15.sp, Modifier.padding(top = 14.dp, bottom = 14.dp), weight = 540)
        Button(if (tests.banding) "停止" else "开始测试", Modifier.width(170.dp), enabled = current != null, onClick = tests::band)
    }
}
