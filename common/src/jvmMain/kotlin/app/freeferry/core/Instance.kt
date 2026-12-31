package app.freeferry.core

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily.UNIX
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.Semaphore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

object Instance : AutoCloseable {
    private const val MAX_ARGS = 64
    private const val MAX_BYTES = 96 * 1024
    private var owner: Owner? = null

    fun claim(home: File, args: Array<String>, received: (Array<String>) -> Unit): Boolean {
        val deadline = System.nanoTime() + 2_950_000_000L
        val dir = home.toPath()
        val socket = dir.resolve("ipc")
        synchronized(this) {
            // 有些系统关掉同一文件的第二个描述符也会丢掉第一把锁。
            if (owner == null) {
                Files.createDirectories(dir)
                val channel = FileChannel.open(dir.resolve("instance.lock"), CREATE, WRITE)
                try {
                    val lock = try {
                        channel.tryLock()
                    } catch (_: OverlappingFileLockException) {
                        null
                    }
                    if (lock != null) {
                        val first = Owner(lock, socket)
                        first.listen(received)
                        owner = first
                        return true
                    }
                } finally {
                    if (owner == null) channel.close()
                }
            }
        }
        try {
            forward(socket, args, deadline)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            // 交付失败也不能再开一份。
        }
        return false
    }

    @Synchronized
    override fun close() {
        val first = owner ?: return
        owner = null
        first.close()
    }

    private class Owner(private val lock: FileLock, private val path: Path) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val slots = Semaphore(32)
        private var server: ServerSocketChannel? = null

        fun listen(received: (Array<String>) -> Unit) {
            try {
                retrySharingViolation { Files.deleteIfExists(path) }
                val listener = ServerSocketChannel.open(UNIX)
                server = listener
                listener.bind(UnixDomainSocketAddress.of(path))
                scope.launch {
                    while (isActive) {
                        val peer = try {
                            runInterruptible { listener.accept() }
                        } catch (_: IOException) {
                            break
                        }
                        if (!slots.tryAcquire()) {
                            runCatching { peer.close() }
                            continue
                        }
                        launch {
                            try {
                                val args = withTimeoutOrNull(1_500) { runInterruptible { peer.use(::receive) } }
                                if (args != null) received(args)
                            } catch (_: Exception) {
                                // 参数和回调异常可能含有订阅。
                            }
                        }.invokeOnCompletion {
                            slots.release()
                            runCatching { peer.close() }
                        }
                    }
                }
            } catch (_: Exception) {
                // 路径超出 AF_UNIX 限制时仍然持锁，保证只开一份。
                server?.close()
                server = null
            }
        }

        fun close() {
            scope.cancel()
            try {
                server?.close()
                if (server != null) runCatching { retrySharingViolation { Files.deleteIfExists(path) } }
            } finally {
                // 锁文件留在原地，免得下次锁住另一个文件。
                lock.channel().close()
            }
        }
    }

    // 每个连接只收一包，个数和各项字节数均为大端 Int。读到半关闭才确认。
    private fun receive(peer: SocketChannel): Array<String> {
        val input = DataInputStream(Channels.newInputStream(peer).buffered())
        val count = input.readInt()
        require(count in 0..MAX_ARGS)
        var remaining = MAX_BYTES
        val args = Array(count) {
            val length = input.readInt()
            require(length in 0..remaining)
            remaining -= length
            val bytes = ByteArray(length)
            input.readFully(bytes)
            require(0.toByte() !in bytes)
            bytes.decodeToString(throwOnInvalidSequence = true)
        }
        require(input.read() == -1)
        peer.write(ByteBuffer.wrap(byteArrayOf(1)))
        return args
    }

    private fun forward(path: Path, args: Array<String>, deadline: Long) {
        require(args.size <= MAX_ARGS)
        val packet = ByteBuffer.allocate(MAX_BYTES + 4 * (args.size + 1)).putInt(args.size)
        for (arg in args) {
            require(arg.length <= MAX_BYTES && '\u0000' !in arg)
            val bytes = arg.encodeToByteArray(throwOnInvalidSequence = true)
            packet.putInt(bytes.size).put(bytes)
        }
        packet.flip()
        val address = UnixDomainSocketAddress.of(path)
        Selector.open().use { selector ->
            while (deadline - System.nanoTime() > 0) {
                SocketChannel.open(UNIX).use attempt@{ peer ->
                    peer.configureBlocking(false)
                    fun await(op: Int) {
                        val remaining = deadline - System.nanoTime()
                        check(remaining > 0)
                        peer.register(selector, op)
                        selector.select((remaining / 1_000_000).coerceAtLeast(1))
                        selector.selectedKeys().clear()
                    }

                    try {
                        if (!peer.connect(address)) {
                            while (!peer.finishConnect()) await(SelectionKey.OP_CONNECT)
                        }
                    } catch (_: IOException) {
                        Thread.sleep(30)
                        return@attempt
                    }
                    // 连上以后不重发，避免已经收下但确认丢了时重复导入。
                    while (packet.hasRemaining()) {
                        if (peer.write(packet) == 0) await(SelectionKey.OP_WRITE)
                    }
                    peer.shutdownOutput()
                    val ack = ByteBuffer.allocate(1)
                    while (peer.read(ack) == 0) await(SelectionKey.OP_READ)
                    check(ack.position() == 1 && ack.get(0) == 1.toByte())
                    return
                }
            }
        }
    }
}
