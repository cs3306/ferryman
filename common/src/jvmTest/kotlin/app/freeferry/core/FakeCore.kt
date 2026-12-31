package app.freeferry.core

import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun until(timeout: Long = 5_000, condition: () -> Boolean) {
    withTimeout(timeout) {
        while (!condition()) delay(10)
    }
}

internal class FakeCore(private val intercept: FakeCore.(JSONObject) -> Boolean = { false }) : CorePipe {
    private val requests = Pipe.open()
    private val responses = Pipe.open()
    override val input = Channels.newInputStream(responses.source())
    override val output = Channels.newOutputStream(requests.sink())
    private val writer = Channels.newOutputStream(responses.sink()).bufferedWriter()
    private val ended = CompletableDeferred<Unit>()
    private var run = 0
    val history = CopyOnWriteArrayList<JSONObject>()
    @Volatile var installed = false
    @Volatile var eof = false
    @Volatile var killed = false

    init {
        thread(isDaemon = true, name = "FakeCore") {
            try {
                Channels.newInputStream(requests.source()).bufferedReader().use { reader ->
                    send(JSONObject().put("event", "network").put("up", true))
                    while (true) {
                        val request = JSONObject(reader.readLine() ?: break)
                        history.add(request)
                        if (!intercept(request)) answer(request)
                    }
                    eof = true
                }
            } catch (_: IOException) {
                // 测试主动断开管道。
            } finally {
                responses.sink().close()
                ended.complete(Unit)
            }
        }
    }

    fun calls(operation: String) = history.filter { it.getString("do") == operation }

    @Synchronized
    fun send(message: JSONObject) {
        writer.write(message.toString())
        writer.write("\n")
        writer.flush()
    }

    fun reply(request: JSONObject, data: Any, field: String = "ok") =
        send(JSONObject().put("id", request.getLong("id")).put(field, data))

    private fun answer(request: JSONObject) {
        val result: Any = when (request.getString("do")) {
            "hello" -> JSONObject().put("version", "Fake")
            "helper" -> JSONObject().put("installed", installed)
            "install", "uninstall" -> {
                installed = request.getString("do") == "install"
                true
            }
            "read" -> JSONObject().put("nodes", JSONArray(List(2) {
                JSONObject().put("id", "n$it").put("name", "节点$it").put("protocol", "test")
                    .put("proxy", JSONObject().put("number", it).toString())
            }))
            "fetch" -> JSONObject().put("body", "test").put("name", "测试")
            "start" -> {
                if (request.optBoolean("tun") && !installed) return reply(request, "tun", "error")
                JSONObject().put("port", 7900).put("run", ++run)
            }
            "delay" -> 20
            "delays" -> {
                val nodes = request.getJSONArray("nodes")
                for (i in 0 until nodes.length()) {
                    val node = nodes.getJSONObject(i)
                    node.getJSONObject("proxy")
                    reply(request, JSONArray().put(node.getString("id")).put(10 + i), "on")
                }
                true
            }
            "bandwidth" -> {
                reply(request, JSONObject().put("bytes", 2_500_000).put("ms", 2_500), "on")
                reply(request, JSONObject().put("down", 31).put("up", 9), "on")
                true
            }
            "traffic" -> JSONObject().put("down", 0).put("up", 0)
            "get" -> "ip=192.0.2.5\n"
            "running", "stop", "system", "cancel" -> true
            else -> return reply(request, "unknown", "error")
        }
        reply(request, result)
    }

    fun crash() {
        responses.sink().close()
        requests.source().close()
    }

    override suspend fun awaitExit() = ended.await()

    override fun kill() {
        killed = true
        crash()
    }
}
