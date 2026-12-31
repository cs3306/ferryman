package app.freeferry.core

internal fun formText(form: String): String? {
    if (!form.startsWith("text=") || '&' in form) return null
    val text = decodePart(form.drop(5), form = true) ?: return null
    return text.takeIf { it.isNotBlank() && it.length <= MAX_BYTES && it.encodeToByteArray().size <= MAX_BYTES }
}

internal fun phonePage(template: String, path: String, mode: String, reason: String = ""): String {
    val escaped = reason.take(512).replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
    val page = template.replace("{{action}}", path).replace("{{mode}}", mode)
    if ("{{reason}}" in page) return page.replace("{{reason}}", escaped)
    if (escaped.isEmpty()) return page
    val at = page.lastIndexOf("</body>", ignoreCase = true).takeIf { it >= 0 } ?: page.length
    return page.substring(0, at) + "<p>$escaped</p>" + page.substring(at)
}
