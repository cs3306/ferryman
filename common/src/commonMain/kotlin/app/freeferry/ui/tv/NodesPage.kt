package app.freeferry.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.Delay
import app.freeferry.core.Ferry
import app.freeferry.core.Node
import app.freeferry.ui.Flag
import app.freeferry.ui.Glyph
import app.freeferry.ui.Gold
import app.freeferry.ui.Icon
import app.freeferry.ui.Ink
import app.freeferry.ui.InkSoft
import app.freeferry.ui.Latency
import app.freeferry.ui.Ring
import app.freeferry.ui.Soft
import app.freeferry.ui.Tick
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.groupsOf
import app.freeferry.ui.rememberTests

@Composable
internal fun NodesPage(ferry: Ferry, tint: Color, first: FocusRequester, atMenu: Boolean, tell: (String) -> Unit) {
    val nodes by ferry.nodes.collectAsState()
    val sources by ferry.sources.collectAsState()
    val settings by ferry.settings.collectAsState()
    val delays by ferry.delays.collectAsState()
    val current by ferry.current.collectAsState()
    val tests = rememberTests(ferry)
    val find = rememberTextFieldState()
    val list = rememberLazyGridState()
    // 回到菜单时列表也回到顶，再往下走才接得上
    LaunchedEffect(atMenu) { if (atMenu) list.scrollToItem(0) }
    val key = find.text.toString().trim()
    val groups = remember(nodes, sources, settings.favorites, key) { groupsOf(nodes, sources, settings.favorites, key, null) }
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize().padding(top = 77.dp), list, PaddingValues(48.dp, 14.dp, 48.dp, 34.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.5.dp),
    ) {
        item("auto") {
            val on = settings.choice == null
            val now = nodes.find { it.id == current }
            Tile({ ferry.choose(null) }, Modifier.height(59.dp), first, lit = tint.takeIf { on }, grow = 1.016f) { focused ->
                Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                    val ink = if (focused) Ink else White; val mark = if (focused) Deep else tint
                    Box(Modifier.size(35.dp).background(mark.copy(alpha = .16f), CircleShape), Alignment.Center) { Icon(Glyph.Spark, 21.dp, mark, bold = 1.9f) }
                    Column(Modifier.weight(1f)) {
                        Txt("自动选择", 16.5.sp, color = ink, weight = 590)
                        val delay = current?.let(delays::get)
                        Txt(if (!on || now == null) "自动使用延迟最低的节点" else "当前 ${now.name}" + if (delay is Delay.Ms) "，${delay.value} ms" else "", 12.5.sp, color = if (focused) InkSoft else Soft)
                    }
                    if (on) Tick(19.5.dp, mark, if (focused) White else Color(0xFF0C372D)) else Ring(19.5.dp, if (focused) Color(0x400A201C) else Color(0x55E4FFFC))
                }
            }
        }
        item("tools") {
            Row(Modifier.height(59.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Field(find, "搜索节点", Glyph.Search, Modifier.weight(1f).height(43.dp))
                Tile(tests::delays, Modifier.size(137.dp, 43.dp), lit = tint, radius = 22.dp) { focused ->
                    val ink = if (focused) Ink else tint
                    Row(Modifier.fillMaxSize(), Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                        Icon(Glyph.Ping, 18.dp, ink, bold = 2f); Txt(if (tests.delaying) "停止" else "延迟测试", 14.sp, color = ink, weight = 540)
                    }
                }
            }
        }
        for (group in groups) {
            item("title-${group.key}", { GridItemSpan(2) }) {
                Row(Modifier.fillMaxWidth().height(43.dp).padding(start = 2.dp, end = 2.dp, top = 6.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                    Txt(group.title, 18.sp, Modifier.weight(1f), weight = 630)
                    if (group.note != null) Txt(group.note, 12.5.sp, color = Soft)
                }
            }
            items(group.nodes, { "${group.key}/${it.id}" }, contentType = { 1 }) { node ->
                Card(node, delays[node.id], node.id == current, node.id in settings.favorites, tint, { ferry.choose(node.id) }) {
                    val like = node.id !in settings.favorites
                    ferry.setFavorite(node.id, like); tell(if (like) "已收藏" else "已取消收藏")
                }
            }
        }
        item("tip", { GridItemSpan(2) }) {
            Txt(if (nodes.isEmpty()) "暂无节点" else if (groups.isEmpty()) "没有匹配的节点" else "长按确认键可收藏节点", 12.5.sp, Modifier.fillMaxWidth().padding(top = 8.dp), Soft.copy(alpha = .55f), align = TextAlign.Center)
        }
    }
}

@Composable
private fun Card(node: Node, delay: Delay?, on: Boolean, liked: Boolean, tint: Color, pick: () -> Unit, like: () -> Unit) =
    Tile(pick, Modifier.height(53.5.dp), lit = tint.takeIf { on }, grow = 1.016f, onLong = like) { focused ->
        val ink = if (focused) Ink else White; val soft = if (focused) InkSoft else Soft; val mark = if (focused) Deep else tint
        Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Flag(node.region, 28.dp, soft)
            Row(Modifier.weight(1f), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                Txt(node.name, 16.sp, Modifier.weight(1f, false), ink, if (on || focused) 630 else 500)
                if (liked) Icon(Glyph.Star, 14.dp, if (focused) Color(0xFFD99A1C) else Gold, bold = 0f)
                if (on) Row(Modifier.background(mark.copy(alpha = .12f), CircleShape).padding(start = 6.dp, end = 8.dp, top = 2.dp, bottom = 2.dp), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
                    Icon(Glyph.Check, 11.5.dp, mark, bold = 2.8f); Txt("当前", 12.sp, color = mark, weight = 540)
                }
            }
            Latency(delay, mark, 19.sp, 12.sp, 1.88.dp, ink, soft)
        }
    }
