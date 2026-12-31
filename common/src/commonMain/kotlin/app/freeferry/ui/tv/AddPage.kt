package app.freeferry.ui.tv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.AddResult
import app.freeferry.ui.Alarm
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Light
import app.freeferry.ui.PhoneDesk
import app.freeferry.ui.Soft
import app.freeferry.ui.Txt
import app.freeferry.ui.glass
import app.freeferry.ui.wordsOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val steps = listOf("手机连上同一个 Wi-Fi，扫描二维码", "在打开的网页里粘贴订阅链接", "点「发送」，电视自动添加")

/** 左边二维码，右边三步。不想用手机就用遥控器打字。 */
@Composable
internal fun AddPage(host: Host, first: FocusRequester, done: (String) -> Unit) = Box(Modifier.fillMaxSize()) {
    var typing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    /** 加好了返回 null。 */
    suspend fun add(input: String): String? {
        busy = true; wrong = null
        val result = host.ferry.add(input)
        busy = false
        val said = wordsOf(result)
        if (result is AddResult.Failed) { wrong = said; return said }
        // 等一下再离开这一页，手机那边要先收到「成了」
        scope.launch { delay(700); done(said) }
        return null
    }
    if (typing) Typing(first, busy, wrong, ::add) else Column(Modifier.offset(479.dp, 105.dp).width(421.dp)) {
        Txt("添加订阅", 31.sp, weight = 630, spacing = .015f)
        Column(Modifier.padding(top = 33.dp), Arrangement.spacedBy(27.dp)) {
            steps.forEachIndexed { i, step ->
                Row(Modifier.height(36.5.dp), Arrangement.spacedBy(15.dp), Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).glass(16.dp), Alignment.Center) { Txt("${i + 1}", 16.sp, weight = 590) }
                    Txt(step, 18.sp)
                }
            }
        }
        Button("用遥控器输入", Modifier.padding(top = 49.dp).width(196.dp), first, Glyph.Remote) { typing = true; wrong = null }
    }
    if (!typing) Column(Modifier.offset(102.dp, 104.5.dp).width(292.5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        var round by remember { mutableIntStateOf(0) }
        var code by remember { mutableStateOf<PhoneDesk.Code?>(null) }
        var offline by remember { mutableStateOf(host.phone == null) }
        LaunchedEffect(round) {
            code = withContext(Dispatchers.Default) { host.phone?.open({ round++ }) { withContext(Dispatchers.Main) { add(it) } } }
            offline = code == null
        }
        DisposableEffect(Unit) { onDispose { host.phone?.close() } }
        Box(Modifier.size(292.5.dp).then(if (offline) Modifier.glass(26.dp) else Modifier.background(Color.White, RoundedCornerShape(26.dp))), Alignment.Center) {
            code?.let { Code(it) }
            if (offline) Txt("没有连接到局域网\n请用遥控器输入", 16.sp, color = Soft, align = TextAlign.Center, lines = 2)
        }
        if (!offline) Row(Modifier.padding(top = 17.dp).height(26.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Light(if (wrong != null) Alarm else Color(0xFFE4E9F2), 6.dp)
            Txt(if (busy) "正在添加" else wrong ?: "等待手机连接", 14.5.sp, color = if (wrong != null) Alarm else Color(0xD9F0F3FA))
        }
    }
}

@Composable
private fun Code(code: PhoneDesk.Code) = Canvas(Modifier.fillMaxSize().padding(12.dp)) {
    // 一格取整数像素，边缘才利落，手机才好认
    val cell = (size.width / code.size).toInt().coerceAtLeast(1).toFloat()
    val inset = (size.width - cell * code.size) / 2
    for (y in 0 until code.size) for (x in 0 until code.size) if (code[x, y]) drawRect(Color(0xFF0D1117), Offset(inset + x * cell, inset + y * cell), Size(cell, cell))
}

@Composable
private fun Typing(first: FocusRequester, busy: Boolean, wrong: String?, add: suspend (String) -> String?) = Column(Modifier.offset(180.dp, 105.dp).width(600.dp)) {
    val scope = rememberCoroutineScope()
    val link = rememberTextFieldState()
    fun send() { val text = link.text.toString(); if (!busy && text.isNotBlank()) scope.launch { add(text) } }
    LaunchedEffect(Unit) { first.requestFocus() }
    Txt("输入订阅链接", 31.sp, weight = 630, spacing = .015f)
    Field(link, "按确认键开始输入", Glyph.Link, Modifier.padding(top = 28.dp).fillMaxWidth().height(52.dp), first, 16.sp, ImeAction.Done, ::send)
    Txt(wrong ?: "支持通用链接、Clash、sing-box", 13.5.sp, Modifier.padding(start = 16.dp, top = 12.dp), if (wrong != null) Alarm else Soft)
    Button(if (busy) "正在添加" else "添加", Modifier.padding(top = 26.dp).width(196.dp), enabled = !busy, onClick = ::send)
}
