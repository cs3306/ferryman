package app.freeferry.desktop

import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Tray
import app.freeferry.ui.Host
import app.freeferry.ui.desk.DeskView
import java.awt.Desktop
import java.awt.desktop.AppReopenedListener
import java.io.File

internal class MacShell : Shell {
    // 打包后是 …/FreeFerry.app/Contents/MacOS/FreeFerry，内核在它旁边。gradlew :desktop:run 时没有这个值
    private val launcher = System.getProperty("jpackage.app-path")?.let(::File)
    override val core = launcher?.resolveSibling("freeferry-core") ?: File(System.getProperty("freeferry.core"))
    override val app = generateSequence(launcher ?: core) { it.parentFile }.firstOrNull { it.extension == "app" } ?: core
    override val home = File(System.getProperty("user.home"), "Library/Application Support/FreeFerry")

    init {
        System.setProperty("apple.awt.application.name", "FreeFerry")
        System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
        // 菜单栏图标交给系统按深浅色上色
        System.setProperty("apple.awt.enableTemplateImages", "true")
    }

    override fun claim(args: Array<String>, arrive: (Array<String>) -> Unit, quit: () -> Unit): Boolean {
        Desktop.getDesktop().run {
            setOpenURIHandler { arrive(arrayOf(it.uri.toString())) }
            setQuitHandler { _, response -> quit(); response.performQuit() }
            setAboutHandler(null)
            addAppEventListener(AppReopenedListener { arrive(emptyArray()) })
        }
        return true
    }

    @Composable
    override fun ApplicationScope.Corner(host: Host, open: Boolean, acts: Acts) =
        Tray(remember(open) { Boat(open) }, tooltip = "FreeFerry", onAction = acts.show) {
            Item(if (open) "断开" else "连接") { host.toggle() }
            Item("打开 FreeFerry", onClick = acts.show)
            Separator()
            Item("退出 FreeFerry", onClick = acts.quit)
        }

    @Composable
    override fun FrameWindowScope.Frame(view: DeskView, full: Boolean, acts: Acts, content: @Composable (Bar) -> Unit) {
        LaunchedEffect(Unit) {
            window.rootPane.run {
                putClientProperty("apple.awt.fullWindowContent", true)
                putClientProperty("apple.awt.transparentTitleBar", true)
                putClientProperty("apple.awt.windowTitleVisible", false)
            }
        }
        LaunchedEffect(full) { AppKit.tallTitleBar(!full) }
        MenuBar {
            Menu("显示") {
                Item("连接", shortcut = KeyShortcut(Key.One, meta = true)) { view.page = 0 }
                Item("节点", shortcut = KeyShortcut(Key.Two, meta = true)) { view.page = 1 }
                Item("分流", shortcut = KeyShortcut(Key.Three, meta = true)) { view.page = 2 }
                Item("设置", shortcut = KeyShortcut(Key.Comma, meta = true)) { view.page = 3 }
                Separator()
                Item(if (view.side) "隐藏边栏" else "显示边栏", shortcut = KeyShortcut(Key.S, meta = true, ctrl = true)) { view.side = !view.side }
                Item("关闭窗口", shortcut = KeyShortcut(Key.W, meta = true), onClick = acts.close)
            }
        }
        // 顶上这条能拖动窗口，按钮在它上面，照样能点
        content(Bar(if (full) 17.dp else 92.dp) { WindowDraggableArea(it) })
    }

    override fun forget() {
        // AWT 一直记着鼠标最后停过的窗口，关了也不放，图面和图片就都跟着留下
        runCatching { Class.forName("sun.lwawt.LWWindowPeer").getDeclaredField("lastCommonMouseEventPeer").apply { isAccessible = true }.set(null, null) }
    }

    override fun trim() = AppKit.trim()
}

/** 菜单栏上的纸船，没连接时淡一些。 */
private class Boat(private val open: Boolean) : Painter() {
    override val intrinsicSize = Size(22f, 22f)
    override fun DrawScope.onDraw() = scale(size.width / 24f, Offset.Zero) {
        for ((path, deep) in listOf(Paper.sailLeft to 1f, Paper.hullLeft to 1f, Paper.sailRight to .6f, Paper.hullRight to .6f)) drawPath(path, Color.Black, if (open) deep else deep / 2)
    }
}
