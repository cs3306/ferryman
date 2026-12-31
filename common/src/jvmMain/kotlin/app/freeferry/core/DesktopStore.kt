package app.freeferry.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

internal fun <T> retrySharingViolation(windows: Boolean = isWindows, action: () -> T): T {
    var wait = 20L
    while (true) {
        try {
            return action()
        } catch (error: FileSystemException) {
            // Windows 的共享冲突不一定映射成 AccessDeniedException。
            if (!windows || error is FileAlreadyExistsException || wait > 80) throw error
            Thread.sleep(wait)
            wait *= 2
        }
    }
}

internal fun File.writePrivate(vararg parts: ByteArray, replace: Boolean = true) {
    val target = absoluteFile.toPath()
    Files.createDirectories(target.parent)
    val temp = if (isWindows) Files.createTempFile(target.parent, ".ferry-", ".tmp") else {
        val owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        Files.createTempFile(target.parent, ".ferry-", ".tmp", owner)
    }
    try {
        FileOutputStream(temp.toFile()).use { output ->
            for (part in parts) output.write(part)
            // 不等它真写到盘上就改名，断电后可能剩一个空文件
            output.fd.sync()
        }
        retrySharingViolation {
            // ATOMIC_MOVE 允许替换已有文件，新建钥匙时不能用。
            if (replace) Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(temp, target)
        }
    } finally {
        retrySharingViolation { Files.deleteIfExists(temp) }
    }
}

internal fun desktopKey(
    create: Boolean,
    read: () -> ByteArray?,
    verifyValue: Boolean,
    keep: (ByteArray) -> SecretKey = { SecretKeySpec(it, "AES") },
    add: (ByteArray) -> Unit,
): SecretKey? {
    fun ByteArray.toKey(expected: ByteArray? = null): SecretKey? = try {
        if (size != 32 || (expected != null && !contentEquals(expected))) null
        else keep(this)
    } finally {
        fill(0)
    }

    val existing = read()
    if (existing != null) return existing.toKey()
    if (!create) return null
    val bytes = ByteArray(32)
    return try {
        SecureRandom().nextBytes(bytes)
        add(bytes)
        read()?.toKey(if (verifyValue) bytes else null)
    } finally {
        bytes.fill(0)
    }
}

internal class DesktopStore(
    private val home: File,
    private val loadKey: (create: Boolean) -> SecretKey?,
    private val launch: (Boolean) -> Unit,
) : Storage {
    private val file = File(home, "settings.json")
    // 内容坏了就从空的开始。读不出来（多半是被占用）不能这么办，不然会盖掉原有的订阅索引。
    private val data = if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) JSONObject() else {
        val text = retrySharingViolation { Files.readAllBytes(file.toPath()) }.decodeToString()
        try { JSONObject(text) } catch (_: JSONException) { JSONObject() }
    }
    private var key: SecretKey? = null
    private val readable = mutableSetOf<String>()

    fun clearKey() {
        val cached = key
        key = null
        runCatching { cached?.destroy() }
    }

    private fun strings(name: String): List<String> {
        val values = data.optJSONArray(name) ?: return emptyList()
        return List(values.length()) { values.optString(it) }
    }

    private val ids = strings("ids").filter {
        runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
    }.distinct().toMutableList()

    private fun persist() = runCatching { file.writePrivate(data.toString().toByteArray()) }.isSuccess

    override fun updateSettings() = UpdateSettings.read(data.optJSONObject("updates"))

    override fun save(settings: UpdateSettings) {
        data.put("updates", settings.json())
        persist()
    }

    override fun settings(): Settings {
        val boot = data.optBoolean("boot")
        if (boot) runCatching { launch(true) }
        return Settings(
            choice = data.optString("choice").ifEmpty { null },
            favorites = strings("favorites").toSet(),
            bypassChina = data.optBoolean("bypass", true),
            openOnBoot = boot,
            systemProxy = data.optBoolean("systemProxy", true),
            tunnel = data.optBoolean("tunnel", false),
        )
    }

    override fun save(s: Settings) {
        if (s.openOnBoot != data.optBoolean("boot")) runCatching { launch(s.openOnBoot) }
        data.put("choice", s.choice).put("favorites", JSONArray(s.favorites))
            .put("bypass", s.bypassChina).put("boot", s.openOnBoot)
            .put("systemProxy", s.systemProxy).put("tunnel", s.tunnel)
        persist()
    }

    override fun usage() = Usage(data.optLong("day", -1), data.optLong("bytes", 0))

    override fun save(usage: Usage) {
        data.put("day", usage.day).put("bytes", usage.bytes)
        persist()
    }

    override fun failureAt(id: String) = data.optLong("failed.$id", 0).takeIf { it > 0 }
    override fun problem(id: String) = decodeProblem(data.optString("problem.$id"))

    override fun failure(id: String, time: Long?, problem: Problem?) {
        if (time == null && !data.has("failed.$id")) return
        data.put("failed.$id", time).put("problem.$id", encodeProblem(problem))
        persist()
    }

    private fun source(id: String) = File(home, "$id.gcm")

    override fun savedIds(): List<String> {
        if (ids.isNotEmpty() && key == null) key = runCatching { loadKey(false) }.getOrNull()
        return ids.toList()
    }

    override fun read(id: String): Document? = runCatching {
        val secret = key ?: return null
        check(id in ids)
        val path = source(id)
        check(path.length() in 28L..4L * MAX_BODY)
        val bytes = if (isWindows) retrySharingViolation { Files.readAllBytes(path.toPath()) } else path.readBytes()
        decrypt(bytes, secret).also { readable.add(id) }
    }.getOrNull()

    override fun write(id: String, doc: Document): Boolean = runCatching {
        check(UUID.fromString(id).toString() == id)
        val path = source(id)
        // 钥匙串锁着或密文打不开时，已有文件只能保留。
        check(id in readable || (id !in ids && !path.exists()))
        if (key == null) {
            val create = ids.isEmpty() &&
                (!home.exists() || home.list()?.none { it.endsWith(".gcm", ignoreCase = isWindows) } == true)
            key = loadKey(create)
        }
        val (iv, bytes) = encrypt(doc, checkNotNull(key))
        path.writePrivate(iv, bytes)
        readable.add(id)
        if (id !in ids) {
            data.put("ids", JSONArray(ids + id))
            check(persist())
            ids.add(id)
        }
    }.isSuccess

    override fun remove(id: String) {
        if (!ids.remove(id)) return
        readable.remove(id)
        data.put("ids", JSONArray(ids))
        data.remove("failed.$id")
        data.remove("problem.$id")
        persist()
        runCatching { retrySharingViolation { Files.deleteIfExists(source(id).toPath()) } }
    }
}
