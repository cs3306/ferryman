package app.freeferry.core

import android.content.Context
import android.provider.Settings.Global
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.json.JSONObject

internal class Store(private val app: Context) : Storage {
    private val prefs get() = app.getSharedPreferences("ferry", Context.MODE_PRIVATE)

    override fun updateSettings() = runCatching {
        UpdateSettings.read(prefs.getString("updates", null)?.let { JSONObject(it) })
    }.getOrDefault(UpdateSettings())

    override fun save(settings: UpdateSettings) {
        runCatching { prefs.edit().putString("updates", settings.json().toString()).apply() }
    }

    override fun settings(): Settings = runCatching {
        val p = prefs
        val mode = AppMode.entries.find { it.name == p.getString("mode", null) }
        val packages = p.getStringSet("apps", null)
        Settings(
            p.getString("choice", null),
            p.getStringSet("favorites", null).orEmpty().toSet(),
            p.getBoolean("bypass", true),
            if (packages == null) AppMode.All else mode ?: AppMode.All,
            if (mode == null) emptySet() else packages.orEmpty() - app.packageName,
            p.getBoolean("boot", false),
        )
    }.getOrDefault(Settings())

    override fun save(s: Settings) {
        runCatching {
            prefs.edit().putString("choice", s.choice).putStringSet("favorites", s.favorites)
                .putBoolean("bypass", s.bypassChina).putString("mode", s.appMode.name)
                .putStringSet("apps", s.apps).putBoolean("boot", s.openOnBoot).apply()
        }
    }

    override fun usage() = runCatching {
        Usage(prefs.getLong("day", -1), prefs.getLong("bytes", 0))
    }.getOrDefault(Usage(-1, 0))

    override fun save(usage: Usage) {
        runCatching { prefs.edit().putLong("day", usage.day).putLong("bytes", usage.bytes).commit() }
    }

    private fun boot() = Global.getInt(app.contentResolver, Global.BOOT_COUNT)

    fun wanted() = runCatching {
        val count = boot()
        count >= 0 && prefs.getInt("wanted", -1) == count
    }.getOrDefault(false)

    fun want(on: Boolean) {
        // 进程退出前必须落盘，重启设备后由开机选项单独决定。
        runCatching {
            val count = if (on) runCatching { boot() }.getOrDefault(-1) else -1
            prefs.edit().putInt("wanted", count).commit()
        }
    }

    private fun ids() = prefs.getString("ids", "").orEmpty().split(',')
        .filter { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }

    override fun savedIds() = runCatching { ids() }.getOrDefault(emptyList())

    override fun failureAt(id: String) = runCatching { prefs.getLong("failed.$id", 0).takeIf { it > 0 } }.getOrNull()

    override fun problem(id: String): Problem = runCatching {
        val code = prefs.getString("problem.$id", null).orEmpty()
        decodeProblem(code)
    }.getOrDefault(Problem.Failed)

    override fun failure(id: String, time: Long?, problem: Problem?) {
        val code = encodeProblem(problem)
        runCatching { prefs.edit().putLong("failed.$id", time ?: 0).putString("problem.$id", code).apply() }
    }

    private fun file(id: String) = AtomicFile(File(app.noBackupFilesDir, "$id.gcm"))
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(id: String) = "source.$id"

    private fun newKey(id: String): SecretKey = KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias(id), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        generateKey()
    }

    override fun read(id: String): Document? = runCatching {
        val bytes = file(id).openRead().use {
            check(it.channel.size() in 28L..(4L * MAX_BODY))
            it.readBytes()
        }
        decrypt(bytes, checkNotNull(keys().getKey(alias(id), null)))
    }.getOrNull()

    override fun write(id: String, doc: Document): Boolean = runCatching {
        val index = ids()
        val existing = keys().getKey(alias(id), null)
        // 开机时暂时读不到密钥，不可覆盖已有密文。
        check(existing != null || id !in index)
        val (iv, bytes) = encrypt(doc, existing ?: newKey(id))
        val target = file(id)
        val output = target.startWrite()
        try {
            output.write(iv)
            output.write(bytes)
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
        if (id !in index) check(prefs.edit().putString("ids", (index + id).joinToString(",")).commit())
    }.isSuccess

    override fun remove(id: String) {
        runCatching { prefs.edit().putString("ids", (ids() - id).joinToString(","))
            .remove("failed.$id").remove("problem.$id").commit() }
        runCatching { file(id).delete() }
        runCatching { keys().deleteEntry(alias(id)) }
    }
}
