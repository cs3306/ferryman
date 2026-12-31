package app.freeferry.core

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.security.SecureRandom
import java.util.UUID

/** 手动运行 WindowsCheckKt。没有 @Test，不会由单测触发。 */
fun main() {
    if (!isWindows) {
        println("跳过，仅在 Windows 运行")
        return
    }
    var passed = true
    fun step(title: String, test: () -> Boolean) {
        val ok = runCatching(test).getOrDefault(false)
        if (!ok) passed = false
        println((if (ok) "通过　" else "失败　") + title)
    }

    val subKey = """Software\FreeFerry-Check-${UUID.randomUUID()}"""
    val api = Win32(subKey)
    val plain = ByteArray(32)
    var ciphertext = byteArrayOf()
    try {
        SecureRandom().nextBytes(plain)
        step("DPAPI 加密") {
            ciphertext = api.protect(plain)
            ciphertext.isNotEmpty() && !ciphertext.contentEquals(plain)
        }
        step("DPAPI 解密并核对") {
            val recovered = api.unprotect(ciphertext)
            try {
                recovered.contentEquals(plain)
            } finally {
                recovered.fill(0)
            }
        }
    } finally {
        plain.fill(0)
    }

    try {
        val first = "\"C:\\测试 目录\\FreeFerry.exe\" --background"
        val moved = "\"C:\\新 目录\\FreeFerry.exe\" --background"
        step("在独立测试子键写入并读回 REG_SZ") {
            api.setRun(first)
            readValue(subKey) == first
        }
        step("修改路径并读回") {
            api.setRun(moved)
            readValue(subKey) == moved
        }
        step("删除值并确认不存在") {
            api.setRun(null)
            readValue(subKey) == null
        }
    } finally {
        step("清除测试子键") {
            Arena.ofConfined().use { arena ->
                val delete = arena.systemDll("advapi32.dll").function("RegDeleteKeyW", ADDRESS, ADDRESS)
                delete.invokeWithArguments(Win32.HKCU, arena.allocateFrom(subKey, Charsets.UTF_16LE)) == 0
            }
        }
    }
    check(passed) { "Windows 自检未全部通过" }
}

private fun readValue(subKey: String): String? = Arena.ofConfined().use { arena ->
    val read = arena.systemDll("advapi32.dll").function("RegGetValueW",
        ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
    val key = arena.allocateFrom(subKey, Charsets.UTF_16LE)
    val name = arena.allocateFrom("FreeFerry", Charsets.UTF_16LE)
    val data = arena.allocate(4096, 2)
    val size = arena.allocateFrom(JAVA_INT, data.byteSize().toInt())
    when (read.invokeWithArguments(Win32.HKCU, key, name, 2, NULL, data, size)) {
        0 -> data.getString(0, Charsets.UTF_16LE)
        2 -> null
        else -> error("测试值读取失败")
    }
}
