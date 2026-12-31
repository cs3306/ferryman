package app.freeferry.core

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportsTest {
    private val url = "https://feed.example.com/list?a=1&b=A+B"
    private val encoded = "https%3A%2F%2Ffeed.example.com%2Flist%3Fa%3D1%26b%3DA%2BB"

    @Test fun schemes() {
        for (prefix in listOf("clash://install-config", "clashmeta://install-config", "mihomo://install-config",
            "v2rayng://install-sub", "freeferry://import")) {
            val request = importRequest("$prefix?name=%E5%AE%B6+A&url=$encoded")
            assertEquals(url, request?.input)
            assertEquals("家+A", request?.name)
        }
        for (uri in listOf("sing-box://import-remote-profile?url=$encoded#测试",
            "hiddify://import/$url#测试", "hiddify://import/$encoded#测试",
            "sub://${Base64.Default.encode(url.encodeToByteArray())}#测试",
            "sub://${Base64.UrlSafe.encode(url.encodeToByteArray()).trimEnd('=')}#测试")) {
            val request = importRequest(uri)
            assertEquals(url, request?.input)
            assertEquals("测试", request?.name)
        }
        assertEquals("http://example.com:8080/a%2Fb", importRequest("clash://install-config?url=http%3A%2F%2Fexample.com%3A8080%2Fa%252Fb")?.input)
        assertEquals(url, importRequest(url)?.input)
    }

    @Test fun nodeLinksPassThroughUnchanged() {
        for (scheme in listOf("vless", "vmess", "ss", "ssr", "trojan", "hysteria", "hy2", "hysteria2", "tuic", "anytls", "wireguard")) {
            val link = "$scheme://test@example.com:443?type=tcp#节点%20A"
            assertEquals(link, importRequest(link)?.input)
        }
    }

    @Test fun onlyWebSubscriptions() {
        for (url in listOf("file:///tmp/test", "content://example.com", "javascript:alert(0)", "data:text/plain,a",
            "intent://example.com", "ftp://example.com", "vless://example.com", "//example.com", "https://",
            "https:////example.com", "https://a@example.com", "https://example.com:99999",
            "https://example.com\\path", "https://example.com/%0d", "https://example.com/?next=file:///tmp/a")) {
            assertNull(importRequest("freeferry://import?url=$url"))
            assertNull(importRequest("hiddify://import/$url"))
            assertNull(importRequest("sub://${Base64.Default.encode(url.encodeToByteArray())}"))
        }
        for (bad in listOf("clash://install-config?url=file%3A%2F%2Ftmp%2Fa", "sub://*",
            "freeferry://import?url=$encoded&url=$encoded", "clash://other?url=$encoded", "unsupported://import",
            "mihomo://install-config?url=%GG", "freeferry://import?url=$encoded%0A", "vless://",
            "sing-box://import-remote-profile?url=javascript%3Afoo", "vless://example.com\nss://example.com")) {
            assertNull(importRequest(bad))
        }
    }

    @Test fun linkInsideText() {
        assertEquals(url, linkIn("您的订阅地址：\n$url\n请勿外传"))
        assertEquals("https://example.com/s", linkIn("【示例】https://example.com/s，复制到客户端"))
        for (text in listOf(url, "没有链接", "https://a.example.com https://b.example.com")) assertNull(linkIn(text))
        assertEquals("ImportRequest", importRequest(url).toString())
    }

    @Test fun phoneTextAndEscaping() {
        assertEquals("A+B C\n家", formText("text=A%2BB+C%0A%E5%AE%B6"))
        assertEquals(MAX_BYTES, formText("text=" + "x".repeat(MAX_BYTES))?.length)
        for (bad in listOf("text=%FF", "text=a&text=b", "text=%", "x=a", "text=+", "text=" + "汉".repeat(MAX_BYTES / 3 + 1))) {
            assertNull(formText(bad))
        }
        assertEquals("/abc failed &lt;&amp;&gt;&quot;&#39;", phonePage("{{action}} {{mode}} {{reason}}", "/abc", "failed", "<&>\"'"))
        assertTrue(phonePage("<body></body>", "/abc", "failed", "<x>").contains("<p>&lt;x&gt;</p></body>"))
    }
}
