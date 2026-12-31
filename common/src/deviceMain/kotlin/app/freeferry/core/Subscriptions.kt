package app.freeferry.core

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal class Document(
    val url: String?,
    val body: String,
    val title: String,
    var custom: String,
    val at: Long,
    val header: Quota?,
)

private class Entry(val doc: Document, val catalog: Catalog) {
    var problem: Problem? = null
    var failedAt: Long? = null
    var updating = false

    fun source() = Source(
        catalog.sourceId, doc.custom.ifEmpty { doc.title }.ifEmpty { doc.url?.let(::subscriptionHost).orEmpty() },
        doc.url != null, catalog.endpoints.size, catalog.skipped, catalog.quota,
        doc.at.takeIf { doc.url != null }, updating, problem,
    )
}

private class Rejected(val problem: Problem) : Exception()

private suspend fun Core.parse(id: String, doc: Document): Entry {
    if (doc.body.isBlank()) throw Rejected(Problem.Empty)
    if (doc.body.length > MAX_BODY) throw Rejected(Problem.TooLarge)
    val catalog = try {
        val data = read(doc.body)
        val result = Catalog(id, data.optInt("skipped").coerceAtLeast(0), doc.header)
        val nodes = data.getJSONArray("nodes")
        for (i in 0 until nodes.length()) {
            val node = nodes.getJSONObject(i)
            result.accept(node.getString("id"), node.optString("name"), node.getString("protocol"),
                node.getString("proxy"))
        }
        result
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw Rejected(Problem.Unrecognized)
    }
    catalog.problem?.let { throw Rejected(it) }
    return Entry(doc, catalog)
}

private suspend fun Core.downloadDocument(url: String, agent: String, via: Link?): Document {
    val result = try {
        fetch(url, agent, via)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        val message = e.message.orEmpty()
        val code = message.removePrefix("status:").toIntOrNull()
        val problem = when {
            message == "too-large" -> Problem.TooLarge
            message.startsWith("status:") && code != null && code in 100..599 -> Problem.Refused(code)
            else -> Problem.Unreachable
        }
        throw Rejected(problem)
    }
    // 总量和到期写 0 的意思是不限
    val quota = Quota(result.used.takeIf { it >= 0 }, result.total.takeIf { it > 0 },
        result.expires.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000))
    return Document(url, result.body, sourceName(result.name), "", System.currentTimeMillis(), quota)
}

internal class Subscriptions(
    private val backend: CoroutineScope,
    private val core: Core,
    private val store: Storage,
    private val version: String,
    private val listed: MutableStateFlow<List<Source>>,
    private val proxy: () -> Link?,
    private val changed: () -> Unit,
) {
    private val entries = linkedMapOf<String, Entry>()
    private val downloads = mutableMapOf<String, Deferred<Problem?>>()
    private val adding = mutableMapOf<String, Deferred<AddResult>>()

    fun endpoints() = buildMap {
        for (entry in this@Subscriptions.entries.values) {
            for (item in entry.catalog.endpoints) put(item.node.id, item)
        }
    }

    suspend fun restore() {
        for (id in store.savedIds()) {
            if (id in entries) continue
            val doc = store.read(id) ?: continue
            val entry = try {
                core.parse(id, doc)
            } catch (_: Rejected) {
                continue
            } catch (_: LinkageError) {
                continue
            }
            entry.failedAt = store.failureAt(id)
            if (entry.failedAt != null) entry.problem = store.problem(id)
            entries[id] = entry
        }
        publish()
    }

    private fun publish() {
        listed.value = entries.values.map { it.source() }
    }

    private fun install(entry: Entry): Problem? {
        val id = entry.catalog.sourceId
        if (!store.write(id, entry.doc)) entry.problem = Problem.CannotSave
        store.failure(id, null)
        entries[id] = entry
        publish()
        changed()
        return entry.problem
    }

    private suspend fun download(id: String, url: String): Entry {
        var previous: Problem? = null
        for (agent in listOf("FreeFerry/$version clash.meta", "v2rayN")) {
            val doc = try {
                withContext(Dispatchers.IO) { core.downloadDocument(url, agent, null) }
            } catch (failure: Rejected) {
                previous?.let { throw Rejected(it) }
                if (failure.problem == Problem.TooLarge) throw failure
                val session = proxy() ?: throw failure
                withContext(Dispatchers.IO) { core.downloadDocument(url, agent, session) }
            }
            try {
                return withContext(Dispatchers.IO) { core.parse(id, doc) }
            } catch (failure: Rejected) {
                if (failure.problem == Problem.TooLarge) throw failure
                if (previous !is Problem.Unsupported) previous = failure.problem
            }
        }
        throw Rejected(previous ?: Problem.Unrecognized)
    }

    suspend fun add(input: String, name: String?): AddResult {
        val raw = input.trim().removePrefix("\uFEFF").trim()
        val request = importRequest(raw)
        val body = request?.input ?: input
        val url = request?.input?.takeIf { subscriptionHost(it) != null }
        if (url != null) {
            val existing = entries.values.firstOrNull { it.doc.url == url }
            if (existing != null) {
                val id = existing.catalog.sourceId
                val problem = update(id)
                return if (problem == Problem.CannotSave) AddResult.Failed(problem) else AddResult.Existing(id)
            }
            adding[url]?.let { pending ->
                return when (val result = pending.await()) {
                    is AddResult.Added -> AddResult.Existing(result.sourceId)
                    else -> result
                }
            }
        }
        val custom = sourceName(name.orEmpty()).ifEmpty { request?.name.orEmpty() }
        val task = backend.async {
            try {
                val id = UUID.randomUUID().toString()
                val entry = if (url != null) download(id, url) else withContext(Dispatchers.IO) {
                    core.parse(id, Document(null, body, "", "", System.currentTimeMillis(), null))
                }
                entry.doc.custom = custom
                val problem = install(entry)
                if (problem != null) AddResult.Failed(problem)
                else AddResult.Added(id, entry.catalog.endpoints.size, entry.catalog.skipped)
            } catch (failure: Rejected) {
                AddResult.Failed(failure.problem)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                AddResult.Failed(Problem.Failed)
            } catch (_: Exception) {
                AddResult.Failed(Problem.Failed)
            } finally {
                if (url != null) adding.remove(url)
            }
        }
        if (url != null) adding[url] = task
        val result = task.await()
        if (url != null || result != AddResult.Failed(Problem.Unrecognized)) return result
        return linkIn(raw)?.let { add(it, name) } ?: result
    }

    fun refreshDue() {
        val now = System.currentTimeMillis()
        for ((id, entry) in entries) {
            if (entry.doc.url != null && updateDue(now, entry.doc.at, entry.failedAt)) startUpdate(id, entry)
        }
    }

    suspend fun update(id: String): Problem? {
        val old = entries[id] ?: return Problem.NoSource
        if (old.doc.url == null) return Problem.Unrecognized
        return startUpdate(id, old).await()
    }

    private fun startUpdate(id: String, old: Entry): Deferred<Problem?> {
        downloads[id]?.let { return it }
        old.updating = true
        publish()
        return backend.async {
            try {
                val incoming = download(id, checkNotNull(old.doc.url))
                // 下载途中可能改过名字或删除了整份订阅。
                if (entries[id] !== old) return@async Problem.NoSource
                incoming.doc.custom = old.doc.custom
                install(incoming)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (entries[id] !== old) return@async Problem.NoSource
                val reason = (failure as? Rejected)?.problem ?: Problem.Failed
                old.problem = reason
                old.failedAt = System.currentTimeMillis()
                store.failure(id, old.failedAt, reason)
                reason
            } finally {
                old.updating = false
                downloads.remove(id)
                publish()
            }
        }.also { downloads[id] = it }
    }

    fun rename(id: String, name: String) {
        val entry = entries[id] ?: return
        entry.doc.custom = sourceName(name)
        if (!store.write(id, entry.doc)) entry.problem = Problem.CannotSave
        else if (entry.problem == Problem.CannotSave) entry.problem = null
        publish()
    }

    fun remove(id: String) {
        if (entries.remove(id) == null) return
        store.remove(id)
        publish()
        changed()
    }
}
