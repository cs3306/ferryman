package app.freeferry.ui.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.AddResult
import app.freeferry.core.FerryState
import app.freeferry.core.ImportRequest
import app.freeferry.core.Update
import app.freeferry.res.Res
import app.freeferry.ui.Alarm
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Icon
import app.freeferry.ui.Ink
import app.freeferry.ui.Light
import app.freeferry.ui.Notes
import app.freeferry.ui.OnBack
import app.freeferry.ui.Panel
import app.freeferry.ui.Progress
import app.freeferry.ui.Remind
import app.freeferry.ui.Scene
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Toast
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.backdrop
import app.freeferry.ui.badge
import app.freeferry.ui.clock
import app.freeferry.ui.glass
import app.freeferry.ui.installing
import app.freeferry.ui.kernelOf
import app.freeferry.ui.glyph
import app.freeferry.ui.moodOf
import app.freeferry.ui.nameOf
import app.freeferry.ui.nowMs
import app.freeferry.ui.release
import app.freeferry.ui.rememberTraffic
import app.freeferry.ui.rim
import app.freeferry.ui.shifting
import app.freeferry.ui.titleOf
import app.freeferry.ui.topLine
import app.freeferry.ui.update
import app.freeferry.ui.volume
import app.freeferry.ui.wordsOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 盖在页面上的那一层。Add 占满整屏，别的是中间一块。 */
internal sealed interface Overlay {
    data object Add : Overlay
    class Import(val request: ImportRequest) : Overlay
    data class Manage(val sourceId: String) : Overlay
    data object About : Overlay
    data object Upgrade : Overlay
}

private val tabs = listOf("连接" to Glyph.Power, "节点" to Glyph.Globe, "分流" to Glyph.Grid, "设置" to Glyph.Gear)

/** 电视。画布固定 960 × 540，别的分辨率整体缩放。 */
@Composable
fun TvApp(host: Host) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density * (maxWidth / 960.dp), 1f)) { Screen(host) }
}

@Composable
private fun Screen(host: Host) {
    val ferry = host.ferry
    val state by ferry.state.collectAsState()
    val sources by ferry.sources.collectAsState()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    var atMenu by remember { mutableStateOf(false) }
    val shift = shifting(moodOf(state))
    val latest by rememberUpdatedState(shift)
    val traffic = rememberTraffic(ferry, state)
    val first = remember { List(tabs.size) { FocusRequester() } }
    val menu = remember { List(tabs.size) { FocusRequester() } }
    val top = remember { FocusRequester() }
    val empty = sources.isEmpty()
    LaunchedEffect(host.request) { host.request?.let { overlay = Overlay.Import(it); host.request = null } }
    LaunchedEffect(said) { if (said != null) { delay(3_000); said = null } }
    // 打开时、关掉弹层时，焦点落到这一页的第一个；有弹层就落到弹层上
    LaunchedEffect(overlay, empty) { runCatching { (if (overlay != null) top else first[page]).requestFocus() } }
    Remind(host, when (overlay) { null -> 1_200; Overlay.About -> 0; else -> null }) { overlay = Overlay.Upgrade }
    OnBack(overlay != null || page != 0) {
        when {
            overlay != null -> overlay = null
            !atMenu -> menu[page].requestFocus()
            else -> { page = 0; menu[0].requestFocus() }
        }
    }
    val adding = overlay == Overlay.Add
    Box(Modifier.fillMaxSize().backdrop({ latest }, if (page == 0 && !adding) Scene.Wide else Scene.TvPage)) {
        if (adding) {
            AddPage(host, top) { said = it; overlay = null; page = 0 }
            Tile({ overlay = null }, Modifier.offset(48.dp, 24.dp).height(39.dp).width(76.dp), radius = 20.dp) { on ->
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    Icon(Glyph.Back, 14.5.dp, if (on) Ink else White, bold = 2.3f); Txt("返回", 14.sp, color = if (on) Ink else White, weight = 500)
                }
            }
        } else {
            // 菜单往下进页面由菜单自己管，总是落在这一页的第一个；往上回菜单时，总是落在当前这一项
            Box(Modifier.fillMaxSize().focusGroup()) {
                when (page) {
                    0 -> ConnectPage(host, state, traffic, shift, first[0], empty, { overlay = Overlay.Add }) { page = it; menu[it].requestFocus() }
                    1 -> NodesPage(ferry, shift.tint, first[1], atMenu) { said = it }
                    2 -> RoutePage(host, shift.tint, first[2])
                    else -> SettingsPage(host, shift.tint, first[3]) { overlay = it }
                }
            }
            Row(
                Modifier.offset(48.dp, 24.dp).height(39.dp).glass(20.dp).padding(4.dp).onFocusChanged { atMenu = it.hasFocus }
                    .focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Up) menu[page].requestFocus() } }.focusGroup(),
            ) { tabs.forEachIndexed { i, (name, glyph) -> Tab(name, glyph, i == page, if (i == 3) Modifier.badge(host, shift.tint) else Modifier, menu[i], { page = (page + it).coerceIn(tabs.indices); menu[page].requestFocus() }) { page = i; runCatching { first[i].requestFocus() } } } }
        }
        Status(host, state, page == 0 && !adding, shift.tint, Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 48.dp))
        overlay?.takeIf { !adding }?.let { Center(it, host, shift.tint, top, { text -> said = text }, { overlay = it }) { overlay = null } }
        Toast(said, Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp))
    }
}

@Composable
private fun Status(host: Host, state: FerryState, home: Boolean, tint: Color, modifier: Modifier) = Row(modifier.height(39.dp).glass(20.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    // 首页的球已经说了连没连上，这里就放时间
    if (home) {
        val now by produceState(clock(nowMs())) { while (true) { delay(5_000); value = clock(nowMs()) } }
        Txt(now, 15.sp, weight = 540)
        return@Row
    }
    val nodes by host.ferry.nodes.collectAsState()
    val current by host.ferry.current.collectAsState()
    Light(if (state == FerryState.Closed) Color(0xFFE4E9F2) else tint, 7.dp)
    Txt(listOfNotNull(titleOf(state), nodes.find { it.id == current }?.name.takeIf { state != FerryState.Closed }).joinToString(" · "), 13.sp)
}

@Composable
private fun Tab(name: String, glyph: Glyph, on: Boolean, mark: Modifier, focus: FocusRequester, step: (Int) -> Unit, enter: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // 焦点原来那一格不在了，系统会随手丢给菜单第一项：不跟着换页，回到当前这一项
    LaunchedEffect(focused, on) { if (focused && !on) step(0) }
    val glow by animateFloatAsState(if (focused) .97f else if (on) .19f else 0f, label = "tab")
    val ink = lerp(if (on) White else Color(0xC9F2FFFC), Ink, if (focused) 1f else 0f)
    Row(
        Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused }
            .onKeyEvent {
                val act = when (it.key) { Key.DirectionDown -> enter; Key.DirectionLeft -> ({ step(-1) }); Key.DirectionRight -> ({ step(1) }); else -> return@onKeyEvent false }
                if (it.type == KeyEventType.KeyDown) act()
                true
            }
            .fillMaxHeight().background(Color.White.copy(alpha = glow), CircleShape).clickable(null, null, onClick = enter).padding(horizontal = 16.dp),
        Arrangement.spacedBy(6.5.dp), Alignment.CenterVertically,
    ) { Icon(glyph, 14.5.dp, ink, mark); Txt(name, 14.sp, color = ink, weight = if (on) 590 else 500) }
}

/** 中间一块。焦点不许跑到后面的页面上去。 */
@Composable
private fun Center(overlay: Overlay, host: Host, tint: Color, first: FocusRequester, tell: (String) -> Unit, show: (Overlay) -> Unit, close: () -> Unit) = Box(
    Modifier.fillMaxSize().background(Color(0xB204060A)).focusProperties { onExit = { cancelFocusChange() } }.focusGroup(), Alignment.Center,
) {
    Column(Modifier.width(420.dp).background(Panel, RoundedCornerShape(24.dp)).drawBehind { rim(24.dp.toPx(), null, 0f, size.height) }.padding(26.dp)) {
        val scope = rememberCoroutineScope()
        when (overlay) {
            is Overlay.Manage -> {
                val source = host.ferry.sources.collectAsState().value.find { it.id == overlay.sourceId } ?: return@Column
                var sure by remember { mutableStateOf(false) }
                Txt(nameOf(source), 21.sp, weight = 630)
                Txt(listOfNotNull(wordsOf(source), wordsOf(source.quota), if (source.skipped > 0) "${source.skipped} 个节点暂不支持" else null).joinToString("\n"), 13.5.sp, Modifier.padding(top = 7.dp, bottom = 18.dp), if (source.problem != null && !source.updating) Alarm else Soft, lines = 4)
                Column(Modifier.glass(16.dp)) {
                    if (source.updatable) Line(Glyph.Update, if (source.updating) "正在更新" else "更新订阅", tint, focus = first, end = {}) {
                        if (!source.updating) scope.launch { tell(host.ferry.update(source.id)?.let(::wordsOf) ?: "已更新") }
                    }
                    Line(Glyph.Trash, if (sure) "再按一次确认删除" else "删除订阅", Alarm, focus = first.takeIf { !source.updatable }, end = {}) {
                        if (sure) { host.ferry.remove(source.id); tell("已删除"); close() } else sure = true
                    }
                }
            }
            is Overlay.Import -> {
                var busy by remember { mutableStateOf(false) }
                var wrong by remember { mutableStateOf<String?>(null) }
                Txt("添加订阅", 21.sp, weight = 630)
                Txt(wrong ?: "${overlay.request.name ?: "新订阅"}\n请确认这是你自己的订阅", 14.sp, Modifier.padding(top = 8.dp, bottom = 22.dp), if (wrong != null) Alarm else Soft, lines = 3)
                Button(if (busy) "正在添加" else "添加", Modifier.width(196.dp), first) {
                    if (!busy) scope.launch {
                        busy = true
                        val result = host.ferry.add(overlay.request.input, overlay.request.name)
                        busy = false
                        if (result is AddResult.Failed) wrong = wordsOf(result) else { tell(wordsOf(result)); close() }
                    }
                }
            }
            Overlay.Upgrade -> {
                val updates = host.ferry.updates ?: return@Column
                val update = host.update()
                val release = update?.release ?: return@Column
                Txt(titleOf(update), 15.sp, color = Soft)
                Txt("FreeFerry ${release.version}", 25.sp, Modifier.padding(top = 3.dp), weight = 630)
                Column(Modifier.padding(top = 18.dp)) { Notes(release, 14.5.sp, tint) }
                Txt(kernelOf(release, host.kernel()), 12.5.sp, Modifier.padding(top = 3.dp), Soft, lines = 2)
                // 进度和说明占同一块地方，状态变了按钮不挪位置
                Column(Modifier.padding(top = 18.dp).height(42.dp)) {
                    val part = when (update) { is Update.Loading -> update.progress; is Update.Installing -> 1f; else -> null }
                    if (part != null) Progress(part, tint, Modifier.fillMaxWidth().padding(bottom = 9.dp))
                    Txt(
                        when (update) {
                            is Update.Loading -> "${(part!! * 100).toInt()}%，下载时可以正常使用"
                            is Update.Installing -> host.installing
                            is Update.Failed -> wordsOf(update.reason)
                            else -> "当前 ${host.version}，下载约 ${volume(release.bytes.toFloat()).run { "$number $unit" }}"
                        }, 13.sp, color = if (update is Update.Failed) Alarm else Soft, lines = 2,
                    )
                }
                Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(14.dp)) {
                    Button(when (update) { is Update.Loading -> "取消下载"; is Update.Installing -> "正在安装"; is Update.Failed -> "重试"; else -> "更新" }, Modifier.width(176.dp), first) {
                        when (update) { is Update.Loading -> updates.cancel(); is Update.Installing -> {}; else -> updates.install() }
                    }
                    Button(if (update is Update.Found || update is Update.Failed) "以后再说" else "关闭", Modifier.width(150.dp), onClick = close)
                }
            }
            else -> {
                val text by produceState("") { value = Res.readBytes("files/licenses.txt").decodeToString() }
                Txt("FreeFerry ${host.version}", 21.sp, weight = 630)
                Txt(host.kernel(), 13.5.sp, Modifier.padding(top = 5.dp), Soft)
                val updates = host.ferry.updates
                if (updates != null) {
                    val update = host.update()
                    val auto by updates.auto.collectAsState()
                    Column(Modifier.padding(top = 16.dp).glass(16.dp)) {
                        Line(Glyph.Update, "检查更新", tint, focus = first, note = wordsOf(update).ifEmpty { null }, warn = tint.takeIf { update?.release != null }, end = {}) {
                            if (update?.release != null) show(Overlay.Upgrade) else updates.check()
                        }
                        Line(Glyph.Spark, "自动检查更新", tint, Modifier.topLine(59.dp, 18.dp), end = { Switch(auto, 38.dp, 23.dp) }) { updates.setAuto(!auto) }
                    }
                }
                Txt(text, 11.5.sp, Modifier.padding(top = 14.dp, bottom = 18.dp), Soft, lines = if (updates != null) 11 else 24)
                Button("关闭", Modifier.width(120.dp), first.takeIf { updates == null }, onClick = close)
            }
        }
    }
}
