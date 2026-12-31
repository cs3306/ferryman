package app.freeferry.ui.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.ui.Host
import app.freeferry.ui.Soft
import app.freeferry.ui.Txt
import app.freeferry.ui.moodOf
import app.freeferry.ui.shifting
import app.freeferry.ui.touch.Press
import app.freeferry.ui.titleOf

/** 连同四周的阴影一共这么大。 */
val CORNER_MENU = DpSize(252.dp, 200.dp)

/** Windows 右下角图标的菜单。 */
@Composable
fun CornerMenu(host: Host, open: Boolean, show: () -> Unit, quit: () -> Unit, done: () -> Unit) {
    val state by host.ferry.state.collectAsState()
    val nodes by host.ferry.nodes.collectAsState()
    val current by host.ferry.current.collectAsState()
    val tint = shifting(moodOf(state)).tint
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.size(CORNER_MENU).padding(16.dp).shadow(12.dp, shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF18302F), Color(0xFF0F2022))), shape).border(1.dp, Color(0x24D6FFF4), shape).padding(6.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 12.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(tint, CircleShape))
            Txt(titleOf(state), 14.sp, weight = 590)
            if (open) nodes.find { it.id == current }?.let { Txt(it.name, 13.sp, Modifier.weight(1f), Soft) }
        }
        Line()
        Pick(if (open) "断开" else "连接") { done(); host.toggle() }
        Pick("打开 FreeFerry") { done(); show() }
        Line()
        Pick("退出") { done(); quit() }
    }
}

@Composable
private fun Line() = Box(Modifier.padding(horizontal = 10.dp, vertical = 3.dp).fillMaxWidth().height(1.dp).background(Color(0x17E4FFFA)))

@Composable
private fun Pick(text: String, onClick: () -> Unit) = Press(onClick, Modifier.fillMaxWidth().height(32.dp), shrink = 1f) { lit ->
    Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = if (lit) .08f else 0f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp), Alignment.CenterStart) { Txt(text, 14.sp) }
}
