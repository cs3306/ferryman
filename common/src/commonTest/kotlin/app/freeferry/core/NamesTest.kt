package app.freeferry.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NamesTest {
    @Test fun regionsInProviderLabels() {
        val examples = mapOf(
            "HK" to listOf("🇭🇰 香港 01", "HK-IPLC-02", "Hong Kong | 2x | 原生", "HKG 08 BGP", "九龙 03", "HongKong · 家宽"),
            "MO" to listOf("澳门 专线", "澳門 2", "MFM - 高速"),
            "TW" to listOf("台湾", "台灣 Hinet", "臺北 直连", "tpe-07 中华电信", "🇹🇼 家宽"),
            "JP" to listOf("日本 东京", "🇯🇵 Tokyo 03", "NRT / 01", "KIX | IPLC", "大阪 IIJ", "福冈 01", "東京 04"),
            "KR" to listOf("首爾 01", "ICN-02", "South Korea / 1X", "釜山"),
            "SG" to listOf("狮城", "新加坡 01", "🇸🇬 04", "sg_express_2", "SIN-06"),
            "US" to listOf("US LAX", "美西 01", "洛杉磯 02", "New York - 5", "usa 03", "Seattle · 双线", "圣何塞 GIA", "SJC 01", "San Francisco - Netflix"),
            "CA" to listOf("🇨🇦 多伦多", "温哥华 02", "YYZ | 直连", "Montreal 06"),
            "GB" to listOf("UK-London", "英國 · 伦敦", "LHR / 1x", "United Kingdom"),
            "AU" to listOf("澳洲悉尼 01", "🇦🇺 Australia / 1.5x", "SYD-04", "墨尔本 2"),
            "AE" to listOf("阿联酋", "DXB 专线", "UAE 01", "United Arab Emirates", "迪拜 / 2x"),
            "DE" to listOf("法兰克福 03", "FRA-BGP", "Germany 04"),
            "NL" to listOf("荷兰 | 高速", "Amsterdam", "AMS-IX"),
            "FR" to listOf("🇫🇷 巴黎", "CDG-05", "France 3"),
            "IN" to listOf("印度 孟买", "Mumbai 02", "BOM - BGP"),
            "ID" to listOf("印度尼西亚 03", "Jakarta 02", "CGK"),
            "RO" to listOf("罗马尼亚 | 01", "Bucharest 01"),
            "BR" to listOf("巴西 圣保罗", "São Paulo 05", "GRU / 02"),
            "ZA" to listOf("南非 约翰内斯堡", "Cape Town / 1X", "JNB 02"),
            "TR" to listOf("土耳其 02", "Istanbul", "IST-02"),
            "RU" to listOf("Moscow 01", "海参崴", "SVO 02"),
            "TH" to listOf("曼谷 04", "BKK / VIP"),
            "CH" to listOf("苏黎世", "Zürich - 3"),
            "MY" to listOf("马来西亚", "Kuala Lumpur"),
            "ES" to listOf("西班牙", "MAD - 加速"),
            "NZ" to listOf("新西兰", "Auckland"),
            "VN" to listOf("Vietnam", "胡志明 01"),
            "CN" to listOf("中国大陆 长三角", "广州 BGP"),
        )
        for ((code, labels) in examples) for (label in labels) assertEquals(code, regionOf(label), label)
    }

    @Test fun lastRegionAndWordBoundaries() {
        for (name in listOf("上海-香港", "广港 IEPL", "🇨🇳 广东 → 🇭🇰", "深圳 中转 HKG", "京港 01")) {
            assertEquals("HK", regionOf(name), name)
        }
        assertEquals("JP", regionOf("香港 → 日本 Osaka"))
        assertEquals("US", regionOf("🇭🇰 HK - 洛杉矶 | 1x"))
        assertEquals("SG", regionOf("🇹🇼🇸🇬 专线"))
        for (name in listOf("香港 NO.1", "香港 100 GB", "HK in 2x")) assertEquals("HK", regionOf(name), name)
        assertEquals("NO", regionOf("NO-02"))
        for (name in listOf("", "AUTO", "CUSTOM", "VIP-PLUS", "AUDIO", "SHKLINE", "高速自动分配", "Netflix", "BGP", "IPLC", "🇿🇿", "未知")) {
            assertNull(regionOf(name), name)
        }
    }

    @Test fun cleanNames() {
        assertEquals("香港 01", displayName("  🇭🇰  香港\t 01 ", "SS", 2))
        assertEquals("A B", displayName("🇯🇵 🇹🇼 A   B", "SS", 2))
        assertEquals("A 🇭🇰", displayName("A 🇭🇰", "SS", 2))
        assertEquals("HK.IEPL 0.5x", displayName("HK.IEPL 0.5x", "SS", 2))
        for (name in listOf("", "🇯🇵", " \u202E ")) assertEquals("VLESS 3", displayName(name, "VLESS", 3))
    }

    @Test fun searchByPlaceName() {
        assertEquals(setOf("TW"), regionsLike("tai"))
        assertEquals(setOf("JP"), regionsLike(" Tok"))
        assertEquals(setOf("HK"), regionsLike("hk"))
        assertEquals(setOf("DE"), regionsLike("法兰克福"))
        assertEquals(emptySet(), regionsLike("t"))
        assertEquals(emptySet(), regionsLike("vless"))
    }
}
