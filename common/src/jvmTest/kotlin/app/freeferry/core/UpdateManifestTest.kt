package app.freeferry.core

import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class TestPublisher(curve: String = "secp256r1") {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()
    val key: String = Base64.getEncoder().encodeToString(keys.public.encoded)
    val bytes = "package".toByteArray()
    val hash: String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    fun body(version: String = "1.1.0", name: String = "Ferry.exe") = """
        {"app":"FreeFerry","version":"$version","xray":"27.1.5","mihomo":"1.19.40",
         "notes":["改进\n连接","修复 \"错误\"","🚢\u0021"],
         "files":{"windows-x64":{"name":"$name","size":${bytes.size},"sha256":"$hash"}}}
    """.trimIndent()

    fun sign(body: String = body()): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(body.toByteArray())
        return Base64.getEncoder().encodeToString(signer.sign()) + "\n" + body
    }
}

class UpdateManifestTest {
    private val publisher = TestPublisher()
    private fun parse(raw: String, key: String = publisher.key, platform: String = "windows-x64") =
        verifyManifest(raw, key, "1.0.0", platform)

    @Test fun signatureCoversEveryByteAndUsesPinnedP256Key() {
        val body = publisher.body() + "\r\n"
        val raw = publisher.sign(body)
        val file = assertNotNull(parse(raw))
        assertEquals(Release("1.1.0", listOf("改进\n连接", "修复 \"错误\"", "🚢!"), "27.1.5", "1.19.40", 7), file.release)
        assertEquals("Ferry.exe", file.name)
        assertEquals(publisher.hash, file.sha256)
        assertEquals(file, parse(raw.replaceFirst("\n", "\r\n")))
        assertFails { parse(raw.replace("1.1.0", "1.2.0")) }
        assertFails { parse(raw.trimEnd()) }
        assertFails { parse(publisher.sign(body + " ").substringBefore('\n') + "\n" + body) }
        assertFails { parse(raw, TestPublisher().key) }
        assertFails { parse(raw, "broken") }
        val other = TestPublisher("secp384r1")
        assertFails { parse(other.sign(), other.key) }
        for (bad in listOf("", body, "\n$body", "!!!!\n$body", "MAgCAgAAAgIAAA==\n$body", raw.substringBefore('\n'))) {
            assertFails { parse(bad) }
        }
    }

    @Test fun signedDowngradeSameVersionOrNoMatchingAssetAreNotUpdates() {
        for (version in listOf("0.99.0", "1.0.0", "01.00.0")) {
            assertNull(parse(publisher.sign(publisher.body(version))))
        }
        assertNull(parse(publisher.sign(), platform = "tv"))
        assertNull(parse(publisher.sign(publisher.body().substringBefore("\"files\"") + "\"files\":{}}")))
        assertNotNull(parse(publisher.sign(publisher.body().replace("windows-x64", "mac-arm64")), platform = "mac-arm64"))
    }

    @Test fun threeNumericPartsComparedInOrder() {
        assertTrue(newerVersion("1.10.0", "1.9.99"))
        assertTrue(newerVersion("10.0.0", "2.99.99"))
        assertFalse(newerVersion("1.01.00", "1.1.0"))
        assertFalse(newerVersion("0.9.0", "1.0.0"))
        assertFalse(newerVersion("2.3.4", "2.3.4"))
        for (bad in listOf("", "1.0", "1.2.3.4", "1..3", "1.2.", "2.0.0-beta", "1.2.3\n")) {
            assertFails { newerVersion(bad, "1.0.0") }
            assertFails { newerVersion("2.0.0", bad) }
        }
    }

    @Test fun brokenManifestFailsEvenWhenSigned() {
        val body = publisher.body()
        for (bad in listOf(
            "{}", "[]", body.dropLast(1), body.replace("FreeFerry", "Other"), body.replace("\"version\"", "\"old\""),
            body.replace("\"xray\"", "\"other\""), body.replace("\"notes\"", "\"other\""), body.replace("\"files\"", "\"other\""),
            body.replace("\"sha256\"", "\"other\""), body.replace(publisher.hash, "a".repeat(63)), body.replace(publisher.hash, "A".repeat(64)),
            body.replace("\"size\":7,", ""), body.replace("\"size\":7", "\"size\":0"), body.replace("\"size\":7", "\"size\":314572801"),
            body + " ".repeat(MANIFEST_LIMIT), body.replace("改进", "字".repeat(22_000)),
        )) assertFails { parse(publisher.sign(bad)) }
    }

    /** 以后的版本往清单里加东西，老版本还得能升上去。 */
    @Test fun fieldsFromTheFutureAreIgnored() {
        val body = publisher.body().replace("{\"app\"", "{\"min\":[1],\"app\"").replace("{\"name\"", "{\"delta\":{\"x\":1},\"name\"").replace("\"files\":{", "\"files\":{\"linux\":false,")
        assertEquals("1.1.0", parse(publisher.sign(body))?.release?.version)
    }

    @Test fun pathsAndHiddenFilesAreRejectedOnEveryPlatform() {
        for (name in listOf("", ".", "..", ".hidden", "../Ferry", "x/y", "x\\\\y", "C:app", "a?b", "x%2fy", "a b", "更新", "a\\u002fb")) {
            val raw = publisher.sign(publisher.body(name = name))
            assertFails { parse(raw) }
        }
        assertNotNull(parse(publisher.sign(publisher.body(name = "_Ferry-v1.2.0_x64.exe"))))
    }

    @Test fun onlyHttpsOrExactLoopbackIsAllowed() {
        for (ok in listOf("https://example.test/releases", "http://127.0.0.1:8080", "http://[::1]:9000")) {
            assertEquals(ok, releaseBase("$ok/"))
        }
        for (bad in listOf("http://example.test", "http://127.0.0.1.example.test", "http://127.0.0.1@host",
            "https://user@host", "https://host?query", "https://host#fragment", "file:///tmp", "")) {
            assertFails { releaseBase(bad) }
        }
    }
}
