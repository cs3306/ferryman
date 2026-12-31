package app.freeferry.core

import java.security.Key
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

internal data class UpdateSettings(
    val auto: Boolean = true,
    val checked: Long? = null,
    val attempted: Long? = null,
    val later: String? = null,
    val manifest: String? = null,
) {
    fun json(): JSONObject = JSONObject().put("auto", auto).put("checked", checked).put("attempted", attempted)
        .put("later", later).put("manifest", manifest)

    companion object {
        fun read(data: JSONObject?) = UpdateSettings(
            data?.optBoolean("auto", true) ?: true,
            data?.optLong("checked", -1)?.takeIf { it >= 0 },
            data?.optLong("attempted", -1)?.takeIf { it >= 0 },
            data?.opt("later") as? String,
            data?.opt("manifest") as? String,
        )
    }
}

internal interface UpdateStore {
    fun updateSettings(): UpdateSettings
    fun save(settings: UpdateSettings)
}

internal interface Storage : UpdateStore {
    fun settings(): Settings
    fun save(s: Settings)
    fun usage(): Usage
    fun save(usage: Usage)
    fun savedIds(): List<String>
    fun failureAt(id: String): Long?
    fun problem(id: String): Problem
    fun failure(id: String, time: Long?, problem: Problem? = null)
    fun read(id: String): Document?
    fun write(id: String, doc: Document): Boolean
    fun remove(id: String)
}

internal fun decodeProblem(code: String): Problem = runCatching {
    when (code.substringBefore(':')) {
        "unreachable" -> Problem.Unreachable
        "empty" -> Problem.Empty
        "size" -> Problem.TooLarge
        "unsupported" -> Problem.Unsupported(code.substringAfter(':').toInt())
        "status" -> Problem.Refused(code.substringAfter(':').toInt())
        "unknown" -> Problem.Unrecognized
        else -> Problem.Failed
    }
}.getOrDefault(Problem.Failed)

internal fun encodeProblem(problem: Problem?) = when (problem) {
    Problem.Unreachable -> "unreachable"
    Problem.Empty -> "empty"
    Problem.TooLarge -> "size"
    is Problem.Unsupported -> "unsupported:${problem.count}"
    is Problem.Refused -> "status:${problem.status}"
    Problem.Unrecognized -> "unknown"
    else -> null
}

internal fun decrypt(bytes: ByteArray, key: Key): Document {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
    val data = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
    val quota = Quota(data.optLong("used", -1).takeIf { it >= 0 }, data.optLong("total", -1).takeIf { it >= 0 },
        data.optLong("expires", -1).takeIf { it >= 0 })
    return Document(data.optString("url").ifEmpty { null }, data.getString("body"), data.optString("title"),
        data.optString("name"), data.getLong("at"), quota)
}

internal fun encrypt(doc: Document, key: Key): Pair<ByteArray, ByteArray> {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val iv = cipher.iv
    check(iv.size == 12)
    val plain = JSONObject().put("url", doc.url).put("body", doc.body)
        .put("title", doc.title).put("name", doc.custom).put("at", doc.at)
        .put("used", doc.header?.usedBytes).put("total", doc.header?.totalBytes)
        .put("expires", doc.header?.expiresAt).toString().toByteArray()
    return iv to cipher.doFinal(plain)
}
