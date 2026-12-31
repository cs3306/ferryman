package app.freeferry.core

import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey

private fun security(command: String): String {
    val process = ProcessBuilder("/usr/bin/security", "-i").redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        process.outputStream.bufferedWriter().use { it.write(command + "\n") }
        check(process.waitFor(3, TimeUnit.SECONDS))
        return process.inputStream.bufferedReader().use { it.readText() }
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}

internal fun keychain(create: Boolean): SecretKey? {
    val item = "-s FreeFerry -a subscriptions"
    fun find(): ByteArray? {
        val output = security("find-generic-password $item -w")
        val encoded = Regex("""(?m)^(?:security> )*([A-Za-z0-9+/]{43}=)\s*$""").find(output)?.groupValues?.get(1)
            ?: return null
        return Base64.getDecoder().decode(encoded)
    }
    // 同名项不能更新，若别人抢先建好，以钥匙串重读的为准。
    return desktopKey(create, ::find, verifyValue = false) { bytes ->
        security("add-generic-password $item -w ${Base64.getEncoder().encodeToString(bytes)}")
    }
}

internal class LaunchAgent(
    private val app: File,
    directory: File = File(System.getProperty("user.home"), "Library/LaunchAgents"),
) : (Boolean) -> Unit {
    private val file = File(directory, "app.freeferry.plist")

    override fun invoke(on: Boolean) {
        if (!on) {
            Files.deleteIfExists(file.toPath())
            return
        }
        val path = app.absolutePath
        val command = if (path.endsWith(".app", ignoreCase = true))
            listOf("/usr/bin/open", "-g", "-a", path, "--args") else listOf(path)
        val args = (command + "--background").joinToString("") { "<string>${xml(it)}</string>" }
        val plist = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0"><dict>
                <key>Label</key><string>app.freeferry</string>
                <key>ProgramArguments</key><array>$args</array>
                <key>RunAtLoad</key><true/>
            </dict></plist>
        """.trimIndent()
        if (!file.exists() || file.readText() != plist) file.writePrivate(plist.toByteArray())
    }

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
