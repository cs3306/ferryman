package app.freeferry.ui.touch

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Icon
import app.freeferry.ui.Mood
import app.freeferry.ui.OnBack
import app.freeferry.ui.Remind
import app.freeferry.ui.Scene
import app.freeferry.ui.Shift
import app.freeferry.ui.Toast
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.backdrop
import app.freeferry.ui.badge
import app.freeferry.ui.cureOf
import app.freeferry.ui.glass
import app.freeferry.ui.glyph
import app.freeferry.ui.moodOf
import app.freeferry.ui.rememberTraffic
import app.freeferry.ui.shifting
import kotlinx.coroutines.delay

/** 有富余就把内容往下放一点，不顶着头。 */
private val Upper = Arrangement.aligned(BiasAlignment.Vertical(-.3f))
private val tabs = listOf("连接" to Glyph.Power, "节点" to Glyph.Globe, "分流" to Glyph.Grid, "设置" to Glyph.Gear)

/** 手机和平板。窄屏一次一页；宽屏左边一直是球，右边换页。先按效果图的尺寸（393 或 1280 × 800）定好比例，屏大屏小都一个样。 */
@Composable
fun TouchApp(host: Host) {
    val ferry = host.ferry
    val state by ferry.state.collectAsState()
    val nodes by ferry.nodes.collectAsState()
    val sources by ferry.sources.collectAsState()
    val current by ferry.current.collectAsState()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    val shift = shifting(moodOf(state))
    val latest by rememberUpdatedState(shift)
    val traffic = rememberTraffic(ferry, state)
    val empty = sources.isEmpty()
    LaunchedEffect(host.request) { host.request?.let { overlay = Overlay.Import(it); host.request = null } }
    LaunchedEffect(said) { if (said != null) { delay(2_600); said = null } }
    Remind(host, remindIn(overlay)) { overlay = Overlay.Upgrade }
    OnBack(overlay != null || page != 0) { if (overlay != null) overlay = null else page = 0 }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight * 1.15f && maxWidth >= 840.dp && maxHeight >= 520.dp
        val scale = if (wide) minOf(maxWidth / 1280.dp, maxHeight / 800.dp) else (maxWidth / 393.dp).coerceIn(.8f, 1.42f)
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale.coerceAtMost(1.1f))) {
            val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val top = with(LocalDensity.current) { bars.getTop(this).toDp() }
            val bottom = with(LocalDensity.current) { bars.getBottom(this).toDp() }
            val tall = maxHeight / scale
            val press = { val cure = cureOf(state); if (empty) overlay = Overlay.Add else if (cure != null) page = cure.page else host.toggle() }
            Box(Modifier.fillMaxSize().backdrop({ latest }, if (wide) Scene.Wide else if (page == 0) Scene.Phone else Scene.Page)) {
                val nav = if (wide) 0.dp else maxOf(14.dp, bottom + 8.dp)
                val head = maxOf(if (wide) 44.dp else 22.dp, top + 12.dp)
                val room = if (wide) PaddingValues(top = head, bottom = maxOf(28.dp, bottom + 12.dp)) else PaddingValues(top = head, bottom = nav + 62.dp + 20.dp)
                if (wide) Box(Modifier.padding(start = 44.dp, top = head).width(514.dp).fillMaxHeight(), Alignment.Center) { Ball(state, traffic, shift, 514.dp, empty, 19.sp, 19.sp, 48.dp, press = press) }
                AnimatedContent(
                    page, (if (wide) Modifier.align(Alignment.TopEnd).padding(end = 42.dp).width(636.dp) else Modifier.padding(horizontal = 18.dp)).fillMaxHeight(),
                    { (fadeIn(tween(200, 40)) + scaleIn(tween(240), .985f)) togetherWith fadeOut(tween(110)) }, label = "page",
                ) {
                    when (it) {
                        0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(room), if (wide) Arrangement.Center else Upper, Alignment.CenterHorizontally) {
                            // 屏幕矮就先把球缩小，尽量一屏放完
                            val left = tall - room.calculateTopPadding() - room.calculateBottomPadding()
                            if (!wide) Ball(state, traffic, shift, if (empty) (left - 290.dp).coerceIn(230.dp, 359.dp) else (left - 336.dp).coerceIn(230.dp, 340.dp), empty, 14.sp, 15.sp, 34.dp, press = press)
                            if (empty) Welcome(Modifier.padding(top = if (wide) 0.dp else 34.dp)) { overlay = Overlay.Add }
                            else {
                                Current(ferry, nodes.find { n -> n.id == current }, state, shift.tint, wide, Modifier.padding(top = if (wide) 0.dp else 8.dp)) { page = 1 }
                                Flow(ferry, state, traffic, shift.tint, wide, if (wide) 300.dp else (186.dp + left - 676.dp).coerceIn(186.dp, 280.dp), Modifier.padding(top = if (wide) 22.dp else 14.dp))
                            }
                        }
                        1 -> NodesPage(ferry, shift.tint, wide, room) { said = it }
                        2 -> RoutePage(host, shift.tint, wide, room)
                        else -> SettingsPage(host, shift.tint, wide, room) { overlay = it }
                    }
                }
                val ground = shift.mix(Mood::edge)
                if (!wide) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(nav + 100.dp).drawBehind {
                    drawRect(Brush.verticalGradient(0f to ground.copy(alpha = 0f), .55f to ground.copy(alpha = .9f), 1f to ground))
                })
                Menu(host, page, wide, shift, if (wide) Modifier.padding(start = 42.dp, top = head).width(462.dp).height(60.dp) else Modifier.align(Alignment.BottomCenter).padding(horizontal = 18.dp).padding(bottom = nav).fillMaxWidth().height(62.dp)) { page = it }
                Toast(said.takeIf { overlay == null }, Modifier.align(Alignment.BottomCenter).padding(bottom = room.calculateBottomPadding() + 6.dp))
                Sheets(overlay, host, shift.tint, wide, bottom, { said = it }, { overlay = it }) { overlay = null }
            }
        }
    }
}

@Composable
private fun Menu(host: Host, page: Int, wide: Boolean, shift: Shift, modifier: Modifier, go: (Int) -> Unit) {
    val spot by animateFloatAsState(page.toFloat(), spring(.8f, 480f), label = "tab")
    // 手机上菜单浮在内容上，垫一层不透明的，字才看得清
    val under = lerp(shift.mix(Mood::edge), Color.White, .1f)
    Row(modifier.then(if (wide) Modifier else Modifier.background(under, CircleShape)).glass(33.dp).padding(6.dp).drawBehind {
        val w = size.width / tabs.size; val r = CornerRadius(size.height / 2)
        drawRoundRect(Brush.verticalGradient(listOf(Color(0x3DFFFFFF), Color(0x29FFFFFF))), Offset(w * spot, 0f), Size(w, size.height), r)
    }) {
        tabs.forEachIndexed { i, (name, glyph) ->
            Press({ go(i) }, Modifier.weight(1f).fillMaxHeight(), shrink = .94f) {
                val ink = if (i == page) White else Color(0xD1F2FFFC)
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(if (wide) 9.dp else 6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    Icon(glyph, if (wide) 20.dp else 19.dp, ink, if (glyph == Glyph.Gear) Modifier.badge(host, shift.tint) else Modifier)
                    Txt(name, if (wide) 18.sp else 15.sp, color = ink, weight = if (i == page) 630 else 500)
                }
            }
        }
    }
}
