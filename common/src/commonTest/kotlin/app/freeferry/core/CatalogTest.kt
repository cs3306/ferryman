package app.freeferry.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogTest {
    private fun Catalog.row(key: String, name: String) = accept(key, name, "SS", """{"test":1}""")

    @Test fun hintsDoNotStealRealIdsOrCountAsNodes() {
        val catalog = Catalog("one", 0, null)
        for (name in listOf("剩余流量：86.2 GB", "套餐到期：2027-03-01", "距离下次重置剩余：12 天", "官网：https://example.com", "官网 example.com", "最新网址: example.com", "Expire: 2027-03-01", "如无法使用请更新订阅")) {
            catalog.row("same", name)
        }
        assertEquals(Problem.Empty, catalog.problem)
        assertEquals(Quota(0, (86.2 * 1024 * 1024 * 1024).toLong(), 1_803_859_200_000L), catalog.quota)
        catalog.row("same", "香港 流量 2x")
        catalog.row("new", "美国 | 官网专线")
        catalog.row("extra", "日本-不限流量")
        catalog.row("same", "香港 02")
        catalog.row("none", "")
        assertNull(catalog.problem)
        assertEquals(listOf("香港 流量 2x", "美国 | 官网专线", "日本-不限流量", "SS 4"), catalog.endpoints.map { it.node.name })
    }

    @Test fun headerWinsFieldByField() {
        val catalog = Catalog("one", 3, Quota(null, 16_384, 55))
        catalog.row("a", "流量剩余: 4 KiB")
        catalog.row("b", "到期时间：2027/03/01")
        assertEquals(Quota(12_288, 16_384, 55), catalog.quota)
        assertEquals(Problem.Unsupported(3), catalog.problem)
        val extra = Catalog("two", 0, null)
        extra.row("a", "已用流量: 2.5 MB / 5 MB")
        extra.row("b", "到期时间：2027-02-29")
        assertEquals(Quota(2621440, 5242880, null), extra.quota)
    }

    @Test fun identityIncludesSourceButNeverOrderOrName() {
        val first = Catalog("one", 0, null)
        val second = Catalog("two", 0, null)
        val updated = Catalog("one", 0, null)
        first.row("A", "东京 01")
        second.row("A", "东京 01")
        updated.row("B", "东京 01")
        updated.row("A", "东京 03")
        assertEquals("one:A", first.endpoints.single().node.id)
        assertEquals("two:A", second.endpoints.single().node.id)
        assertEquals(listOf("one:B", "one:A"), updated.endpoints.map { it.node.id })
        assertFalse(first.endpoints.single().toString().contains("""{"test":1}"""))
    }

    @Test fun refreshClock() {
        val last = 1_000L
        val due = last + 12 * 60 * 60_000L
        assertTrue(updateDue(last, null, null))
        assertTrue(updateDue(last - 1, last, null))
        assertFalse(updateDue(due - 1, last, null))
        assertTrue(updateDue(due, last, null))
        assertFalse(updateDue(due + 1_799_999, last, due))
        assertTrue(updateDue(due + 1_800_000, last, due))
    }
}
