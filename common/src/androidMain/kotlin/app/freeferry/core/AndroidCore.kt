package app.freeferry.core

import app.freeferry.kernel.BandwidthListener
import app.freeferry.kernel.DelayListener
import app.freeferry.kernel.Kernel
import app.freeferry.kernel.ProgressListener
import app.freeferry.kernel.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object AndroidCore : Core {
    override suspend fun read(body: String) = JSONObject(Kernel.read(body))

    override suspend fun fetch(url: String, agent: String, via: Link?): Download = withContext(Dispatchers.IO) {
        val d = if (via == null) Kernel.fetch(url, agent) else (via as AndroidLink).session.fetch(url, agent)
        Download(d.body, d.name, d.used, d.total, d.expires)
    }

    override suspend fun save(url: String, path: String, size: Long, via: Link?, progress: (Long) -> Unit): String =
        probe({ emit ->
            val listener = object : ProgressListener {
                override fun progress(bytes: Long, elapsedMillis: Long) = emit(bytes)
            }
            if (via == null) Kernel.save(this, url, path, size, listener)
            else (via as AndroidLink).session.save(this, url, path, size, listener)
        }, progress)

    override suspend fun delays(batch: List<Endpoint>, site: String, parallel: Int, result: (String, Int) -> Unit) {
        measure<Pair<String, Int>>({ emit ->
            val nodes = batch.joinToString(",", "[", "]") {
                """{"id":${JSONObject.quote(it.node.id)},"proxy":${it.proxy}}"""
            }
            delays(nodes, site, parallel, TIMEOUT, object : DelayListener {
                override fun result(id: String, millis: Int) = emit(id to millis)
            })
        }) { (id, ms) -> result(id, ms) }
    }

    override suspend fun bandwidth(proxy: String, url: String, account: (Traffic) -> Unit, progress: (Long, Long) -> Unit) =
        measure<Pair<Long, Long>>({ emit ->
            bandwidth(proxy, url, BAND_MS, object : BandwidthListener {
                override fun progress(bytes: Long, elapsedMillis: Long) = emit(bytes to elapsedMillis)
                override fun traffic(down: Long, up: Long) = account(Traffic(down, up))
            })
        }) { (bytes, ms) -> progress(bytes, ms) }
}

private suspend fun <T> measure(action: Test.((T) -> Unit) -> Unit, accept: (T) -> Unit): Boolean = try {
    probe(action, accept)
    true
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: LinkageError) {
    false
} catch (_: Exception) {
    false
}

// 原生调用会阻塞，取消必须能从另一个线程送进去。
private suspend fun <T, R> probe(action: Test.((T) -> Unit) -> R, accept: (T) -> Unit): R = supervisorScope {
    val test = Kernel.newTest()
    val results = Channel<T>(Channel.UNLIMITED)
    val result = async(Dispatchers.IO) {
        try {
            test.action { results.trySend(it) }
        } finally {
            results.close()
        }
    }
    try {
        for (value in results) accept(value)
        result.await()
    } finally {
        if (!isActive || !result.isCompleted) runCatching { test.cancel() }
    }
}
