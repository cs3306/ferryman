package app.freeferry.core

import org.json.JSONObject

internal class Download(val body: String, val name: String, val used: Long, val total: Long, val expires: Long)

internal interface UpdateNetwork {
    suspend fun fetch(url: String, agent: String, via: Link?): Download
    suspend fun save(url: String, path: String, size: Long, via: Link?, progress: (Long) -> Unit): String
}

internal interface Core : UpdateNetwork {
    suspend fun read(body: String): JSONObject
    suspend fun delays(batch: List<Endpoint>, site: String, parallel: Int, result: (String, Int) -> Unit)
    suspend fun bandwidth(proxy: String, url: String, account: (Traffic) -> Unit, progress: (Long, Long) -> Unit): Boolean
}

internal interface Link {
    suspend fun start(proxy: String)
    suspend fun delay(url: String): Int
    suspend fun running(): Boolean
    suspend fun get(url: String, max: Int): String
    suspend fun traffic(): Traffic
    suspend fun verified() {}
    fun retire()
}
