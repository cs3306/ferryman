package app.freeferry.ui.touch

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.Ferry
import app.freeferry.core.FerryState
import app.freeferry.core.Node
import app.freeferry.ui.Amount
import app.freeferry.ui.Flag
import app.freeferry.ui.Glyph
import app.freeferry.ui.Icon
import app.freeferry.ui.Latency
import app.freeferry.ui.Orb
import app.freeferry.ui.Shift
import app.freeferry.ui.Soft
import app.freeferry.ui.SpeedChart
import app.freeferry.ui.Traffic
import app.freeferry.ui.Txt
import app.freeferry.ui.Upward
import app.freeferry.ui.counted
import app.freeferry.ui.cureOf
import app.freeferry.ui.glass
import app.freeferry.ui.glyph
import app.freeferry.ui.lasted
import app.freeferry.ui.minutesSince
import app.freeferry.ui.rate
import app.freeferry.ui.titleOf
import app.freeferry.ui.volume
import app.freeferry.ui.wordsOf

/** 球和下面那行提示。一份订阅都没有时球只是摆着，按它等于去添加。 */
@Composable
internal fun Ball(state: FerryState, traffic: Traffic, shift: Shift, side: Dp, empty: Boolean, note: TextUnit, hint: TextUnit, room: Dp, tap: String = "轻点", press: () -> Unit) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    val haptic = LocalHapticFeedback.current
    Box(Modifier.size(side)) {
        Orb(state, traffic.now, shift, side)
        // 只有球本身能按，四角的空白不算
        Box(Modifier.align(Alignment.Center).size(side * .8f).clip(CircleShape).clickable(null, null) { haptic.performHapticFeedback(HapticFeedbackType.Confirm); press() })
        val open = state as? FerryState.Open
        Txt(titleOf(state), (side.value * if (open != null) .108f else .1f).sp, Modifier.align(Alignment.Center).offset(y = if (open != null) side * .018f else 0.dp), weight = 590, spacing = .035f)
        if (open != null) Row(Modifier.align(Alignment.TopCenter).offset(y = side * .622f), Arrangement.spacedBy(8.dp)) {
            Txt("连接时长", note, color = Color(0xE6EFFFFE))
            Txt(lasted(minutesSince(open.since)), note, weight = 540)
        }
    }
    if (!empty) Box(Modifier.height(room), Alignment.Center) {
        Txt(
            when (state) {
                is FerryState.Open -> "${tap}断开"
                FerryState.Opening -> "${tap}取消"
                is FerryState.Retrying -> "第 ${state.attempt} 次"
                is FerryState.Broken -> "${wordsOf(state.problem)}，$tap${cureOf(state)?.action ?: "重试"}"
                FerryState.Closed -> "${tap}连接"
            }, hint, color = Color(0xCFE3F7F0),
        )
    }
}

/** 一份订阅都没有时，屏幕上只剩这一件事可做。 */
@Composable
internal fun Welcome(modifier: Modifier, tap: String = "轻点", add: () -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Txt("还没有订阅", 23.sp, weight = 630)
    Txt("添加后，${tap}圆球即可连接", 15.sp, Modifier.padding(top = 8.dp), Soft)
    Primary("添加订阅", Modifier.padding(top = 36.dp).width(303.dp), Glyph.Plus, onClick = add)
}

@Composable
internal fun Current(ferry: Ferry, node: Node?, state: FerryState, tint: Color, wide: Boolean, modifier: Modifier = Modifier, go: () -> Unit) = Column(modifier) {
    val exit by ferry.exitIp.collectAsState()
    val delays by ferry.delays.collectAsState()
    Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp).padding(bottom = if (wide) 14.dp else 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Txt("当前节点", if (wide) 21.sp else 18.sp, weight = 630)
        val size = if (wide) 15.sp else 13.sp
        Row(Modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(Glyph.Globe, if (wide) 17.dp else 15.dp, Soft, bold = 1.6f)
            Txt("出口 IP", size, color = Soft)
            Txt(exit ?: "—", size, weight = 540)
        }
    }
    Press(go, Modifier.fillMaxWidth().height(if (wide) 84.dp else 68.dp).glass(22.dp, tint.takeIf { state is FerryState.Open }), shrink = .985f) {
        Row(Modifier.fillMaxSize().padding(horizontal = if (wide) 22.dp else 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Flag(node?.region, if (wide) 46.dp else 38.dp, Soft)
            Txt(node?.name ?: "—", if (wide) 21.sp else 19.sp, Modifier.weight(1f), weight = 590)
            Latency(node?.let { delays[it.id] }, tint, if (wide) 26.sp else 24.sp, 13.sp, if (wide) 2.6.dp else 2.35.dp)
            Icon(Glyph.Next, 17.dp, Soft, bold = 2.25f)
        }
    }
}

@Composable
internal fun Flow(ferry: Ferry, state: FerryState, traffic: Traffic, tint: Color, wide: Boolean, tall: Dp, modifier: Modifier = Modifier) {
    val open = state is FerryState.Open
    val used by ferry.usedToday.collectAsState()
    val inset = if (wide) 26.dp else 18.dp
    Column(modifier.fillMaxWidth().height(tall).glass(22.dp).padding(top = if (wide) 22.dp else 15.dp, bottom = if (wide) 17.dp else 13.dp)) {
        Row(Modifier.padding(horizontal = inset)) {
            Stat(Glyph.Down, "下载", rate(counted(traffic.now.down.toFloat(), 500)), tint, wide, Modifier.weight(34.5f), false)
            Stat(Glyph.Up, "上传", rate(counted(traffic.now.up.toFloat(), 500)), if (open) Upward else tint, wide, Modifier.weight(34.5f))
            Stat(Glyph.Data, "今日流量", volume(counted(used.toFloat())), Color(0xFFD3E3DE), wide, Modifier.weight(31f))
        }
        SpeedChart(traffic.history, open, tint, inset, 2.2.dp, Modifier.padding(top = if (wide) 18.dp else 10.dp).fillMaxWidth().weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal = inset).padding(top = 7.dp), Arrangement.SpaceBetween) {
            val size = if (wide) 14.sp else 12.5.sp
            Txt("1 分钟前", size, color = Soft); Txt("现在", size, color = Soft)
        }
    }
}

@Composable
private fun Stat(glyph: Glyph, label: String, amount: Amount, tint: Color, wide: Boolean, modifier: Modifier, divided: Boolean = true) = Row(modifier) {
    if (divided) Spacer(Modifier.padding(top = 4.dp, end = if (wide) 22.dp else 15.dp).width(.8.dp).height(if (wide) 62.dp else 48.dp).drawBehind { drawRect(Color(0x21E2FFFA)) })
    Column {
        Row(Modifier, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            Icon(glyph, if (wide) 18.dp else 15.5.dp, tint, bold = if (glyph == Glyph.Data) 3.2f else 2.2f)
            Txt(label, if (wide) 16.sp else 14.sp, weight = 500)
        }
        Row {
            Txt(amount.number, if (wide) 36.sp else 27.sp, Modifier.alignByBaseline(), weight = 540, spacing = -.036f)
            Txt(amount.unit, if (wide) 14.5.sp else 12.5.sp, Modifier.padding(start = 4.dp).alignByBaseline(), Soft)
        }
    }
}
