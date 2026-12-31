package app.freeferry.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val IDLE_MS = 10 * 60_000L

class PhoneLink(val url: String, val qr: List<BooleanArray>)

private class Lan(val ip: Inet4Address, val prefix: Int) {
    fun contains(peer: InetAddress): Boolean {
        if (peer !is Inet4Address || !peer.isSiteLocalAddress) return false
        val local = ip.address
        val remote = peer.address
        for (i in 0 until prefix) {
            val mask = 128 ushr (i % 8)
            if ((local[i / 8].toInt() xor remote[i / 8].toInt()) and mask != 0) return false
        }
        return true
    }
}

class PhoneReceiver(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listener: ServerSocket? = null
    private var client: Socket? = null
    private var serving: Job? = null

    @Suppress("DEPRECATION")
    private fun lan(): Lan? {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return null
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            val links = cm.getLinkProperties(network)?.linkAddresses ?: continue
            for (link in links) {
                val ip = link.address
                if (ip is Inet4Address && ip.isSiteLocalAddress && link.prefixLength in 1..32) {
                    return Lan(ip, link.prefixLength)
                }
            }
        }
        return null
    }

    /** receive 返回 null 表示成功，失败时返回给手机看的原因。回调在 IO 线程执行。 */
    @Synchronized
    fun open(
        html: String,
        failure: String = "提交失败，请重试",
        timeout: String = "等待电视处理超时",
        ended: () -> Unit = {},
        receive: suspend (String) -> String?,
    ): PhoneLink? {
        close()
        return try {
            val home = lan() ?: return null
            val path = "/" + ByteArray(24).also { SecureRandom().nextBytes(it) }
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            val server = ServerSocket()
            listener = server
            server.bind(InetSocketAddress(home.ip, 0), 4)
            val host = "${home.ip.hostAddress}:${server.localPort}"
            val url = "http://$host$path"
            val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 1, 1)
            val qr = List(matrix.height) { y -> BooleanArray(matrix.width) { x -> matrix.get(x, y) } }
            val http = PhoneHttp(host, path, html, failure)
            serving = scope.launch {
                serve(server, home, http, ended) { text ->
                    val result = scope.async { runCatching { receive(text) }.getOrDefault(failure) }
                    try {
                        // 即使界面回调阻塞，也要按时给手机答复。
                        val reply = withTimeoutOrNull(30_000) { Result.success(result.await()) }
                        if (reply == null) timeout else reply.getOrNull()
                    } finally {
                        result.cancel()
                    }
                }
            }
            PhoneLink(url, qr)
        } catch (_: Exception) {
            close()
            null
        }
    }

    private suspend fun serve(
        server: ServerSocket, home: Lan, http: PhoneHttp, ended: () -> Unit, submit: suspend (String) -> String?,
    ) {
        var expires = SystemClock.elapsedRealtime() + IDLE_MS
        try {
            while (!server.isClosed) {
                val left = expires - SystemClock.elapsedRealtime()
                if (left <= 0) break
                server.soTimeout = left.coerceAtMost(5000).toInt()
                val socket = try { server.accept() } catch (_: SocketTimeoutException) { null }
                val current = lan()
                if (current?.ip != home.ip || current.prefix != home.prefix || SystemClock.elapsedRealtime() >= expires) {
                    socket?.close()
                    break
                }
                if (socket == null) continue
                val accepted = runCatching {
                    socket.use {
                        if (!home.contains(it.inetAddress)) return@use false
                        synchronized(this) {
                            if (listener !== server) return@use false
                            client = socket
                        }
                        var deadline = scope.launch {
                            delay(minOf(5000L, expires - SystemClock.elapsedRealtime()))
                            runCatching { socket.close() }
                        }
                        try {
                            it.soTimeout = 3000
                            http.handle(it.getInputStream().buffered(), it.getOutputStream()) { text ->
                                deadline.cancel()
                                deadline = scope.launch {
                                    delay(35_000)
                                    runCatching { socket.close() }
                                }
                                check(synchronized(this) { listener === server && SystemClock.elapsedRealtime() < expires })
                                submit(text)
                            }
                        } finally {
                            deadline.cancel()
                            synchronized(this) { if (client === socket) client = null }
                        }
                    }
                }.getOrDefault(false)
                if (accepted) expires = SystemClock.elapsedRealtime() + IDLE_MS
            }
        } catch (_: Exception) {
            // close 会打断 accept，不能把套接字信息带出接收器。
        } finally {
            val mine = synchronized(this) {
                runCatching { server.close() }
                (listener === server).also { if (it) listener = null }
            }
            if (mine) ended()
        }
    }

    @Synchronized
    fun close() {
        serving?.cancel()
        serving = null
        runCatching { listener?.close() }
        runCatching { client?.close() }
        listener = null
        client = null
    }
}
