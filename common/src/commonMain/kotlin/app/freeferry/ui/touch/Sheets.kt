package app.freeferry.ui.touch

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.AddResult
import app.freeferry.core.ImportRequest
import app.freeferry.core.Update
import app.freeferry.res.Res
import app.freeferry.ui.Alarm
import app.freeferry.ui.Dial
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Icon
import app.freeferry.ui.Notes
import app.freeferry.ui.Panel
import app.freeferry.ui.Progress
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Txt
import app.freeferry.ui.card
import app.freeferry.ui.glass
import app.freeferry.ui.glyph
import app.freeferry.ui.installing
import app.freeferry.ui.kernelOf
import app.freeferry.ui.nameOf
import app.freeferry.ui.release
import app.freeferry.ui.rememberTests
import app.freeferry.ui.rim
import app.freeferry.ui.titleOf
import app.freeferry.ui.topLine
import app.freeferry.ui.update
import app.freeferry.ui.volume
import app.freeferry.ui.wordsOf
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 从下面升起来的那一层放什么。 */
internal sealed interface Overlay {
    data object Add : Overlay
    class Import(val request: ImportRequest) : Overlay
    data class Manage(val sourceId: String) : Overlay
    data object Bandwidth : Overlay
    data object About : Overlay
    data object Upgrade : Overlay
}

/** 手机上从底部升起，往下拖就收；宽屏上居中浮出。 */
@Composable
internal fun Sheets(overlay: Overlay?, host: Host, tint: Color, wide: Boolean, bottom: Dp, tell: (String) -> Unit, show: (Overlay) -> Unit, close: () -> Unit) {
    var last by remember { mutableStateOf(overlay) }
    if (overlay != null) last = overlay
    val t by animateFloatAsState(if (overlay != null) 1f else 0f, spring(.92f, 380f), label = "sheet")
    val held = last ?: return
    if (overlay == null && t < .004f) { last = null; return }
    val drag = remember(held) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    LaunchedEffect(overlay == null) { if (overlay == null) focus.clearFocus() }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = t.coerceIn(0f, 1f) }.background(Color(0xA604060A)).clickable(null, null, onClick = close))
        val shape = if (wide) RoundedCornerShape(34.dp) else RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp)
        val place = if (wide) Modifier.align(Alignment.Center).imePadding().width(460.dp).graphicsLayer { alpha = t.coerceIn(0f, 1f); scaleX = .94f + .06f * t; scaleY = scaleX }
        else Modifier.align(Alignment.BottomCenter).fillMaxWidth().graphicsLayer { translationY = (1f - t) * size.height }.offset { IntOffset(0, drag.value.roundToInt()) }
        Column(place.clip(shape).background(Panel).drawBehind { rim(34.dp.toPx(), null, 0f, size.height + if (wide) 0f else 80.dp.toPx()) }.clickable(null, null) { focus.clearFocus() }) {
            val pull = rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } }
            Box(
                Modifier.fillMaxWidth().height(if (wide) 78.dp else 90.dp).then(if (wide) Modifier else Modifier.draggable(pull, Orientation.Vertical, onDragStopped = { v -> if (drag.value > 90.dp.value * 2 || v > 1400) close() else drag.animateTo(0f, tween(200)) })),
            ) {
                if (!wide) Box(Modifier.align(Alignment.TopCenter).padding(top = 10.dp).size(38.dp, 5.dp).background(Color(0x53E4E8F0), CircleShape))
                Txt(titleOf(held, host), 22.sp, Modifier.align(Alignment.Center).offset(y = 6.dp).padding(horizontal = 70.dp), weight = 630)
                Press(close, Modifier.align(Alignment.CenterEnd).offset(y = 6.dp).padding(end = 16.dp).size(48.dp)) {
                    Box(Modifier.align(Alignment.Center).size(32.dp).background(Color(0x19FFFFFF), CircleShape), Alignment.Center) { Icon(Glyph.Close, 19.dp, Color(0xE3F4F6FB), bold = 2.4f) }
                }
            }
            Column(Modifier.weight(1f, false).fillMaxWidth().then(if (wide) Modifier else Modifier.imePadding()).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = maxOf(24.dp, bottom + 14.dp))) {
                when (held) {
                    Overlay.Add -> Adding(host, tint, tell, close)
                    is Overlay.Import -> Importing(host, held.request, tell, close)
                    is Overlay.Manage -> Managing(host, held.sourceId, tint, tell, close)
                    Overlay.Bandwidth -> Bandwidth(host)
                    Overlay.About -> About(host, tint, show)
                    Overlay.Upgrade -> Upgrading(host, tint, close)
                }
            }
        }
    }
}

@Composable
private fun titleOf(overlay: Overlay, host: Host): String = when (overlay) {
    Overlay.Add, is Overlay.Import -> "添加订阅"
    is Overlay.Manage -> host.ferry.sources.collectAsState().value.find { it.id == overlay.sourceId }?.let(::nameOf).orEmpty()
    Overlay.Bandwidth -> "带宽测试"
    Overlay.About -> "FreeFerry"
    Overlay.Upgrade -> titleOf(host.update())
}

@Composable
private fun ColumnScope.Adding(host: Host, tint: Color, tell: (String) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val link = rememberTextFieldState()
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    fun add(input: String?) {
        if (input.isNullOrBlank() || busy) return
        busy = true; wrong = null
        // 整份正文不往输入框里塞，太长会卡
        if (input.length < 2000) link.setTextAndPlaceCursorAtEnd(input.trim())
        scope.launch {
            val result = host.ferry.add(input)
            busy = false
            if (result is AddResult.Failed) wrong = wordsOf(result) else { tell(wordsOf(result)); close() }
        }
    }
    Field(link, "粘贴订阅链接", Glyph.Link, Modifier.fillMaxWidth().heightIn(min = 62.dp, max = 96.dp).height(62.dp), 16.sp, 18.dp, action = ImeAction.Done) { add(link.text.toString()) }
    Txt(wrong ?: "支持通用链接、Clash、sing-box", 13.5.sp, Modifier.padding(start = 6.dp, top = 11.dp, bottom = 16.dp), if (wrong != null) Alarm else Soft, lines = 2)
    // 横屏时键盘占掉半屏，先收起这几项，把「添加」让出来
    val density = LocalDensity.current
    val keys = WindowInsets.ime.getBottom(density)
    val cramped = keys > 0 && LocalWindowInfo.current.containerSize.height - keys < with(density) { 560.dp.roundToPx() }
    AnimatedVisibility(!cramped) {
        Column(Modifier.card(21.dp)) {
            Source(Glyph.Paste, "从剪贴板粘贴", false) { scope.launch { val text = host.paste(); if (text.isNullOrBlank()) wrong = "剪贴板是空的，请先复制订阅链接" else add(text) } }
            host.scan?.let { scan -> Source(Glyph.Scan, "扫描二维码", true) { scope.launch { add(scan()) } } }
            host.pickFile?.let { pick -> Source(Glyph.Folder, "导入文件", true) { scope.launch { add(pick()) } } }
        }
    }
    Primary(if (busy) "正在添加" else "添加", Modifier.padding(top = 24.dp).fillMaxWidth(), enabled = !busy && link.text.isNotBlank()) { add(link.text.toString()) }
}

@Composable
private fun Source(glyph: Glyph, title: String, divided: Boolean, onClick: () -> Unit) = Press(onClick, Modifier.fillMaxWidth().height(58.dp).topLine(54.dp, 18.dp, divided), shrink = .985f) {
    Row(Modifier.fillMaxSize().padding(horizontal = 17.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Icon(glyph, 23.dp, Color(0xFFE3E9F5)); Txt(title, 16.5.sp, Modifier.weight(1f), weight = 500)
        if (divided) Icon(Glyph.Next, 15.dp, Soft, bold = 2.3f)
    }
}

/** 网页发起的导入，先把来路亮出来，用户点了才加。 */
@Composable
private fun ColumnScope.Importing(host: Host, request: ImportRequest, tell: (String) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val site = remember(request) { request.input.substringAfter("://", "").substringBefore('/').substringAfterLast('@').takeIf { request.input.startsWith("http") } }
    Column(Modifier.fillMaxWidth().glass(21.dp).padding(18.dp)) {
        Txt(request.name ?: if (site != null) "新订阅" else "节点链接", 18.sp, weight = 590)
        Txt(if (site != null) "来自 $site" else "单个节点", 14.sp, Modifier.padding(top = 4.dp), Soft)
    }
    Txt(wrong ?: "请确认这是你自己的订阅", 13.5.sp, Modifier.padding(start = 6.dp, top = 12.dp), if (wrong != null) Alarm else Soft, lines = 2)
    Primary(if (busy) "正在添加" else "添加", Modifier.padding(top = 24.dp).fillMaxWidth(), enabled = !busy) {
        busy = true; wrong = null
        scope.launch {
            val result = host.ferry.add(request.input, request.name)
            busy = false
            if (result is AddResult.Failed) wrong = wordsOf(result) else { tell(wordsOf(result)); close() }
        }
    }
}

@Composable
private fun ColumnScope.Managing(host: Host, id: String, tint: Color, tell: (String) -> Unit, close: () -> Unit) {
    val sources by host.ferry.sources.collectAsState()
    val source = sources.find { it.id == id } ?: return
    val scope = rememberCoroutineScope()
    val name = rememberTextFieldState(nameOf(source))
    var sure by remember { mutableStateOf(false) }
    Field(name, "名称", Glyph.Pen, Modifier.fillMaxWidth().height(58.dp), 16.sp, 18.dp, action = ImeAction.Done) {
        val next = name.text.toString().trim()
        if (next.isNotEmpty() && next != nameOf(source)) { host.ferry.rename(id, next); tell("已改名") }
    }
    Txt(listOfNotNull(wordsOf(source), wordsOf(source.quota), if (source.skipped > 0) "${source.skipped} 个节点暂不支持" else null).joinToString("\n"), 13.5.sp, Modifier.padding(start = 6.dp, top = 11.dp, bottom = 16.dp), if (source.problem != null && !source.updating) Alarm else Soft, lines = 4)
    Column(Modifier.card(21.dp)) {
        if (source.updatable) Entry(Glyph.Update, if (source.updating) "正在更新" else "更新订阅", tint, end = {}) {
            if (!source.updating) scope.launch { tell(host.ferry.update(id)?.let(::wordsOf) ?: "已更新") }
        }
        Entry(Glyph.Trash, if (sure) "再点一次确认删除" else "删除订阅", Alarm, divided = source.updatable, end = {}) {
            if (sure) { host.ferry.remove(id); tell("已删除"); close() } else sure = true
        }
    }
}

@Composable
private fun ColumnScope.Bandwidth(host: Host) {
    val tests = rememberTests(host.ferry)
    val band by host.ferry.band.collectAsState()
    val nodes by host.ferry.nodes.collectAsState()
    val current by host.ferry.current.collectAsState()
    Dial(band, 268.dp, 54.sp, Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp))
    Txt(nodes.find { it.id == current }?.name ?: "暂无节点", 17.sp, Modifier.fillMaxWidth().padding(top = 20.dp), weight = 590, align = TextAlign.Center)
    Txt("测试约消耗几十 MB 流量", 13.5.sp, Modifier.fillMaxWidth().padding(top = 4.dp), Soft, align = TextAlign.Center)
    Primary(if (tests.banding) "停止" else "开始测试", Modifier.padding(top = 24.dp).fillMaxWidth(), enabled = current != null, onClick = tests::band)
}

/** 平时等一秒多再弹；在「关于」里自己查到的马上打开；手头正忙就先不弹。 */
internal fun remindIn(overlay: Overlay?): Long? = when (overlay) { null -> 1_200; Overlay.About -> 0; else -> null }

@Composable
private fun ColumnScope.About(host: Host, tint: Color, show: (Overlay) -> Unit) {
    val text by produceState("") { value = Res.readBytes("files/licenses.txt").decodeToString() }
    Txt("${host.version}\n${host.kernel()}", 14.sp, Modifier.fillMaxWidth(), Soft, align = TextAlign.Center, lines = 3)
    host.ferry.updates?.let { updates ->
        val update = host.update()
        val auto by updates.auto.collectAsState()
        Column(Modifier.padding(top = 18.dp).card(21.dp)) {
            Entry(Glyph.Update, "检查更新", tint, end = { Txt(wordsOf(update), 14.sp, color = if (update?.release != null) tint else Soft) }) {
                if (update?.release != null) show(Overlay.Upgrade) else updates.check()
            }
            Entry(Glyph.Spark, "自动检查更新", tint, divided = true, end = { Switch(auto, if (host.ferry.desk != null) 39.dp else 50.dp) }) { updates.setAuto(!auto) }
        }
    }
    Box(Modifier.padding(top = 18.dp).fillMaxWidth().heightIn(max = 300.dp).glass(21.dp).verticalScroll(rememberScrollState()).padding(18.dp)) {
        Txt(text, 13.sp, color = Soft, lines = Int.MAX_VALUE)
    }
}

@Composable
private fun ColumnScope.Upgrading(host: Host, tint: Color, close: () -> Unit) {
    val updates = host.ferry.updates ?: return
    val update = host.update()
    val release = update?.release ?: return
    Txt(release.version, 48.sp, Modifier.fillMaxWidth(), weight = 630, align = TextAlign.Center)
    Txt("当前 ${host.version}，下载约 ${volume(release.bytes.toFloat()).run { "$number $unit" }}", 14.sp, Modifier.fillMaxWidth().padding(top = 2.dp), Soft, align = TextAlign.Center)
    Column(Modifier.padding(top = 20.dp).fillMaxWidth().glass(21.dp).padding(start = 18.dp, end = 18.dp, top = 17.dp, bottom = 15.dp)) {
        Notes(release, 15.5.sp, tint)
        Txt(kernelOf(release, host.kernel()), 13.sp, Modifier.padding(top = 3.dp), Soft, lines = 2)
    }
    when (update) {
        is Update.Loading, is Update.Installing -> {
            Progress((update as? Update.Loading)?.progress ?: 1f, tint, Modifier.padding(top = 26.dp).fillMaxWidth())
            Row(Modifier.padding(top = 12.dp, bottom = 6.dp).fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(if (update is Update.Loading) "${(update.progress * 100).toInt()}%，下载时可以正常使用" else host.installing, 14.sp, Modifier.weight(1f), Soft)
                if (update is Update.Loading) Press(updates::cancel) { Txt("取消", 15.sp, Modifier.padding(horizontal = 8.dp, vertical = 9.dp), tint, 590) }
            }
        }
        else -> {
            if (update is Update.Failed) Txt(wordsOf(update.reason), 14.sp, Modifier.padding(top = 16.dp).fillMaxWidth(), Alarm, align = TextAlign.Center, lines = 2)
            Primary(if (update is Update.Failed) "重试" else "更新", Modifier.padding(top = if (update is Update.Failed) 16.dp else 24.dp).fillMaxWidth(), onClick = updates::install)
            Press(close, Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp)) { Txt("以后再说", 15.sp, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), Soft, 540) }
        }
    }
}
