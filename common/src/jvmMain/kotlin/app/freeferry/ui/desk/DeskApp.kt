package app.freeferry.ui.desk

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.Ferry
import app.freeferry.core.Source
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Icon
import app.freeferry.ui.OnBack
import app.freeferry.ui.Remind
import app.freeferry.ui.Scene
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Toast
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.backdrop
import app.freeferry.ui.badge
import app.freeferry.ui.card
import app.freeferry.ui.cureOf
import app.freeferry.ui.endOf
import app.freeferry.ui.leftOf
import app.freeferry.ui.moodOf
import app.freeferry.ui.nameOf
import app.freeferry.ui.onWindows
import app.freeferry.ui.rememberTraffic
import app.freeferry.ui.rest
import app.freeferry.ui.shifting
import app.freeferry.ui.touch.Ball
import app.freeferry.ui.touch.Current
import app.freeferry.ui.touch.Entry
import app.freeferry.ui.touch.Flow
import app.freeferry.ui.touch.NodesPage
import app.freeferry.ui.touch.Overlay
import app.freeferry.ui.touch.Press
import app.freeferry.ui.touch.SettingsPage
import app.freeferry.ui.touch.Sheets
import app.freeferry.ui.touch.Welcome
import app.freeferry.ui.touch.remindIn
import app.freeferry.ui.wordsOf
import kotlinx.coroutines.delay

private val SIDE = 184.dp
private val HEAD = 56.dp
private val menu = listOf("连接" to Glyph.Power, "节点" to Glyph.Globe, "分流" to Glyph.Grid, "设置" to Glyph.Gear)

/** 窗口外面（菜单栏）也能换页，所以放在外头。 */
class DeskView {
    var page by mutableIntStateOf(0)
    var side by mutableStateOf(true)
}

/** 电脑版。左边菜单，右边内容；界面铺到标题栏里，[lights] 是给左上角的系统按钮留的宽度，[bar] 和 [drag] 管这一条怎么拖动窗口。 */
@Composable
fun DeskApp(host: Host, view: DeskView, lights: Dp, bar: Modifier = Modifier, drag: @Composable (Modifier) -> Unit = {}) {
    val ferry = host.ferry
    val state by ferry.state.collectAsState()
    val sources by ferry.sources.collectAsState()
    val nodes by ferry.nodes.collectAsState()
    val current by ferry.current.collectAsState()
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    val shift = shifting(moodOf(state))
    val latest by rememberUpdatedState(shift)
    val traffic = rememberTraffic(ferry, state)
    val empty = sources.isEmpty()
    val node = nodes.find { it.id == current }
    LaunchedEffect(host.request) { host.request?.let { overlay = Overlay.Import(it); host.request = null } }
    LaunchedEffect(said) { if (said != null) { delay(2_600); said = null } }
    Remind(host, remindIn(overlay)) { overlay = Overlay.Upgrade }
    OnBack(overlay != null) { overlay = null }
    // 弹簧会冲过头一点点，负的边距会报错
    val slide by animateDpAsState(if (view.side) SIDE else 0.dp, spring(.95f, 420f), label = "side")
    val side = slide.coerceAtLeast(0.dp)
    val press = { val cure = cureOf(state); if (empty) overlay = Overlay.Add else if (cure != null) view.page = cure.page else host.toggle() }
    Box(Modifier.fillMaxSize().backdrop({ latest }, if (view.page == 0) Scene.Desk else Scene.Page)) {
        AnimatedContent(
            view.page, Modifier.padding(start = side).fillMaxSize(),
            { (fadeIn(tween(200, 40)) + scaleIn(tween(240), .985f)) togetherWith fadeOut(tween(110)) }, label = "page",
        ) { page ->
            // 窗口拉大时球和卡片一起长，长到一定大小就只留白
            if (page == 0) BoxWithConstraints(Modifier.fillMaxSize()) { Scaled(minOf(maxWidth / 908.dp, maxHeight / 688.dp).coerceIn(.85f, 1.45f)) {
                Row(Modifier.fillMaxSize().padding(start = 19.dp, end = 36.dp), Arrangement.spacedBy(19.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(top = 28.dp), Alignment.Center) { Ball(state, traffic, shift, 414.dp, empty, 16.sp, 16.sp, 46.dp, "点按", press) }
                    Box(Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = HEAD, bottom = 28.dp), Alignment.Center) {
                        if (empty) Welcome(Modifier, "点按") { overlay = Overlay.Add }
                        else Column {
                            Scaled(.95f) { Current(ferry, node, state, shift.tint, true) { view.page = 1 } }
                            Scaled(.89f) { Flow(ferry, state, traffic, shift.tint, true, 270.dp, Modifier.padding(top = 20.dp)) }
                            Box(Modifier.padding(top = 18.dp)) { Scaled(.93f) { Column(Modifier.card(22.dp)) { Access(host, shift.tint) { said = it } } } }
                        }
                    }
                }
            } } else Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
                Box(Modifier.padding(horizontal = 36.dp).widthIn(max = 720.dp)) {
                    Scaled(.93f) {
                        val room = PaddingValues(top = 66.dp, bottom = 30.dp)
                        when (page) {
                            1 -> NodesPage(ferry, shift.tint, false, room) { said = it }
                            2 -> RoutesPage(host, shift.tint, room) { said = it }
                            else -> SettingsPage(host, shift.tint, false, room) { overlay = it }
                        }
                    }
                }
            }
        }
        if (side > 0.dp) Sidebar(host, view, sources.find { it.id == node?.sourceId } ?: sources.firstOrNull(), shift.tint, Modifier.offset(x = side - SIDE)) { overlay = it }
        Box(Modifier.fillMaxWidth().height(HEAD).then(bar), Alignment.CenterStart) {
            drag(Modifier.fillMaxSize())
            // Windows 左上角没有系统按钮，收起边栏的按钮就放那儿
            val fold = if (onWindows) 19.dp else maxOf(side + 17.dp, lights)
            Press({ view.side = !view.side }, Modifier.padding(start = fold).size(32.dp)) { lit ->
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = if (lit) .08f else 0f), RoundedCornerShape(8.dp)), Alignment.Center) { Icon(Glyph.Side, 20.dp, Color(0xC2EBFFFD), bold = 1.75f) }
            }
            Txt(if (view.page == 0) "FreeFerry" else menu[view.page].first, 16.sp, Modifier.padding(start = maxOf(fold + 45.dp, if (onWindows) side + 24.dp else 0.dp)), weight = 630)
        }
        Toast(said.takeIf { overlay == null }, Modifier.align(Alignment.BottomCenter).padding(start = side, bottom = 24.dp))
        Scaled(.93f) { Sheets(overlay, host, shift.tint, true, 0.dp, { said = it }, { overlay = it }) { overlay = null } }
    }
}

/** 触屏版的字和按钮给手指用，鼠标指着时小一号更合适。 */
@Composable
private fun Scaled(scale: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale), content)
}

@Composable
private fun Sidebar(host: Host, view: DeskView, source: Source?, tint: Color, modifier: Modifier, show: (Overlay) -> Unit) = Box(modifier.width(SIDE).fillMaxHeight().drawBehind {
    drawRect(Brush.verticalGradient(listOf(Color(0x7D142727), Color(0xBA0E1D20))))
    drawRect(Brush.linearGradient(0f to Color(0x1BCEE8E5), .48f to Color(0x128DACC0), 1f to Color(0x123B4E5D), end = Offset(size.width, size.height)))
    drawLine(Color(0x69051517), Offset(size.width - .5f, 0f), Offset(size.width - .5f, size.height), 1.dp.toPx())
    drawLine(Color(0x0EF5FFFF), Offset(size.width + .5.dp.toPx(), 0f), Offset(size.width + .5.dp.toPx(), size.height), 1.dp.toPx())
}) {
    Column(Modifier.padding(start = 13.dp, end = 13.dp, top = 74.dp), Arrangement.spacedBy(6.dp)) {
        menu.forEachIndexed { i, (name, glyph) ->
            val on = i == view.page
            Press({ view.page = i }, Modifier.fillMaxWidth().height(40.dp), shrink = .975f) { lit ->
                val shape = RoundedCornerShape(11.dp)
                val back = if (on) Brush.linearGradient(listOf(Color(0x31A4F8D8), Color(0x1FAAFBDD))) else Brush.linearGradient(List(2) { Color.White.copy(alpha = if (lit) .06f else 0f) })
                Row(Modifier.fillMaxSize().background(back, shape).then(if (on) Modifier.rimmed() else Modifier).padding(horizontal = 15.dp), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
                    Icon(glyph, 19.dp, if (on) tint else Color(0xFFBDE4D9), if (glyph == Glyph.Gear) Modifier.badge(host, tint) else Modifier)
                    Txt(name, 15.sp, color = if (on) White else Color(0xDFEDFAF8), weight = if (on) 590 else 500)
                }
            }
        }
    }
    if (source != null) Plan(source, tint, Modifier.align(Alignment.BottomStart)) { show(Overlay.Manage(source.id)) }
}

private fun Modifier.rimmed() = drawBehind {
    val w = 1.dp.toPx()
    drawRoundRect(Color(0x16CEFFF0), Offset(w, w) / 2f, androidx.compose.ui.geometry.Size(size.width - w, size.height - w), androidx.compose.ui.geometry.CornerRadius(11.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(w))
}

/** 左下角：正在用的那份订阅还剩多少。 */
@Composable
private fun Plan(source: Source, tint: Color, modifier: Modifier, onClick: () -> Unit) = Column(modifier.fillMaxWidth().clickable(null, null, onClick = onClick).padding(horizontal = 28.dp, vertical = 26.dp)) {
    val quota = source.quota
    val left = quota?.let(::leftOf); val end = quota?.let(::endOf); val rest = quota?.rest()
    Txt(nameOf(source), 15.sp, weight = 590)
    Txt(if (source.problem != null) wordsOf(source) else left ?: "${source.nodeCount} 个节点", 13.sp, Modifier.padding(top = 4.dp), Soft, lines = 2)
    if (rest != null) Box(Modifier.padding(top = 9.dp).fillMaxWidth().height(4.dp).background(Color(0x1FFFFFFF), CircleShape)) {
        Box(Modifier.fillMaxWidth(rest).fillMaxHeight().background(tint, CircleShape))
    }
    if (end != null) Txt(end, 13.sp, Modifier.padding(top = 8.dp), Soft)
}
