package app.freeferry.core

import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily.UNIX
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout

private fun address(home: File) = UnixDomainSocketAddress.of(home.toPath().resolve("ipc"))

private fun withInstance(test: suspend (File) -> Unit) = fixture { home ->
    try {
        test(home)
    } finally {
        Instance.close()
    }
}

private fun withLock(test: suspend (File) -> Unit) = withInstance { home ->
    FileChannel.open(home.toPath().resolve("instance.lock"), CREATE, WRITE).use { channel ->
        channel.lock().use { test(home) }
    }
}

class InstanceTest {
    @Test fun staleSocketArgumentsAndRestart() = withInstance { dir ->
        val home = File(dir, "中 文")
        assertTrue(home.mkdir())
        ServerSocketChannel.open(UNIX).use { it.bind(address(home)) }
        val inbox = LinkedBlockingQueue<List<String>>()
        assertTrue(Instance.claim(home, arrayOf("first")) { inbox.add(it.toList()) })
        val args = arrayOf("", "路径 有空格", "一\r\n二", "--background", "🚢")
        assertFalse(Instance.claim(home, args) {})
        assertEquals(args.toList(), inbox.poll(2, TimeUnit.SECONDS))
        assertFalse(Instance.claim(home, emptyArray()) {})
        assertEquals(emptyList(), inbox.poll(2, TimeUnit.SECONDS))
        assertTrue(inbox.isEmpty())
        Instance.close()
        assertFalse(File(home, "ipc").exists())
        assertTrue(Instance.claim(home, emptyArray()) {})
    }

    @Test fun multipleLaunchesElectOneAndForwardAllOthers() = withInstance { home ->
        val inbox = LinkedBlockingQueue<String>()
        val launches = (1..10).map { it.toString() }
        val winners = coroutineScope {
            val start = CompletableDeferred<Unit>()
            val jobs = launches.map { id ->
                async(Dispatchers.IO) {
                    start.await()
                    Instance.claim(home, arrayOf(id)) { inbox.add(it.single()) }
                }
            }
            start.complete(Unit)
            jobs.awaitAll()
        }
        assertEquals(1, winners.count { it })
        until { inbox.size == launches.size - 1 }
        assertEquals(launches.filterIndexed { index, _ -> !winners[index] }.sorted(), inbox.sorted())
    }

    @Test fun partialPacketAndSlowCallbackDoNotBlockOthers() = withInstance { home ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val inbox = LinkedBlockingQueue<String>()
        assertTrue(Instance.claim(home, emptyArray()) {
            when (val arg = it.single()) {
                "slow" -> {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                "throw" -> error("failed")
                else -> inbox.add(arg)
            }
        })
        try {
            SocketChannel.open(address(home)).use { stalled ->
                stalled.write(ByteBuffer.wrap(byteArrayOf(0)))
                assertFalse(Instance.claim(home, arrayOf("slow")) {})
                assertTrue(entered.await(1, TimeUnit.SECONDS))
                assertFalse(Instance.claim(home, arrayOf("throw")) {})
                assertFalse(Instance.claim(home, arrayOf("正常")) {})
                assertEquals("正常", inbox.poll(1, TimeUnit.SECONDS))
                stalled.configureBlocking(false)
                val probe = ByteBuffer.allocate(1)
                until(3_000) { stalled.read(probe) == -1 }
            }
        } finally {
            release.countDown()
        }
    }

    @Test fun badPacketsAreDropped() = withInstance { home ->
        val inbox = LinkedBlockingQueue<List<String>>()
        assertTrue(Instance.claim(home, emptyArray()) { inbox.add(it.toList()) })
        suspend fun send(count: Int, length: Int, vararg bytes: Byte) {
            SocketChannel.open(address(home)).use { peer ->
                val packet = ByteBuffer.allocate(8 + bytes.size).putInt(count).putInt(length).put(bytes).flip()
                while (packet.hasRemaining()) peer.write(packet)
                peer.shutdownOutput()
                peer.configureBlocking(false)
                val ack = ByteBuffer.allocate(1)
                try {
                    until { peer.read(ack) != 0 }
                } catch (_: IOException) {
                    // 丢弃未读数据时系统也可能报连接重置。
                }
                assertEquals(0, ack.position())
            }
        }
        send(-1, 0)
        send(65, 0)
        send(1, -1)
        send(1, Int.MAX_VALUE)
        send(1, 2, 65)
        send(1, 1, -1)
        send(1, 1, 0)
        send(0, 0)
        assertFalse(Instance.claim(home, Array(65) { "" }) {})
        assertFalse(Instance.claim(home, arrayOf("字".repeat(40_000))) {})
        assertFalse(Instance.claim(home, arrayOf("ok")) {})
        assertEquals(listOf("ok"), inbox.poll(2, TimeUnit.SECONDS))
        assertTrue(inbox.isEmpty())
    }

    @Test fun retriesWhileOwnerStartsListening() = withLock { home ->
        coroutineScope {
            val second = async(Dispatchers.IO) { Instance.claim(home, emptyArray()) {} }
            delay(150)
            assertFalse(second.isCompleted)
            ServerSocketChannel.open(UNIX).use { listener ->
                listener.bind(address(home))
                withTimeout(3_000) {
                    runInterruptible(Dispatchers.IO) {
                        listener.accept().use { peer ->
                            val data = ByteBuffer.allocate(4)
                            while (data.hasRemaining()) check(peer.read(data) > 0)
                            assertEquals(0, data.getInt(0))
                            peer.write(ByteBuffer.wrap(byteArrayOf(1)))
                        }
                    }
                }
            }
            assertFalse(second.await())
        }
    }

    @Test fun unresponsiveOwnerCannotHoldUpSecondLaunch() = withLock { home ->
        ServerSocketChannel.open(UNIX).use { listener ->
            listener.bind(address(home))
            val start = System.nanoTime()
            assertFalse(Instance.claim(home, arrayOf("wait")) {})
            val elapsed = (System.nanoTime() - start) / 1_000_000
            assertTrue(elapsed in 1_000L..3_200L)
        }
    }
}
