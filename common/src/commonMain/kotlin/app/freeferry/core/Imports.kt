package app.freeferry.core

import kotlin.io.encoding.Base64

/** 链接和手机送来的文字。 */
internal const val MAX_BYTES = 1024 * 1024

/** 一份订阅的正文，跟内核下载的上限一致。 */
internal const val MAX_BODY = 10 * 1024 * 1024
private val protocols = setOf(
    "vless", "vmess", "trojan", "ss", "ssr", "hysteria", "hysteria2", "hy2",
    "tuic", "anytls", "wireguard", "wg", "socks", "socks5", "naive+https", "mieru",
)
private val invalidEscape = Regex("""%(?![0-9a-fA-F]{2})""")
private val forbidden = Regex("""(?i)(?:^|[^a-z0-9])(?:file|content|javascript|data|intent|vbscript):""")

internal fun decodePart(value: String, form: Boolean = false): String? {
    if ('%' !in value) return if (form) value.replace('+', ' ') else value
    val bytes = value.encodeToByteArray()
    var i = 0
    var n = 0
    while (i < bytes.size) {
        val c = bytes[i++].toInt()
        bytes[n++] = when {
            c == '%'.code -> {
                if (i + 2 > bytes.size) return null
                val a = bytes[i++].toInt().toChar().digitToIntOrNull(16) ?: return null
                val b = bytes[i++].toInt().toChar().digitToIntOrNull(16) ?: return null
                (a * 16 + b).toByte()
            }
            form && c == '+'.code -> 32
            else -> c.toByte()
        }
    }
    return runCatching { bytes.decodeToString(endIndex = n, throwOnInvalidSequence = true) }.getOrNull()
}

internal fun subscriptionHost(url: String): String? {
    if (url.substringBefore("://").lowercase() !in listOf("http", "https")) return null
    if (url.any { it.isWhitespace() || it.isISOControl() || it == '\\' || it.category == CharCategory.FORMAT } ||
        invalidEscape.containsMatchIn(url)) return null
    val decoded = decodePart(url) ?: return null
    if (decoded.any { it.isISOControl() || it == '\\' } || forbidden.containsMatchIn(decoded)) return null
    val authority = url.substringAfter("://", "").takeWhile { it !in "/?#" }
    val host = if (authority.startsWith('[')) {
        val literal = authority.substringAfter('[').substringBefore(']')
        if (':' !in literal || !isIpLiteral(literal) || ']' !in authority) return null
        "[$literal]"
    } else {
        val domain = authority.substringBefore(':')
        if (domain.length !in 1..253 || domain.removeSuffix(".").split('.').any { label ->
                label.length !in 1..63 || label.first() == '-' || label.last() == '-' ||
                    label.any { !it.isLetterOrDigit() && it != '-' }
            }) return null
        domain
    }
    val rest = authority.removePrefix(host)
    if (rest.isNotEmpty() && (!rest.startsWith(':') || rest.drop(1).any { it !in '0'..'9' } ||
            rest.drop(1).toIntOrNull() !in 1..65535)) return null
    return host
}

private val webLink = Regex("""(?i)https?://[^\s"'<>（）【】「」，。；]+""")

/** 连着说明文字一起复制过来的：「订阅地址 https://…，请勿外传」。有两个链接就不猜。 */
internal fun linkIn(text: String): String? =
    webLink.findAll(text.take(4096)).map { it.value }.distinct().singleOrNull()?.takeIf { it != text && importRequest(it) != null }

fun importRequest(uri: String): ImportRequest? {
    if (uri.length > MAX_BYTES) return null
    val text = uri.trim()
    if (text.any { it.isISOControl() }) return null
    val scheme = text.substringBefore("://").lowercase()
    val rest = text.substringAfter("://", "")
    if (rest.isEmpty()) return null
    if (scheme in protocols) {
        val node = rest.substringBefore('#')
        if (node.isBlank() || invalidEscape.containsMatchIn(text)) return null
        val decoded = decodePart(node) ?: return null
        if (decoded.any { it.isISOControl() } || forbidden.containsMatchIn(decoded)) return null
        return ImportRequest(text, null)
    }
    if (scheme == "http" || scheme == "https") {
        return if (subscriptionHost(text) != null) ImportRequest(text, null) else null
    }

    val path = rest.substringBefore('#')
    val fragment = decodePart(rest.substringAfter('#', "")) ?: return null
    var name = fragment
    val url = when (scheme) {
        "sub" -> {
            val encoded = decodePart(path.substringBefore('?')) ?: return null
            runCatching {
                Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
                    .decode(encoded.replace('-', '+').replace('_', '/'))
                    .decodeToString(throwOnInvalidSequence = true)
            }.getOrNull() ?: return null
        }
        "hiddify" -> {
            if (!path.startsWith("import/", true)) return null
            val value = path.substringAfter('/')
            if ("://" in value) value else decodePart(value) ?: return null
        }
        else -> {
            val action = when (scheme) {
                "clash", "clashmeta", "mihomo" -> "install-config"
                "sing-box" -> "import-remote-profile"
                "v2rayng" -> "install-sub"
                "freeferry" -> "import"
                else -> return null
            }
            if (!path.substringBefore('?').removeSuffix("/").equals(action, true)) return null
            val fields = mutableMapOf<String, String>()
            for (pair in path.substringAfter('?', "").splitToSequence('&')) {
                val key = decodePart(pair.substringBefore('='))?.lowercase() ?: return null
                val value = decodePart(pair.substringAfter('=', "")) ?: return null
                if (key in fields || fields.size >= 32) return null
                fields[key] = value
            }
            name = fields["name"]?.takeIf { it.isNotBlank() } ?: fragment
            fields["url"] ?: return null
        }
    }
    if (subscriptionHost(url) == null) return null
    return ImportRequest(url, sourceName(name).ifBlank { null })
}
