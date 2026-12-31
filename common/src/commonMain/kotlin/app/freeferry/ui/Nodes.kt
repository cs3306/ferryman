package app.freeferry.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.freeferry.core.Delay
import app.freeferry.core.Ferry
import app.freeferry.core.Node
import app.freeferry.core.Source
import app.freeferry.core.regionsLike
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 列表里的一段：收藏，或者一份订阅。 */
internal class Group(val key: String, val title: String, val note: String?, val nodes: List<Node>)

internal fun groupsOf(nodes: List<Node>, sources: List<Source>, favorites: Set<String>, find: String, delays: Map<String, Delay>?): List<Group> {
    val places = regionsLike(find)
    val shown = nodes.filter { it.matches(find) || it.region in places }.let { list ->
        if (delays == null) list else list.sortedBy { when (val d = delays[it.id]) { is Delay.Ms -> d.value; Delay.Timeout, Delay.Refused -> Int.MAX_VALUE; else -> Int.MAX_VALUE - 1 } }
    }
    val bySource = shown.groupBy { it.sourceId }
    val liked = shown.filter { it.id in favorites }
    return listOfNotNull(liked.takeIf { it.isNotEmpty() }?.let { Group("favorite", "收藏", null, it) }) +
        sources.mapNotNull { s -> bySource[s.id]?.let { Group(s.id, nameOf(s), wordsOf(s.quota), it) } }
}

private fun Node.matches(find: String) = find.isEmpty() || name.contains(find, true) || protocol.contains(find, true)

/** 要等一会儿的两种测试。离开页面就停，不在后台偷着跑流量。 */
class Tests internal constructor(private val scope: CoroutineScope, private val ferry: Ferry) {
    private var delay by mutableStateOf<Job?>(null)
    private var band by mutableStateOf<Job?>(null)
    val delaying get() = delay != null
    val banding get() = band != null

    fun delays() { delay = flip(delay, { delay }, { delay = it }) { ferry.testDelays() } }
    fun band() { band = flip(band, { band }, { band = it }) { ferry.testBand() } }

    private fun flip(old: Job?, now: () -> Job?, set: (Job?) -> Unit, work: suspend () -> Unit): Job? {
        if (old != null) { old.cancel(); return null }
        val job = scope.launch { work() }
        job.invokeOnCompletion { scope.launch { if (now() === job) set(null) } }
        return job
    }
}

@Composable
internal fun rememberTests(ferry: Ferry): Tests {
    val scope = rememberCoroutineScope()
    return remember { Tests(scope, ferry) }
}

/** 延迟和信号格。电视上焦点落在白底上，字色由外面给。 */
@Composable
internal fun Latency(delay: Delay?, tint: Color, big: TextUnit, unit: TextUnit, bar: Dp, ink: Color = White, soft: Color = Soft) = Row(verticalAlignment = Alignment.CenterVertically) {
    val on = strength(delay)
    when (delay) {
        is Delay.Ms -> Row {
            Txt("${counted(delay.value.toFloat(), 600).roundToInt()}", big, Modifier.alignByBaseline(), ink, 540, spacing = -.036f)
            Txt("ms", unit, Modifier.padding(start = 5.dp).alignByBaseline(), soft)
        }
        Delay.Timeout, Delay.Refused -> Txt(if (delay == Delay.Timeout) "超时" else "不可用", big * .86f, color = if (ink == White) Alarm else Color(0xFFB3423A), weight = 500)
        Delay.Testing -> Txt("测试中", unit, color = soft)
        null -> Txt("—", big, color = soft)
    }
    Bars(on, if (on > 2) tint else ink.copy(alpha = .84f), ink.copy(alpha = .2f), bar, Modifier.padding(start = 9.dp))
}
