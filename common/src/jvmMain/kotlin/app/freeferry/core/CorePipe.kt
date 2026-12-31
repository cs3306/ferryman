package app.freeferry.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal interface CorePipe {
    val input: InputStream
    val output: OutputStream
    suspend fun awaitExit()
    fun kill()
}

internal class Child(core: File) : CorePipe {
    private val process = ProcessBuilder(core.absolutePath).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    override val input = process.inputStream
    override val output = process.outputStream

    override suspend fun awaitExit() {
        runInterruptible(Dispatchers.IO) { process.waitFor() }
    }

    override fun kill() {
        process.toHandle().destroyForcibly()
    }
}

internal const val MAX_LINE = 32 * 1024 * 1024

// readLine 要等到换行才能检查长度。
internal fun InputStream.frames(accept: (String) -> Unit) {
    val chunk = ByteArray(8192)
    var line = ByteArrayOutputStream()
    while (true) {
        val size = read(chunk)
        if (size < 0) return
        var from = 0
        for (i in 0 until size) {
            if (chunk[i] != 10.toByte()) continue
            check(line.size() + i - from <= MAX_LINE)
            line.write(chunk, from, i - from)
            accept(line.toByteArray().decodeToString(throwOnInvalidSequence = true))
            if (line.size() > 64 * 1024) line = ByteArrayOutputStream() else line.reset()
            from = i + 1
        }
        check(line.size() + size - from <= MAX_LINE)
        line.write(chunk, from, size - from)
    }
}
