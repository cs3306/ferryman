package app.freeferry.ui.tv

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.FerryState
import app.freeferry.ui.Amount
import app.freeferry.ui.Flag
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Icon
import app.freeferry.ui.Ink
import app.freeferry.ui.InkSoft
import app.freeferry.ui.Latency
import app.freeferry.ui.Orb
import app.freeferry.ui.Shift
import app.freeferry.ui.Soft
import app.freeferry.ui.SpeedChart
import app.freeferry.ui.Traffic
import app.freeferry.ui.Txt
import app.freeferry.ui.Upward
import app.freeferry.ui.White
import app.freeferry.ui.counted
import app.freeferry.ui.cureOf
import app.freeferry.ui.glyph
import app.freeferry.ui.lasted
import app.freeferry.ui.minutesSince
import app.freeferry.ui.rate
import app.freeferry.ui.titleOf
import app.freeferry.ui.volume
import app.freeferry.ui.wordsOf

@Composable
internal fun ConnectPage(host: Host, state: FerryState, traffic: Traffic, shift: Shift, first: FocusRequester, empty: Boolean, add: () -> Unit, go: (Int) -> Unit) = Box(Modifier.fillMaxSize()) {
    val open = state as? FerryState.Open
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.offset(93.dp, if (empty) 113.dp else 83.dp).size(294.dp).then(if (empty) Modifier else Modifier.focusRequester(first)).onFocusChanged { focused = it.isFocused }
            .clickable(null, null, !empty) { cureOf(state)?.let { go(it.page) } ?: host.toggle() },
    ) {
        Orb(state, traffic.now, shift, 294.dp, focused)
        Txt(titleOf(state), if (open != null) 34.sp else 29.5.sp, Modifier.align(Alignment.Center).offset(y = if (open != null) 5.dp else 0.dp), weight = 590, spacing = .035f)
        if (open != null) Row(Modifier.align(Alignment.TopCenter).offset(y = 181.dp), Arrangement.spacedBy(7.dp)) {
            Txt("连接时长", 12.5.sp, color = Color(0xE0EEFFFE))
            Txt(lasted(minutesSince(open.since)), 12.5.sp, weight = 540)
        }
    }
    if (empty) {
        Column(Modifier.offset(478.dp, 184.dp).width(434.dp)) {
            Txt("还没有订阅", 31.sp, weight = 630)
            Txt("添加后，按圆球即可连接", 16.sp, Modifier.padding(top = 10.dp, bottom = 30.dp), Soft)
            Button("添加订阅", Modifier.width(196.dp), first, Glyph.Plus, onClick = add)
        }
        return@Box
    }
    Hint(state, focused, Modifier.offset(40.dp, 383.dp).width(400.dp).height(24.dp))
    val all by host.ferry.nodes.collectAsState()
    val delays by host.ferry.delays.collectAsState()
    val current by host.ferry.current.collectAsState()
    val exit by host.ferry.exitIp.collectAsState()
    val used by host.ferry.usedToday.collectAsState()
    val node = all.find { it.id == current }
    Row(Modifier.offset(478.dp, 118.dp).width(434.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Txt("当前节点", 18.sp, weight = 630)
        Row(Modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(Glyph.Globe, 13.5.dp, Soft, bold = 1.6f)
            Txt("出口 IP", 12.5.sp, color = Soft)
            Txt(exit ?: "—", 12.5.sp, weight = 540)
        }
    }
    Tile({ go(1) }, Modifier.offset(478.dp, 156.dp).size(434.dp, 80.dp), lit = shift.tint.takeIf { open != null }) { on ->
        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            val ink = if (on) Ink else White; val soft = if (on) InkSoft else Soft
            Flag(node?.region, 40.dp, soft)
            Txt(node?.name ?: "—", 20.sp, Modifier.weight(1f), ink, 630)
            Latency(node?.let { delays[it.id] }, if (on) Deep else shift.tint, 24.sp, 12.sp, 2.2.dp, ink, soft)
            Icon(Glyph.Next, 14.dp, soft, bold = 2.3f)
        }
    }
    Row(Modifier.offset(478.dp, 274.dp).width(434.dp)) {
        Stat(Glyph.Down, "下载", rate(counted(traffic.now.down.toFloat(), 500)), shift.tint, Modifier.weight(35.5f), false)
        Stat(Glyph.Up, "上传", rate(counted(traffic.now.up.toFloat(), 500)), if (open != null) Upward else shift.tint, Modifier.weight(34f))
        Stat(Glyph.Data, "今日流量", volume(counted(used.toFloat())), Color(0xFFD3E3DE), Modifier.weight(30.5f))
    }
    SpeedChart(traffic.history, open != null, shift.tint, 48.dp, 2.dp, Modifier.align(Alignment.BottomStart).padding(bottom = 49.dp).fillMaxWidth().height(74.dp))
    Row(Modifier.align(Alignment.BottomStart).padding(start = 48.dp, end = 48.dp, bottom = 22.dp).fillMaxWidth(), Arrangement.SpaceBetween) {
        Txt("1 分钟前", 12.sp, color = Soft); Txt("现在", 12.sp, color = Soft)
    }
}

@Composable
private fun Hint(state: FerryState, focused: Boolean, modifier: Modifier) = Row(modifier, Arrangement.Center, Alignment.CenterVertically) {
    val action = when (state) { is FerryState.Open -> "断开"; is FerryState.Broken -> cureOf(state)?.action ?: "重试"; FerryState.Closed -> "连接"; else -> "取消" }
    val why = when (state) { is FerryState.Retrying -> "第 ${state.attempt} 次"; is FerryState.Broken -> wordsOf(state.problem); else -> null }
    if (why != null) Txt(why + if (focused) "，" else "", 13.5.sp, color = Soft)
    if (focused) {
        Txt("按", 13.5.sp, color = Soft)
        Txt("确认", 12.5.sp, Modifier.padding(horizontal = 4.dp).border(.9.dp, Color(0x8CFFFFFF), RoundedCornerShape(6.dp)).padding(horizontal = 6.5.dp, vertical = 1.dp), weight = 540)
        Txt("键$action", 13.5.sp, color = Soft)
    }
}

@Composable
private fun Stat(glyph: Glyph, label: String, amount: Amount, tint: Color, modifier: Modifier, divided: Boolean = true) = Row(modifier) {
    if (divided) Spacer(Modifier.padding(top = 5.dp, end = 24.dp).width(.5.dp).height(50.dp).drawBehind { drawRect(Color(0x27EFFFFF)) })
    Column {
        Row(Modifier, Arrangement.spacedBy(5.5.dp), Alignment.CenterVertically) { Icon(glyph, 14.5.dp, tint, bold = if (glyph == Glyph.Data) 3.2f else 2.2f); Txt(label, 13.5.sp, weight = 500) }
        Row {
            Txt(amount.number, 33.sp, Modifier.alignByBaseline(), weight = 540, spacing = -.036f)
            Txt(amount.unit, 12.5.sp, Modifier.padding(start = 5.dp).alignByBaseline(), Soft)
        }
    }
}
