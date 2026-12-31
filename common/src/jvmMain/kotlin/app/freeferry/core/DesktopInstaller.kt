package app.freeferry.core

import app.freeferry.core.Update.Reason
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.ReadOnlyFileSystemException
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal interface UpdateCommands {
    fun run(vararg args: String): String
    fun start(vararg args: String)
}

private object SystemCommands : UpdateCommands {
    private fun launch(args: Array<out String>, capture: Boolean) =
        ProcessBuilder(*args).redirectError(ProcessBuilder.Redirect.DISCARD)
            .redirectOutput(if (capture) ProcessBuilder.Redirect.PIPE else ProcessBuilder.Redirect.DISCARD)
            .start().also { it.outputStream.close() }

    override fun start(vararg args: String) {
        launch(args, false)
    }

    override fun run(vararg args: String): String {
        val capture = args.first() == "/usr/bin/plutil"
        val process = launch(args, capture)
        try {
            if (!process.waitFor(120, TimeUnit.SECONDS) || process.exitValue() != 0) throw IOException()
            return if (capture) process.inputStream.bufferedReader().use { it.readText().trimEnd('\n') } else ""
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

internal class DesktopInstaller(
    private val app: File,
    private val windows: Boolean,
    private val windowOpen: () -> Boolean,
    private val leave: () -> Unit,
    private val commands: UpdateCommands = SystemCommands,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val writable: (Path) -> Boolean = { Files.isWritable(it) && !Files.getFileStore(it).isReadOnly },
    private val move: (Path, Path) -> Unit = { from, to -> Files.move(from, to) },
) {
    suspend fun install(file: File, update: UpdateFile, connected: Boolean): Reason {
        val args = buildList {
            add("--updated")
            if (connected) add("--connect")
            if (!windowOpen()) add("--background")
        }.toTypedArray()
        if (windows) {
            if (!file.extension.equals("exe", ignoreCase = true)) return Reason.Untrusted
            commands.start(file.absolutePath, "/S", "/THEN", *args)
            pause(600_000)
            return Reason.Failed
        }
        if (!file.extension.equals("dmg", ignoreCase = true)) return Reason.Untrusted
        val failure = try {
            withContext(Dispatchers.IO) { replace(file.absoluteFile.toPath(), update.release.version, args) }
        } catch (e: UpdateFailure) {
            return e.reason
        }
        if (failure != null) return failure
        leave()
        awaitCancellation()
    }

    private fun verify(bundle: Path, version: String) {
        val info = bundle.resolve("Contents/Info.plist")
        fun property(key: String) = commands.run("/usr/bin/plutil", "-extract", key, "raw", "-o", "-", info.toString())
        try {
            check(Files.isDirectory(bundle, NOFOLLOW_LINKS) && Files.isDirectory(info.parent, NOFOLLOW_LINKS))
            check(Files.isRegularFile(info, NOFOLLOW_LINKS))
            commands.run("/usr/bin/codesign", "--verify", "--deep", "--strict", bundle.toString())
            check(property("CFBundleIdentifier") == "app.freeferry")
            check(property("CFBundleShortVersionString") == version)
        } catch (_: Exception) {
            throw UpdateFailure(Reason.Untrusted)
        }
    }

    private fun copy(dmg: Path, staged: Path, version: String) {
        val mount = Files.createTempDirectory(dmg.parent, ".mount-")
        try {
            commands.run("/usr/bin/hdiutil", "attach", "-nobrowse", "-readonly", "-mountpoint", mount.toString(), dmg.toString())
            try {
                val source = mount.resolve("FreeFerry.app")
                verify(source, version)
                commands.run("/usr/bin/ditto", source.toString(), staged.toString())
                verify(staged, version)
            } finally {
                commands.run("/usr/bin/hdiutil", "detach", mount.toString())
            }
        } finally {
            // 卸载失败时绝不能递归清理挂载点。
            mount.toFile().delete()
        }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun replace(dmg: Path, version: String, args: Array<String>): Reason? {
        fun manual(): Reason {
            commands.start("/usr/bin/open", dmg.toString())
            return Reason.Manual
        }

        val path = app.absoluteFile.toPath().normalize()
        if (!app.extension.equals("app", ignoreCase = true) || !Files.isDirectory(path, NOFOLLOW_LINKS)) return manual()
        val current = path.toRealPath()
        if (current.startsWith("/Volumes") || current.any { it.toString() == "AppTranslocation" }) return manual()
        val stage = try {
            if (!writable(current.parent) || !writable(current)) return manual()
            Files.createTempDirectory(current.parent, ".freeferry-")
        } catch (_: AccessDeniedException) {
            return manual()
        } catch (_: ReadOnlyFileSystemException) {
            return manual()
        }
        val old = stage.resolve("old.app")
        val next = stage.resolve("new.app")
        var handedOff = false
        try {
            copy(dmg, next, version)
            move(current, old)
            try {
                move(next, current)
                try {
                    commands.start("/usr/bin/nohup", "/bin/sh", "-c", REOPEN, "freeferry",
                        ProcessHandle.current().pid().toString(), current.toString(), old.toString(), stage.toString(), *args)
                    handedOff = true
                } catch (e: Exception) {
                    move(current, next)
                    throw e
                }
            } catch (e: Exception) {
                move(old, current)
                throw e
            }
            return null
        } catch (e: AccessDeniedException) {
            if (Files.notExists(old, NOFOLLOW_LINKS)) return manual()
            throw e
        } finally {
            // 回滚本身失败时，原件仍留在 old.app。
            if (!handedOff) {
                runCatching { next.deleteRecursively() }
                stage.toFile().delete()
            }
        }
    }
}

private val REOPEN = """
    pid=$1
    app=$2
    old=$3
    stage=$4
    shift 4
    n=0
    while /bin/kill -0 "${'$'}pid" 2>/dev/null; do
        [ "${'$'}n" -lt 20 ] || exit 1
        /bin/sleep 1
        n=$((n+1))
    done
    /usr/bin/open -n "${'$'}app" --args "$@" || exit 1
    /bin/rm -rf "${'$'}old" && /bin/rmdir "${'$'}stage"
""".trimIndent()
