package app.freeferry.core

import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import javax.crypto.SecretKey

internal interface WindowsApi {
    fun protect(bytes: ByteArray): ByteArray
    fun unprotect(bytes: ByteArray): ByteArray
    fun setRun(command: String?)
}

private const val MAX_BLOB = 16 * 1024

// SecretKeySpec 不支持主动销毁。只在后端存活期间缓存一份。
private class SessionKey(source: ByteArray) : SecretKey {
    private var bytes: ByteArray? = source.copyOf()
    override fun getAlgorithm() = "AES"
    override fun getFormat() = "RAW"
    @Synchronized override fun getEncoded() = checkNotNull(bytes).copyOf()
    @Synchronized override fun isDestroyed() = bytes == null

    @Synchronized override fun destroy() {
        bytes?.fill(0)
        bytes = null
    }
}

internal fun windowsKey(home: File, create: Boolean, api: WindowsApi): SecretKey? {
    val file = File(home, "key.bin")
    val path = file.toPath()
    fun read(): ByteArray? {
        // 只有确定文件不存在，才允许新建。
        if (Files.notExists(path, NOFOLLOW_LINKS)) return null
        check(Files.isRegularFile(path, NOFOLLOW_LINKS))
        val blob = retrySharingViolation { Files.newInputStream(path).use { it.readNBytes(MAX_BLOB + 1) } }
        check(blob.size in 1..MAX_BLOB)
        return api.unprotect(blob)
    }
    return runCatching {
        desktopKey(create, ::read, verifyValue = true, keep = ::SessionKey) { bytes ->
            val blob = api.protect(bytes)
            check(blob.size in 1..MAX_BLOB)
            file.writePrivate(blob, replace = false)
        }
    }.getOrNull()
}

internal fun windowsStore(home: File, app: File, api: WindowsApi = Win32()) =
    DesktopStore(home, { create -> windowsKey(home, create, api) }) { on ->
        api.setRun(if (on) "\"${app.absolutePath}\" --background" else null)
    }

fun Arena.systemDll(name: String): SymbolLookup {
    val root = Path.of(checkNotNull(System.getenv("SystemRoot")))
    check(root.isAbsolute)
    return SymbolLookup.libraryLookup(root.resolve("System32").resolve(name), this)
}

fun SymbolLookup.function(
    name: String, vararg args: MemoryLayout, result: MemoryLayout = JAVA_INT,
): MethodHandle = Linker.nativeLinker().downcallHandle(find(name).orElseThrow(), FunctionDescriptor.of(result, *args))

internal class Win32(
    private val subKey: String = """Software\Microsoft\Windows\CurrentVersion\Run""",
) : WindowsApi {
    companion object {
        // Win64 的预定义句柄由有符号 LONG 扩展而来。
        val HKCU: MemorySegment = MemorySegment.ofAddress(0x80000001.toInt().toLong())
        private const val REG_SZ = 1
        private const val UI_FORBIDDEN = 1
        private val entropy = "FreeFerry/subscriptions/v1".encodeToByteArray()
    }

    override fun setRun(command: String?) {
        Arena.ofConfined().use { arena ->
            val registry = arena.systemDll("advapi32.dll")
            val key = arena.allocateFrom(subKey, Charsets.UTF_16LE)
            val name = arena.allocateFrom("FreeFerry", Charsets.UTF_16LE)
            if (command == null) {
                val delete = registry.function("RegDeleteKeyValueW", ADDRESS, ADDRESS, ADDRESS)
                val status = delete.invokeWithArguments(HKCU, key, name)
                check(status == 0 || status == 2) // 已经没有这项。
            } else {
                val set = registry.function("RegSetKeyValueW", ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT)
                val data = arena.allocateFrom(command, Charsets.UTF_16LE)
                check(set.invokeWithArguments(HKCU, key, name, REG_SZ, data, data.byteSize().toInt()) == 0)
            }
        }
    }

    override fun protect(bytes: ByteArray) = crypt("CryptProtectData", bytes)
    override fun unprotect(bytes: ByteArray) = crypt("CryptUnprotectData", bytes)

    private fun crypt(name: String, bytes: ByteArray): ByteArray = Arena.ofConfined().use { arena ->
        check(ADDRESS.byteSize() == 8L)
        val call = arena.systemDll("crypt32.dll").function(name,
            ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
        val free = arena.systemDll("kernel32.dll").function("LocalFree", ADDRESS, result = ADDRESS)

        // Win64 DATA_BLOB 的 DWORD 和指针之间有 4 字节填充。
        fun blob(data: MemorySegment) = arena.allocate(16, 8).apply {
            set(JAVA_INT, 0, data.byteSize().toInt())
            set(ADDRESS, 8, data)
        }
        val extra = blob(arena.allocate(entropy.size.toLong()).copyFrom(MemorySegment.ofArray(entropy)))
        val output = arena.allocate(16, 8)
        val input = arena.allocate(bytes.size.toLong())
        try {
            input.copyFrom(MemorySegment.ofArray(bytes))
            val ok = call.invokeWithArguments(blob(input), NULL, extra, NULL, NULL, UI_FORBIDDEN, output)
            val pointer = output.get(ADDRESS, 8)
            check(pointer.address() != 0L)
            try {
                val size = output.get(JAVA_INT, 0).toLong()
                check(size in 1L..MAX_BLOB.toLong())
                val data = pointer.reinterpret(size)
                try {
                    check(ok != 0)
                    data.toArray(JAVA_BYTE)
                } finally {
                    data.fill(0)
                }
            } finally {
                free.invokeWithArguments(pointer)
            }
        } finally {
            input.fill(0)
        }
    }
}
