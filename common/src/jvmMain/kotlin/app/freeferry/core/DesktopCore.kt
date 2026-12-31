package app.freeferry.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class DesktopCore : Core {
    @Volatile var client: CoreClient? = null
    private fun current() = client ?: throw CoreError()

    override suspend fun read(body: String) =
        current().call("read", JSONObject().put("body", body), 30_000) as JSONObject

    override suspend fun fetch(url: String, agent: String, via: Link?): Download {
        val args = JSONObject().put("url", url).put("agent", agent).put("via", via != null)
        val data = current().call("fetch", args, 30_000) as JSONObject
        return Download(data.getString("body"), data.optString("name"), data.optLong("used", -1),
            data.optLong("total", -1), data.optLong("expires", -1))
    }

    override suspend fun save(url: String, path: String, size: Long, via: Link?, progress: (Long) -> Unit): String {
        val args = JSONObject().put("url", url).put("path", path).put("size", size).put("via", via != null)
        // 无数据超时由内核计时，慢速下载没有总时限。
        val result = current().call("save", args, Long.MAX_VALUE) {
            progress((it as JSONObject).getLong("bytes"))
        } as JSONObject
        return result.getString("sha256")
    }

    override suspend fun delays(batch: List<Endpoint>, site: String, parallel: Int, result: (String, Int) -> Unit) {
        try {
            val nodes = withContext(Dispatchers.Default) {
                JSONArray().apply {
                    for (item in batch) put(JSONObject().put("id", item.node.id).put("proxy", JSONObject(item.proxy)))
                }
            }
            val args = JSONObject().put("nodes", nodes).put("url", site).put("parallel", parallel).put("timeout", TIMEOUT)
            val limit = 10_000L + (batch.size + parallel - 1) / parallel * TIMEOUT.toLong()
            current().call("delays", args, limit) {
                val pair = it as JSONArray
                result(pair.getString(0), pair.getInt(1))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 已返回的延迟仍然有效。
        }
    }

    override suspend fun bandwidth(proxy: String, url: String, account: (Traffic) -> Unit, progress: (Long, Long) -> Unit) =
        try {
            val args = JSONObject().put("proxy", proxy).put("url", url).put("max", BAND_MS)
            current().call("bandwidth", args, 25_000) {
                val data = it as JSONObject
                if (data.has("bytes")) progress(data.getLong("bytes"), data.getLong("ms"))
                else account(data.traffic())
            } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
}

internal fun JSONObject.traffic() = Traffic(getLong("down"), getLong("up"))
