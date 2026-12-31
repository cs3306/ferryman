package app.freeferry.core

internal class Route(val address: ByteArray, val length: Int)

// 拆分的只剩含有例外地址的那半边。旧系统没有排除路由的接口。
internal val publicRoutes: List<Route> by lazy {
    buildList {
        fun split(base: ByteArray, depth: Int, holes: List<Route>) {
            if (holes.isEmpty()) {
                add(Route(base, depth))
                return
            }
            if (holes.any { it.length == depth }) return
            val i = depth / 8
            val mask = 128 ushr (depth % 8)
            val (low, high) = holes.partition { (it.address[i].toInt() and mask) == 0 }
            split(base, depth + 1, low)
            val upper = base.copyOf()
            upper[i] = (upper[i].toInt() or mask).toByte()
            split(upper, depth + 1, high)
        }
        fun prefix(bits: Int, vararg bytes: Int) = Route(ByteArray(bytes.size) { bytes[it].toByte() }, bits)
        split(ByteArray(4), 0, listOf(
            prefix(8, 10), prefix(8, 127), prefix(16, 169, 254), prefix(12, 172, 16),
            prefix(16, 192, 168), prefix(4, 224), prefix(32, 255, 255, 255, 255),
        ))
        split(ByteArray(16), 0, listOf(prefix(7, 0xfc), prefix(10, 0xfe, 0x80), prefix(8, 0xff)))
    }
}
