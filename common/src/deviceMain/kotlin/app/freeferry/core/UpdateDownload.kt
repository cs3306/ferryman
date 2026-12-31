package app.freeferry.core

import app.freeferry.core.Update.Reason
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class UpdateFailure(val reason: Reason) : Exception()

internal suspend fun InputStream.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
    }
    return digest.digest().toHexString()
}

internal class UpdateCache(private val dir: File) {
    fun retain(file: UpdateFile?) {
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) return
        for (entry in dir.listFiles().orEmpty()) {
            if (file == null || entry.name != file.name && entry.name != file.name + ".part") entry.delete()
        }
    }

    private fun reject(file: File): Nothing {
        file.delete()
        throw UpdateFailure(Reason.Untrusted)
    }

    private fun length(file: File): Long {
        val path = file.toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) return 0
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) reject(file)
        return Files.size(path)
    }

    suspend fun download(
        file: UpdateFile,
        url: String,
        network: UpdateNetwork,
        session: () -> Link?,
        pause: suspend (Long) -> Unit,
        progress: (Long) -> Unit,
    ): File {
        if (!dir.exists()) dir.mkdirs()
        check(Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS))
        val target = File(dir, file.name)
        val part = File(dir, file.name + ".part")
        val size = file.release.bytes
        if (!Files.notExists(target.toPath(), NOFOLLOW_LINKS)) {
            if (length(target) != size) reject(target)
            val hash = withContext(Dispatchers.IO) {
                Files.newInputStream(target.toPath(), NOFOLLOW_LINKS).use { it.sha256() }
            }
            if (hash != file.sha256) reject(target)
            return target
        }
        var best = length(part).takeIf { it <= size } ?: 0
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            progress(best)
            val hash = try {
                network.save(url, part.absolutePath, size, session(), progress)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                when (failure.message) {
                    "space" -> throw UpdateFailure(Reason.NoSpace)
                    "invalid", "too-large" -> reject(part)
                }
                // 节点退役也会返回 canceled。用户取消则协程本身已取消。
                val written = length(part)
                if (written > size) reject(part)
                if (written > best) {
                    best = written
                    retries = 0
                }
                if (retries == 3) throw UpdateFailure(Reason.Unreachable)
                pause(2_000L shl retries++)
                continue
            }
            currentCoroutineContext().ensureActive()
            if (hash != file.sha256 || length(part) != size) reject(part)
            Files.move(part.toPath(), target.toPath(), ATOMIC_MOVE)
            return target
        }
    }
}
