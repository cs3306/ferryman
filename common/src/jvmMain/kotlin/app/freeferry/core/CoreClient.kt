package app.freeferry.core

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

private val ids = AtomicLong()
private val publicError = Regex("status:[1-5][0-9]{2}|too-large|system-proxy|tun|helper|unrecognized|unreachable|invalid|space|canceled|unknown")
internal class CoreError(code: String = "failed") : IOException(code.takeIf(publicError::matches) ?: "failed")

internal class CoreClient(
    private val pipe: CorePipe,
    private val event: (JSONObject) -> Unit,
    private val disconnected: () -> Unit,
) {
    private val io = CoroutineScope(Dispatchers.IO)
    private val outgoing = Channel<JSONObject>(Channel.UNLIMITED)
    private val pending = mutableMapOf<Long, Channel<JSONObject>>()
    private var closed = false

    private val writer = io.launch {
        try {
            pipe.output.use { output ->
                for (request in outgoing) {
                    val bytes = request.toString().toByteArray()
                    check(bytes.size <= MAX_LINE)
                    output.write(bytes)
                    output.write(10)
                    output.flush()
                }
            }
        } catch (_: Exception) {
            close()
        }
    }

    private val reader = io.launch {
        try {
            pipe.input.use { it.frames(::receive) }
        } catch (_: Exception) {
            // 解析异常可能含有原文。
        } finally {
            close()
        }
    }

    private fun receive(line: String) {
        val tokenizer = JSONTokener(line)
        val message = JSONObject(tokenizer)
        check(tokenizer.nextClean() == '\u0000')
        if (!message.has("id")) {
            check(message.has("event"))
            event(message)
            return
        }
        val id = message.getLong("id")
        val replies = synchronized(pending) { pending[id] } ?: return
        replies.trySend(message)
    }

    suspend fun call(
        operation: String,
        args: JSONObject = JSONObject(),
        timeout: Long = 10_000,
        progress: (Any) -> Unit = {},
    ): Any {
        currentCoroutineContext().ensureActive()
        val id = ids.incrementAndGet()
        val replies = Channel<JSONObject>(Channel.UNLIMITED)
        synchronized(pending) {
            if (closed) throw CoreError()
            pending[id] = replies
            outgoing.trySend(args.put("id", id).put("do", operation))
        }
        var done = false
        try {
            return withTimeoutOrNull(timeout) {
                for (message in replies) {
                    if (message.has("on")) {
                        progress(message.get("on"))
                        continue
                    }
                    done = true
                    if (message.has("error")) throw CoreError(message.optString("error"))
                    return@withTimeoutOrNull message.opt("ok") ?: throw CoreError()
                }
                throw CoreError()
            } ?: throw CoreError()
        } finally {
            synchronized(pending) {
                pending.remove(id)
                if (!done && !closed) outgoing.trySend(JSONObject().put("do", "cancel")
                    .put("id", ids.incrementAndGet()).put("of", id))
            }
        }
    }

    fun close() {
        val waiting = synchronized(pending) {
            if (closed) return
            closed = true
            pending.values.toList().also { pending.clear() }
        }
        outgoing.cancel()
        disconnected()
        for (channel in waiting) channel.close()
    }

    suspend fun awaitExit() {
        pipe.awaitExit()
        writer.join()
        reader.join()
    }

    fun kill() {
        close()
        pipe.kill()
    }
}
