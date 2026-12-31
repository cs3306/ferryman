package app.freeferry.desktop

import app.freeferry.core.function
import app.freeferry.core.systemDll
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

/** AWT 没给开关的几件事，直接跟 Windows 说。没成也不碍事，结果都不看。 */
internal object WinKit {
    private const val DARK = 20
    private const val BORDER = 34
    private val attribute by lazy { Arena.global().systemDll("dwmapi.dll").function("DwmSetWindowAttribute", ADDRESS, JAVA_INT, ADDRESS, JAVA_INT) }

    /** 窗口的边和阴影用深色的。Windows 10 没有边框颜色这一项，会不理它。 */
    fun dress(window: Long) {
        for ((what, value) in listOf(DARK to 1, BORDER to 0x3A352B)) runCatching { // 颜色是蓝绿红的次序
            Arena.ofConfined().use { attribute.invokeWithArguments(MemorySegment.ofAddress(window), what, it.allocateFrom(JAVA_INT, value), 4) }
        }
    }

    /** 跟开始菜单快捷方式上的身份一致，通知和任务栏才写 FreeFerry，不写启动程序自己的描述。 */
    fun introduce() {
        runCatching { Arena.ofConfined().use { it.systemDll("shell32.dll").function("SetCurrentProcessExplicitAppUserModelID", ADDRESS).invokeWithArguments(it.allocateFrom("FreeFerry", Charsets.UTF_16LE)) } }
    }

    fun letOthersComeForward() {
        runCatching { Arena.ofConfined().use { it.systemDll("user32.dll").function("AllowSetForegroundWindow", JAVA_INT).invokeWithArguments(-1) } }
    }

    /** 关窗以后用不着的内存还给系统。-1 是「当前进程」。 */
    fun trim() {
        runCatching { Arena.ofConfined().use { it.systemDll("kernel32.dll").function("SetProcessWorkingSetSize", ADDRESS, JAVA_LONG, JAVA_LONG).invokeWithArguments(MemorySegment.ofAddress(-1), -1L, -1L) } }
    }
}
