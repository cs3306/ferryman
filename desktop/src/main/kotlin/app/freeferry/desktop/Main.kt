package app.freeferry.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.freeferry.core.Build
import app.freeferry.core.DesktopFerry
import app.freeferry.core.FerryState
import app.freeferry.core.isWindows
import app.freeferry.core.importRequest
import app.freeferry.ui.Host
import app.freeferry.ui.WithFonts
import app.freeferry.ui.desk.DeskApp
import app.freeferry.ui.desk.DeskView
import java.awt.Desktop
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.Graphics

fun main(args: Array<String>) {
    val shell = if (isWindows) WindowsShell() else MacShell()
    val background = "--background" in args
    val host = Host(DesktopFerry, Build.version, { DesktopFerry.kernelVersion }, DesktopFerry::toggle, ::clipboard, pickFile = ::pick)
    val view = DeskView()
    val shown = mutableStateOf(false)
    // 开着又从图标点进来，也要叫到最前面
    val calls = mutableIntStateOf(0)
    fun arrive(words: Array<String>) {
        if ("--background" in words) return
        words.firstNotNullOfOrNull(::importRequest)?.let { host.request = it }
        shown.value = true
        calls.intValue++
    }
    fun quit() = runBlocking { DesktopFerry.shutdown() }
    if (!shell.claim(args, ::arrive, ::quit)) exitProcess(0)
    arrive(args)
    DesktopFerry.windowOpen = { shown.value }
    // 升级完重新打开的，照升级前的样子来，不看「登录后自动连接」
    val loaded = DesktopFerry.init(shell.core, shell.home, Build.version, shell.app, background && "--updated" !in args, "--connect" in args)
    application(exitProcessOnExit = true) {
        val state by DesktopFerry.state.collectAsState()
        val open = state !is FerryState.Closed && state !is FerryState.Broken
        var visible by shown
        val acts = remember { Acts({ arrive(emptyArray()) }, { visible = false; shell.closed() }, { quit(); exitApplication() }).also { DesktopFerry.leave = { EventQueue.invokeLater(it.quit) } } }
        // 订阅还没读出来就亮窗口，会先闪一下「还没有订阅」
        var ready by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { withTimeoutOrNull(3_000) { loaded.join() }; ready = true }
        // Windows 把窗口四周看不见的边也算进大小里
        val place = rememberWindowState(width = if (isWindows) 1108.dp else 1092.dp, height = if (isWindows) 696.dp else 688.dp, position = WindowPosition(Alignment.Center))
        LaunchedEffect(visible) { if (!visible) letGo(shell) }
        // 字体和装字体的地方都放在窗口外面，不然每开一次窗就多装一份
        val fonts = remember { createFontFamilyResolver() }
        WithFonts { with(shell) {
            Corner(host, open, acts)
            if (visible && ready) Window(acts.close, place, title = "FreeFerry", onPreviewKeyEvent = { key(it, view, acts) }) {
                LaunchedEffect(Unit) { window.minimumSize = Dimension(960, 620) }
                LaunchedEffect(calls.intValue) {
                    place.isMinimized = false
                    window.toFront()
                    Desktop.getDesktop().run { if (isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) requestForeground(true) }
                }
                Frame(view, place.placement == WindowPlacement.Fullscreen, acts) { bar ->
                    CompositionLocalProvider(LocalFontFamilyResolver provides fonts) { DeskApp(host, view, bar.lights, bar.modifier, bar.drag) }
                }
            }
        } }
    }
}

/** 关窗后只剩一个小图标，把画面占的内存还给系统。 */
private suspend fun letGo(shell: Shell) = withContext(Dispatchers.IO) {
    delay(2_000)
    shell.forget()
    // 先回收窗口，等它名下的图片放完，再收一遍
    repeat(2) { System.gc(); delay(1_000) }
    Graphics.purgeAllCaches()
    shell.trim()
}

private suspend fun clipboard(): String? = withContext(Dispatchers.IO) {
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String }.getOrNull()
}

private suspend fun pick(): String? {
    val dialog = FileDialog(null as Frame?, "导入文件", FileDialog.LOAD).apply { isVisible = true }
    val file = dialog.files.firstOrNull() ?: return null
    // 多读一点就行，超没超由后端判断
    return withContext(Dispatchers.IO) { runCatching { file.inputStream().use { String(it.readNBytes(17 shl 20)) } }.getOrNull() }
}
