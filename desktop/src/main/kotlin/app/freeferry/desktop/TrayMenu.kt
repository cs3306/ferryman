package app.freeferry.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.window.Window
import app.freeferry.ui.Host
import app.freeferry.ui.desk.CORNER_MENU
import app.freeferry.ui.desk.CornerMenu
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Toolkit
import java.awt.Window.Type
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/** 系统自带的菜单又小又旧，自己画一个。点到别处就收起来。 */
@Composable
internal fun TrayMenu(at: Point, host: Host, open: Boolean, acts: Acts, done: () -> Unit) = Window(
    visible = true,
    onPreviewKeyEvent = { event -> (event.key == Key.Escape).also { if (it) done() } },
    create = {
        ComposeWindow().apply {
            type = Type.UTILITY // 不在任务栏上占一格
            isUndecorated = true
            isTransparent = true
            isResizable = false
            isAlwaysOnTop = true
            setSize(CORNER_MENU.width.value.toInt(), CORNER_MENU.height.value.toInt())
            location = above(at, width, height)
            addWindowFocusListener(object : WindowAdapter() { override fun windowLostFocus(e: WindowEvent) = done() })
            addWindowListener(object : WindowAdapter() { override fun windowOpened(e: WindowEvent) { toFront() } })
        }
    },
    dispose = ComposeWindow::dispose,
) { CornerMenu(host, open, acts.show, acts.quit, done) }

/** 贴着鼠标往左上展开，不盖住任务栏。 */
private fun above(at: Point, width: Int, height: Int): Point {
    val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration }.find { at in it.bounds } ?: return at
    val edge = Toolkit.getDefaultToolkit().getScreenInsets(screen)
    val area = screen.bounds.run { java.awt.Rectangle(x + edge.left, y + edge.top, this.width - edge.left - edge.right, this.height - edge.top - edge.bottom) }
    return Point((at.x - width + 28).coerceIn(area.x, area.x + area.width - width), (at.y - height + 10).coerceIn(area.y, area.y + area.height - height))
}
