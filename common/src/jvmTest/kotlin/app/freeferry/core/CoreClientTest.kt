package app.freeferry.core

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

class CoreClientTest {
    @Test fun saveUsesKernelProgressErrorCodesAndCancellation() = fixture { home ->
        val pipe = FakeCore { true }
        val client = CoreClient(pipe, {}, {})
        val core = DesktopCore()
        core.client = client
        val path = home.resolve("setup.exe.part").absolutePath
        val url = "https://example.test/setup.exe"
        try {
            coroutineScope {
                val progress = mutableListOf<Long>()
                val result = async { core.save(url, path, 7, null) { progress.add(it) } }
                until { pipe.calls("save").isNotEmpty() }
                val request = pipe.calls("save").single()
                assertEquals(path, request.getString("path"))
                assertEquals(url, request.getString("url"))
                assertEquals(7L, request.getLong("size"))
                assertEquals(false, request.getBoolean("via"))
                pipe.reply(request, JSONObject().put("bytes", 3).put("ms", 5), "on")
                pipe.reply(request, JSONObject().put("sha256", "test"))
                assertEquals("test", result.await())
                assertEquals(listOf(3L), progress)

                val full = async { assertFailsWith<CoreError> { core.save(url, path, 7, null) {} } }
                until { pipe.calls("save").size == 2 }
                pipe.reply(pipe.calls("save").last(), "space", "error")
                assertEquals("space", full.await().message)
                val pending = launch { core.save(url, path, 7, null) {} }
                until { pipe.calls("save").size == 3 }
                pending.cancelAndJoin()
                until { pipe.calls("cancel").isNotEmpty() }
                assertEquals(pipe.calls("save").last().getLong("id"), pipe.calls("cancel").single().getLong("of"))
            }
        } finally {
            client.close()
            client.awaitExit()
        }
    }

    @Test fun framesUseUtf8AcrossReadsAndAcceptOnlyCompleteLines() {
        val body = "a".repeat(8191) + "中🚢"
        val stream = ByteArrayInputStream(("$body\n{\"id\":1}\r\n半包").encodeToByteArray())
        val lines = mutableListOf<String>()
        stream.frames { lines.add(it) }
        assertEquals(listOf(body, "{\"id\":1}\r"), lines)
        assertEquals(1, JSONObject(lines.last()).getInt("id"))
        assertFails { ByteArrayInputStream(byteArrayOf(-1, 10)).frames {} }
    }

    @Test fun repliesAndProgressFollowTheirOwnIds() = runBlocking {
        val pipe = FakeCore { true }
        val client = CoreClient(pipe, {}, {})
        try {
            val seen = mutableListOf<Int>()
            val first = async { client.call("delays") { seen.add(it as Int) } }
            val second = async { client.call("get") }
            until { pipe.history.size == 2 }
            val request = pipe.calls("delays").single()
            pipe.reply(request, 3, "on")
            pipe.reply(pipe.calls("get").single(), "返回")
            assertEquals("返回", second.await())
            pipe.reply(request, 4, "on")
            pipe.reply(request, true)
            assertEquals(true, first.await())
            assertEquals(listOf(3, 4), seen)
        } finally {
            client.close()
            withTimeout(2_000) { client.awaitExit() }
        }
    }

    @Test fun cancelAndTimeoutDiscardLateReplies() = runBlocking {
        val pipe = FakeCore { it.getString("do") == "get" }
        val client = CoreClient(pipe, {}, {})
        try {
            val pending = launch { client.call("get") }
            until { pipe.calls("get").isNotEmpty() }
            pending.cancelAndJoin()
            assertFailsWith<CoreError> { client.call("get", timeout = 100) }
            until { pipe.calls("cancel").size == 2 }
            assertEquals(pipe.calls("get").map { it.getLong("id") }, pipe.calls("cancel").map { it.getLong("of") })
            for (request in pipe.calls("get")) pipe.reply(request, "迟到")
            assertEquals(true, client.call("running"))
            assertEquals(pipe.history.size, pipe.history.map { it.getLong("id") }.distinct().size)
        } finally {
            client.close()
            withTimeout(2_000) { client.awaitExit() }
        }
    }

    @Test fun disconnectionFailsAllWaitersAndMasksErrors() = runBlocking {
        val pipe = FakeCore {
            if (it.getString("do") == "read") reply(it, "private-data", "error")
            true
        }
        val client = CoreClient(pipe, {}, {})
        try {
            val failure = assertFailsWith<CoreError> { client.call("read", JSONObject().put("body", "test")) }
            assertEquals("failed", failure.message)
            val waiting = List(3) { async { runCatching { client.call("get") }.exceptionOrNull() } }
            until { pipe.calls("get").size == 3 }
            pipe.crash()
            withTimeout(2_000) { for (call in waiting) assertTrue(call.await() is CoreError) }
            assertFailsWith<CoreError> { client.call("hello") }
            Unit
        } finally {
            client.close()
            withTimeout(2_000) { client.awaitExit() }
        }
    }
}
