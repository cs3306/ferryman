package app.freeferry.ui.touch

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.Delay
import app.freeferry.core.Ferry
import app.freeferry.core.Node
import app.freeferry.ui.Flag
import app.freeferry.ui.Glyph
import app.freeferry.ui.Gold
import app.freeferry.ui.Group
import app.freeferry.ui.Icon
import app.freeferry.ui.Latency
import app.freeferry.ui.Ring
import app.freeferry.ui.Soft
import app.freeferry.ui.Tick
import app.freeferry.ui.Txt
import app.freeferry.ui.glass
import app.freeferry.ui.groupsOf
import app.freeferry.ui.rememberTests
import app.freeferry.ui.slice
import app.freeferry.ui.topLine

@Composable
internal fun NodesPage(ferry: Ferry, tint: Color, wide: Boolean, room: PaddingValues, tell: (String) -> Unit) {
    val nodes by ferry.nodes.collectAsState()
    val sources by ferry.sources.collectAsState()
    val settings by ferry.settings.collectAsState()
    val delays by ferry.delays.collectAsState()
    val current by ferry.current.collectAsState()
    val tests = rememberTests(ferry)
    val find = rememberTextFieldState()
    var byDelay by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    // 电脑上没有长按的习惯，指着哪行就把星星亮出来
    val mouse = ferry.desk != null
    val key = find.text.toString().trim()
    val groups = remember(nodes, sources, settings.favorites, key, if (byDelay) delays else null) { groupsOf(nodes, sources, settings.favorites, key, delays.takeIf { byDelay }) }
    Column(Modifier.fillMaxSize().padding(top = room.calculateTopPadding())) {
        Row(Modifier.fillMaxWidth().height(if (wide) 54.dp else 48.dp), Arrangement.spacedBy(9.dp)) {
            Field(find, "搜索节点", Glyph.Search, Modifier.weight(1f).fillMaxHeight(), if (wide) 17.sp else 15.sp)
            Press({ byDelay = !byDelay; tell(if (byDelay) "按延迟排序" else "按订阅顺序排列") }, Modifier.size(if (wide) 54.dp else 48.dp).glass(27.dp, tint.takeIf { byDelay })) {
                Icon(Glyph.Sort, 19.dp, if (byDelay) tint else Soft, Modifier.align(Alignment.Center), 2f)
            }
            Press(tests::delays, Modifier.fillMaxHeight().width(if (wide) 146.dp else 115.dp).glass(27.dp, tint)) {
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    Icon(Glyph.Ping, 19.dp, tint, bold = 2.05f)
                    Txt(if (tests.delaying) "停止" else "延迟测试", if (wide) 17.sp else 15.sp, color = tint, weight = 540)
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(top = if (wide) 18.dp else 10.dp), contentPadding = PaddingValues(top = 4.dp, bottom = room.calculateBottomPadding())) {
            if (key.isEmpty()) item("auto") {
                Auto(nodes.find { it.id == current }, current?.let(delays::get), settings.choice == null, tint, wide) { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); ferry.choose(null) }
            }
            for (group in groups) {
                item("title-${group.key}") { Title(group, wide) }
                itemsIndexed(group.nodes, { _, node -> "${group.key}/${node.id}" }, { _, _ -> 1 }) { i, node ->
                    val on = node.id == current
                    val flip = { val like = node.id !in settings.favorites; ferry.setFavorite(node.id, like); tell(if (like) "已收藏" else "已取消收藏") }
                    Press(
                        { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); ferry.choose(node.id) }, Modifier.fillMaxWidth().slice(22.dp, i == 0, i == group.nodes.lastIndex), shrink = .99f,
                        onLong = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); flip() },
                    ) { lit ->
                        Line(node, delays[node.id], on, node.id in settings.favorites, tint, wide, lit, i > 0 && !on && group.nodes[i - 1].id != current, flip.takeIf { mouse })
                    }
                }
            }
            if (groups.isEmpty()) item("none") {
                Txt(if (key.isEmpty()) "暂无节点" else "没有匹配的节点", 15.sp, Modifier.fillMaxWidth().padding(top = 60.dp), Soft, align = TextAlign.Center)
            }
            else if (key.isEmpty() && !mouse) item("tip") { Txt("长按节点可收藏", 13.sp, Modifier.fillMaxWidth().padding(top = 16.dp), Soft.copy(alpha = .5f), align = TextAlign.Center) }
        }
    }
}

@Composable
private fun Auto(now: Node?, delay: Delay?, on: Boolean, tint: Color, wide: Boolean, onClick: () -> Unit) =
    Press(onClick, Modifier.fillMaxWidth().height(if (wide) 82.dp else 68.dp).glass(22.dp, tint.takeIf { on }), shrink = .985f) {
        Row(Modifier.fillMaxSize().padding(horizontal = if (wide) 23.dp else 16.dp), Arrangement.spacedBy(if (wide) 15.dp else 12.dp), Alignment.CenterVertically) {
            val side = if (wide) 45.dp else 36.dp
            Box(Modifier.size(side).background(tint.copy(alpha = .16f), CircleShape), Alignment.Center) { Icon(Glyph.Spark, side * .6f, tint, bold = 1.9f) }
            Column(Modifier.weight(1f)) {
                Txt("自动选择", if (wide) 20.sp else 17.sp, weight = 590)
                val note = if (!on || now == null) "自动使用延迟最低的节点" else "当前 ${now.name}" + if (delay is Delay.Ms) "，${delay.value} ms" else ""
                Txt(note, if (wide) 15.sp else 13.sp, Modifier.padding(top = 2.dp), Soft)
            }
            if (on) Tick(if (wide) 25.dp else 22.dp, tint, Color(0xFF0C372D)) else Ring(if (wide) 25.dp else 22.dp, Color(0x65E4FFFC))
        }
    }

@Composable
private fun Title(group: Group, wide: Boolean) = Row(Modifier.fillMaxWidth().height(if (wide) 60.dp else 50.dp).padding(horizontal = 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    Txt(group.title, if (wide) 21.sp else 18.sp, Modifier.weight(1f), weight = 630)
    if (group.note != null) Txt(group.note, if (wide) 15.sp else 13.sp, color = Soft)
}

@Composable
private fun Line(node: Node, delay: Delay?, on: Boolean, liked: Boolean, tint: Color, wide: Boolean, lit: Boolean, divided: Boolean, flip: (() -> Unit)?) {
    val side = if (wide) 23.dp else 16.dp; val gap = if (wide) 15.dp else 12.dp; val flag = if (wide) 31.dp else 29.dp
    val wash = if (on) Brush.horizontalGradient(listOf(tint.copy(alpha = .15f), tint.copy(alpha = .05f))) else Brush.horizontalGradient(List(2) { Color.White.copy(alpha = if (lit) .05f else 0f) })
    Row(Modifier.fillMaxWidth().height(50.dp).drawBehind { drawRect(wash) }.topLine(side + gap + flag, side, divided).padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
        Flag(node.region, flag, Soft)
        Row(Modifier.weight(1f).padding(horizontal = gap), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            Txt(node.name, if (wide) 18.sp else 16.5.sp, Modifier.weight(1f, false), weight = if (on) 630 else 500)
            if (flip != null && (lit || liked)) Press(flip, Modifier.size(24.dp), shrink = .8f) { over -> Icon(Glyph.Star, 14.dp, if (liked) Gold else Soft.copy(alpha = if (over) .8f else .4f), Modifier.align(Alignment.Center), 0f) }
            else if (liked) Icon(Glyph.Star, 14.dp, Gold, bold = 0f)
            if (on) Row(Modifier.background(tint.copy(alpha = .12f), CircleShape).padding(start = 6.dp, end = 9.dp, top = 2.dp, bottom = 2.dp), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
                Icon(Glyph.Check, 13.dp, tint, bold = 2.8f); Txt("当前", if (wide) 13.sp else 12.sp, color = tint, weight = 540)
            }
        }
        Latency(delay, tint, if (wide) 21.sp else 18.sp, 13.sp, if (wide) 2.45.dp else 2.05.dp)
    }
}
