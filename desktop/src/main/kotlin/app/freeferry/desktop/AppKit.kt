package app.freeferry.desktop

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_DOUBLE
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/** AWT 没给开关的几件事，直接跟系统说。 */
internal object AppKit {
    private const val RESIZABLE = 1L shl 3
    private val SIZE = MemoryLayout.structLayout(JAVA_DOUBLE, JAVA_DOUBLE)
    private const val UNIFIED = 3L
    private const val NO_LINE = 1L

    private val linker = Linker.nativeLinker()
    private val objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", Arena.global())
    private val send = objc.find("objc_msgSend").get()
    private val get = linker.downcallHandle(send, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS))
    private val at = linker.downcallHandle(send, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG))
    private val number = linker.downcallHandle(send, FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS))
    private val setNumber = linker.downcallHandle(send, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_LONG))
    private val set = linker.downcallHandle(send, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS))
    private val named = FunctionDescriptor.of(ADDRESS, ADDRESS)
    private val classOf = linker.downcallHandle(objc.find("objc_getClass").get(), named)
    private val selector = linker.downcallHandle(objc.find("sel_registerName").get(), named)
    private val onMain = linker.downcallHandle(linker.defaultLookup().find("dispatch_async_f").get(), FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS))
    private val queue = linker.defaultLookup().find("_dispatch_main_q").get()
    private val relief = linker.downcallHandle(linker.defaultLookup().find("malloc_zone_pressure_relief").get(), FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_LONG))
    private val ask = linker.downcallHandle(send, FunctionDescriptor.of(JAVA_BYTE, ADDRESS, ADDRESS, ADDRESS))
    private val setSize = linker.downcallHandle(send, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, SIZE))
    private val dress = stub("dress")
    private val shrink = stub("shrink")
    private var canvas = MemorySegment.NULL

    private fun stub(name: String) = linker.upcallStub(
        MethodHandles.lookup().findStatic(AppKit::class.java, name, MethodType.methodType(Void.TYPE, MemorySegment::class.java)),
        FunctionDescriptor.ofVoid(ADDRESS), Arena.global(),
    )

    private fun cls(name: String) = Arena.ofConfined().use { classOf.invoke(it.allocateFrom(name)) as MemorySegment }
    private fun sel(name: String) = Arena.ofConfined().use { selector.invoke(it.allocateFrom(name)) as MemorySegment }

    /**
     * 给窗口挂一条空的工具栏，系统就会用高一些的标题栏，红黄绿按钮跟着往里挪，和边栏对得上。
     * 全屏时要摘掉，不然顶上会多一条。只能在主线程上动。
     */
    fun tallTitleBar(on: Boolean) = onMain.invoke(queue, if (on) MemorySegment.ofAddress(1) else MemorySegment.NULL, dress)

    /** 关窗以后，把画面占的内存还给系统。 */
    fun trim() {
        onMain.invoke(queue, MemorySegment.NULL, shrink)
        relief.invoke(MemorySegment.NULL, 0L) as Long
    }

    @JvmStatic
    private fun dress(on: MemorySegment) {
        // 从系统那边叫进来的，漏出去一个异常整个程序就没了
        runCatching {
            val windows = get.invoke(get.invoke(cls("NSApplication"), sel("sharedApplication")) as MemorySegment, sel("windows")) as MemorySegment
            for (i in 0 until number.invoke(windows, sel("count")) as Long) {
                val window = at.invoke(windows, sel("objectAtIndex:"), i) as MemorySegment
                if (number.invoke(window, sel("styleMask")) as Long and RESIZABLE == 0L) continue // 菜单栏图标之类的小窗口不算
                val layer = get.invoke(get.invoke(window, sel("contentView")) as MemorySegment, sel("layer")) as MemorySegment
                if (layer != canvas) { drop(); canvas = get.invoke(layer, sel("retain")) as MemorySegment }
                val bar = if (on.address() == 0L) MemorySegment.NULL else get.invoke(get.invoke(cls("NSToolbar"), sel("alloc")) as MemorySegment, sel("init")) as MemorySegment
                setNumber.invoke(window, sel("setToolbarStyle:"), UNIFIED)
                setNumber.invoke(window, sel("setTitlebarSeparatorStyle:"), NO_LINE)
                set.invoke(window, sel("setToolbar:"), bar)
                if (bar != MemorySegment.NULL) get.invoke(bar, sel("autorelease")) as MemorySegment
            }
        }
    }

    /** Java 每关一个窗口会漏一张整窗大的画布，几十兆。收不回来，就把它缩到最小。 */
    @JvmStatic
    private fun shrink(unused: MemorySegment) {
        runCatching {
            if (canvas == MemorySegment.NULL) return
            val resize = sel("setDrawableSize:")
            val able = (ask.invoke(canvas, sel("respondsToSelector:"), resize) as Byte).toInt() != 0
            if (able) Arena.ofConfined().use { setSize.invoke(canvas, resize, it.allocate(SIZE).apply { set(JAVA_DOUBLE, 0, 1.0); set(JAVA_DOUBLE, 8, 1.0) }) }
            drop()
        }
    }

    private fun drop() {
        if (canvas != MemorySegment.NULL) set.invoke(canvas, sel("release"), MemorySegment.NULL)
        canvas = MemorySegment.NULL
    }
}
