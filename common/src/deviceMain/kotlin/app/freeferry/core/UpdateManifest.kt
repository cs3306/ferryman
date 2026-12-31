package app.freeferry.core

import java.net.URI
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject

internal const val MANIFEST_LIMIT = 64 * 1024
internal data class UpdateFile(val release: Release, val name: String, val sha256: String)

internal fun releaseBase(address: String): String {
    val uri = URI(address)
    require(!uri.host.isNullOrEmpty() && uri.userInfo == null && uri.query == null && uri.fragment == null)
    require(uri.scheme == "https" || uri.scheme == "http" && uri.host in setOf("127.0.0.1", "[::1]"))
    return address.trimEnd('/')
}

private val filename = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*")
private val digest = Regex("[0-9a-f]{64}")

// X.509 的算法、曲线和未压缩点前缀，固定为 id-ecPublicKey / prime256v1。
private val p256 = Base64.getDecoder().decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE")

internal fun verifyManifest(raw: String, key: String, current: String, platform: String): UpdateFile? {
    require(raw.length <= MANIFEST_LIMIT)
    val end = raw.indexOf('\n')
    require(end in 1..97)
    val signature = raw.substring(0, end).removeSuffix("\r")
    val der = Base64.getDecoder().decode(signature)
    require(der.size in 8..72 && Base64.getEncoder().encodeToString(der) == signature)
    val body = raw.encodeToByteArray(end + 1, raw.length, throwOnInvalidSequence = true)
    require(end + 1 + body.size <= MANIFEST_LIMIT)
    val spki = Base64.getDecoder().decode(key)
    require(spki.size == p256.size + 64 && p256.indices.all { spki[it] == p256[it] })
    val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
    val verifier = Signature.getInstance("SHA256withECDSA")
    verifier.initVerify(publicKey)
    verifier.update(body)
    require(verifier.verify(der))

    // 验过签的就是我们自己写的，不认识的字段跳过，以后才能加新的
    val data = JSONObject(raw.substring(end + 1))
    require(data.getString("app") == "FreeFerry")
    val version = data.getString("version")
    if (!newerVersion(version, current)) return null
    val file = data.getJSONObject("files").optJSONObject(platform) ?: return null
    val name = file.getString("name")
    val size = file.getLong("size")
    val hash = file.getString("sha256")
    require(filename.matches(name) && digest.matches(hash) && size in 1L..300L * 1024 * 1024)
    val notes = data.getJSONArray("notes").let { list -> List(list.length()) { list.getString(it) } }
    return UpdateFile(Release(version, notes, data.getString("xray"), data.getString("mihomo"), size), name, hash)
}

internal fun newerVersion(version: String, current: String): Boolean {
    fun parts(s: String) = s.split('.').map { it.toInt() }.also { require(it.size == 3) }
    val (new, old) = parts(version).zip(parts(current)).find { (a, b) -> a != b } ?: return false
    return new > old
}
