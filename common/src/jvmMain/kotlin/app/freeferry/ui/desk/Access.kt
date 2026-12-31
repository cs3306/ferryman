package app.freeferry.ui.desk

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.freeferry.core.Ferry
import app.freeferry.core.FerryState
import app.freeferry.core.Problem
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Switch
import app.freeferry.ui.touch.Entry
import app.freeferry.ui.wordsOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 连接页上只放正在用的那一种接入方式。 */
@Composable
internal fun Access(host: Host, tint: Color, tell: (String) -> Unit) {
    val settings by host.ferry.settings.collectAsState()
    if (settings.tunnel) Tunnel(host, tint, false, tell) else SystemProxy(host.ferry, tint)
}

@Composable
internal fun SystemProxy(ferry: Ferry, tint: Color) {
    val desk = ferry.desk ?: return
    val settings by ferry.settings.collectAsState()
    val problem by desk.problem.collectAsState()
    val idle = settings.tunnel
    val note = if (idle) "增强模式开启时无需使用" else problem?.let(::wordsOf) ?: "浏览器和大多数应用"
    Entry(Glyph.Globe, "系统代理", tint, note, warn = !idle && problem != null, end = {
        Box(Modifier.alpha(if (idle) .4f else 1f)) { Switch(settings.systemProxy && !idle, 39.dp) }
    }) { if (!idle) desk.setSystemProxy(!settings.systemProxy) }
}

/** 增强模式的开关。 */
@Composable
internal fun Tunnel(host: Host, tint: Color, divided: Boolean, tell: (String) -> Unit) {
    val ferry = host.ferry
    val desk = ferry.desk ?: return
    val settings by ferry.settings.collectAsState()
    val helper by desk.helper.collectAsState()
    val ask = rememberAsk(tell)
    // 开着但组件没了也按关着显示，再点一下就是重装
    val on = settings.tunnel && helper
    val note = when {
        helper -> "接管所有应用的流量，无需逐个设置"
        ask.busy -> "等待系统授权"
        else -> "接管所有应用的流量，首次开启需输入开机密码"
    }
    Entry(Glyph.Layers, "增强模式", tint, note, divided, end = { Switch(on, 39.dp) }) {
        ask({ desk.setTunnel(!on) }) { if (ferry.state.value == FerryState.Broken(Problem.NoTunnel)) host.toggle() }
    }
}

/** 组件装着又没在用时才有。 */
@Composable
internal fun RemoveHelper(host: Host, tint: Color, tell: (String) -> Unit) {
    val desk = host.ferry.desk ?: return
    val settings by host.ferry.settings.collectAsState()
    val helper by desk.helper.collectAsState()
    val ask = rememberAsk(tell)
    if (helper && !settings.tunnel) Entry(Glyph.Trash, "移除系统组件", tint, "增强模式专用，移除需输入开机密码", true, end = {}) { ask(desk::removeHelper) { tell("已移除") } }
}

/** 会弹密码框的操作：等着的时候再点没用，没成就说原因。 */
private class Ask(private val scope: CoroutineScope, private val tell: (String) -> Unit) {
    var busy by mutableStateOf(false)
        private set

    operator fun invoke(change: suspend () -> Problem?, done: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val problem = try { change() } finally { busy = false }
            if (problem == null) done() else tell(wordsOf(problem))
        }
    }
}

@Composable
private fun rememberAsk(tell: (String) -> Unit): Ask {
    val scope = rememberCoroutineScope()
    return remember { Ask(scope, tell) }
}
