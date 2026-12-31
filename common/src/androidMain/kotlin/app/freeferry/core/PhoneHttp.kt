package app.freeferry.core

import java.io.InputStream
import java.io.OutputStream

internal class PhoneHttp(
    private val host: String,
    private val path: String,
    private val template: String,
    private val failure: String,
) {
    suspend fun handle(input: InputStream, output: OutputStream, submit: suspend (String) -> String?): Boolean {
        fun reject(status: String = "400 Bad Request"): Boolean {
            reply(output, status, phonePage(template, "", "failed", failure))
            return false
        }
        var left = 8192
        fun line(): String? {
            val line = StringBuilder()
            while (left-- > 0) {
                val c = input.read()
                if (c == 13) return if (input.read() == 10) line.toString() else null
                if (c !in 32..126 && c != 9) return null
                line.append(c.toChar())
            }
            return null
        }
        val request = line()?.split(' ') ?: return reject()
        if (request.size != 3 || request[1] != path) return reject("404 Not Found")
        if (request[2] != "HTTP/1.1" && request[2] != "HTTP/1.0") return reject()
        val headers = mutableMapOf<String, String>()
        while (true) {
            val header = line() ?: return reject()
            if (header.isEmpty()) break
            val split = header.indexOf(':')
            if (split <= 0) return reject()
            val key = header.substring(0, split).lowercase()
            if (key.any { !it.isLetterOrDigit() && it != '-' } || key in headers) return reject()
            headers[key] = header.substring(split + 1).trim()
        }
        if (headers["host"] != host || headers["origin"]?.let { it != "http://$host" } == true) {
            return reject("404 Not Found")
        }
        if ("transfer-encoding" in headers || "content-encoding" in headers || "expect" in headers) return reject()
        val size = headers["content-length"] ?: "0"
        if (size.isEmpty() || size.any { it !in '0'..'9' }) return reject()
        val length = size.toIntOrNull() ?: return reject("413 Payload Too Large")
        // 百分号编码最多把一个字节展开成三个，解码后另限 1 MiB。
        if (length > 3 * MAX_BYTES + 5) return reject("413 Payload Too Large")
        when (request[0]) {
            "GET" -> {
                if (length != 0) return reject()
                reply(output, "200 OK", phonePage(template, path, "form"))
            }
            "POST" -> {
                if (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase() !=
                    "application/x-www-form-urlencoded") return reject("415 Unsupported Media Type")
                val bytes = ByteArray(length)
                val value = try {
                    var offset = 0
                    while (offset < length) {
                        val n = input.read(bytes, offset, length - offset)
                        if (n <= 0) return reject()
                        offset += n
                    }
                    val form = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
                    form?.let(::formText)
                } finally {
                    bytes.fill(0)
                } ?: return reject()
                val reason = submit(value)
                val mode = if (reason == null) "sent" else "failed"
                reply(output, "200 OK", phonePage(template, path, mode, reason?.ifBlank { failure }.orEmpty()))
            }
            else -> return reject("405 Method Not Allowed")
        }
        return true
    }

    private fun reply(output: OutputStream, status: String, text: String) {
        val body = text.toByteArray()
        val headers = "HTTP/1.1 $status\r\nConnection: close\r\nCache-Control: no-store\r\n" +
            "Content-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
            // no-referrer 会让部分浏览器把表单 Origin 变成 null。
            "Referrer-Policy: same-origin\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; img-src data:; " +
            "form-action 'self'; frame-ancestors 'none'; base-uri 'none'\r\n\r\n"
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }
}
