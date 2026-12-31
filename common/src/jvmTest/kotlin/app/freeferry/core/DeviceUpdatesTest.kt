package app.freeferry.core

import app.freeferry.core.Update.Reason
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.yield

private const val HOUR = 3_600_000L
private const val BASE = "https://example.test/releases"
private object TestSession : Link {
    override suspend fun start(proxy: String) = Unit
    override suspend fun delay(url: String) = 1
    override suspend fun running() = true
    override suspend fun get(url: String, max: Int) = ""
    override suspend fun traffic() = Traffic()
    override fun retire() = Unit
}

private class UpdateRig(val home: File, private val context: CoroutineContext) : UpdateNetwork {
    val publisher = TestPublisher()
    var raw = publisher.sign()
    val time = MutableStateFlow(0L)
    val cache = home.resolve("updates")
    val part = cache.resolve("Ferry.exe.part")
    val target = cache.resolve("Ferry.exe")
    val requests = mutableListOf<String>()
    val routes = mutableListOf<Link?>()
    val downloads = mutableListOf<Long>()
    val installs = mutableListOf<File>()
    var link: Link? = null
    var fetchError: String? = null
    var fetchGate: CompletableDeferred<Unit>? = null
    var transfer: suspend (File, (Long) -> Unit) -> String = { file, _ ->
        file.writeBytes(publisher.bytes)
        publisher.hash
    }
    var install: UpdateInstaller = { file, _ ->
        installs.add(file)
        Reason.Declined
    }

    private var owner = SupervisorJob(context.job)
    lateinit var updates: DeviceUpdates
    val state get() = updates.state.value
    fun store() = DesktopStore(home, { error("钥匙串") }, { error("启动项") })

    suspend fun restart(version: String = "1.0.0", key: String = publisher.key) {
        owner.cancelAndJoin()
        owner = SupervisorJob(context.job)
        updates = DeviceUpdates(CoroutineScope(context + owner), this, store(), UpdateCache(cache),
            "windows-x64", { link }, { file, update -> install(file, update) },
            BASE, version, key, { time.value }) { ms ->
            val until = time.value + ms
            time.first { it >= until }
        }
        yield()
    }

    suspend fun close() = owner.cancelAndJoin()

    suspend fun advance(ms: Long = 0) {
        yield()
        time.value += ms
        // 依次交给计时、查询两个挂起点。
        yield()
        yield()
    }

    suspend fun checkNow() {
        updates.check()
        advance()
    }

    override suspend fun fetch(url: String, agent: String, via: Link?): Download {
        requests.add(url)
        routes.add(via)
        check(agent == "FreeFerry")
        fetchGate?.await()
        fetchError?.let { throw IOException(it) }
        return Download(raw, "", -1, -1, -1)
    }

    override suspend fun save(url: String, path: String, size: Long, via: Link?, progress: (Long) -> Unit): String {
        requests.add(url)
        routes.add(via)
        downloads.add(time.value)
        check(File(path) == part && size == publisher.bytes.size.toLong())
        return transfer(part, progress)
    }
}

private fun updatesTest(block: suspend UpdateRig.() -> Unit) = fixture { home ->
    val rig = UpdateRig(home.absoluteFile, currentCoroutineContext())
    try {
        rig.restart()
        rig.block()
    } finally {
        rig.close()
    }
}

class DeviceUpdatesTest {
    @Test fun dailyWindowIsStrictButRetryCanStartExactlyOneHourLater() {
        val day = 24 * HOUR
        assertTrue(updateCheckDue(0, null, null))
        assertFalse(updateCheckDue(day, 0, null))
        assertTrue(updateCheckDue(day + 1, 0, null))
        assertFalse(updateCheckDue(day + 1, 0, day))
        assertFalse(updateCheckDue(HOUR - 1, null, 0))
        assertTrue(updateCheckDue(HOUR, null, 0))
        assertTrue(updateCheckDue(0, day, day))
    }

    @Test fun disablingAnInflightAutoCheckDoesNotSwallowManualCheck() = updatesTest {
        fetchGate = CompletableDeferred()
        advance(30_000)
        assertEquals(1, requests.size)
        fetchGate = null
        updates.setAuto(false)
        updates.check()
        advance()
        assertIs<Update.Found>(state)
        assertEquals(2, requests.size)
        assertFalse(updates.auto.value)
    }

    @Test fun startsAfterThirtySecondsAndOnlyChecksAgainAfterADay() = updatesTest {
        advance(29_999)
        assertTrue(requests.isEmpty())
        advance(1)
        assertEquals(listOf("$BASE/latest/download/update.json"), requests)
        assertIs<Update.Found>(state)
        assertEquals(30_000L, store().updateSettings().checked)
        advance(24 * HOUR)
        assertEquals(1, requests.size)
        advance(HOUR)
        assertEquals(2, requests.size)
    }

    @Test fun connectionTriggersAfterTenSecondsAndFailuresStayQuietEvenAcrossRestart() = updatesTest {
        link = TestSession
        fetchError = "unreachable"
        updates.connected(true)
        advance(9_999)
        assertTrue(requests.isEmpty())
        advance(1)
        assertEquals(listOf<Link?>(TestSession), routes)
        assertEquals(Update.Latest(null), state)
        restart()
        advance(30_000)
        assertEquals(1, requests.size)
        advance(HOUR - 40_000)
        updates.connected(true)
        advance(10_000)
        assertEquals(2, requests.size)
        assertEquals(Update.Latest(null), state)
        checkNow()
        assertEquals(Update.Failed(null, Reason.Unreachable), state)
        fetchError = null
        raw += " "
        checkNow()
        assertEquals(Update.Failed(null, Reason.Untrusted), state)
    }

    @Test fun autoOffPersistsAndManualCheckCanJoinAnAutomaticOne() = updatesTest {
        updates.setAuto(false)
        advance(30_000)
        restart()
        assertFalse(updates.auto.value)
        updates.connected(true)
        advance(HOUR)
        assertTrue(requests.isEmpty())
        checkNow()
        val earlier = assertIs<Update.Found>(state)
        updates.setAuto(true)
        fetchGate = CompletableDeferred()
        fetchError = "unreachable"
        advance(25 * HOUR)
        assertEquals(earlier, state)
        checkNow()
        assertEquals(Update.Checking, state)
        fetchGate!!.complete(Unit)
        advance()
        assertEquals(Update.Failed(null, Reason.Unreachable), state)
        assertEquals(2, requests.size)
    }

    @Test fun reminderAndSignedBytesSurviveRestartButInstalledVersionIsPurged() = updatesTest {
        checkNow()
        assertTrue(assertIs<Update.Found>(state).remind)
        updates.later()
        advance()
        assertFalse(assertIs<Update.Found>(state).remind)
        restart()
        assertEquals(raw, store().updateSettings().manifest)
        assertFalse(assertIs<Update.Found>(state).remind)
        checkNow()
        assertFalse(assertIs<Update.Found>(state).remind)
        cache.mkdirs()
        part.writeText("p")
        raw = publisher.sign(publisher.body("1.2.0"))
        checkNow()
        assertTrue(assertIs<Update.Found>(state).remind)
        assertFalse(part.exists())
        target.writeBytes(publisher.bytes)
        restart(version = "1.2.0")
        assertEquals(Update.Latest(0), state)
        assertFalse(target.exists())
        assertNull(store().updateSettings().manifest)
    }

    @Test fun storedManifestIsNeverTrustedWithoutVerification() = updatesTest {
        checkNow()
        restart(key = TestPublisher().key)
        assertIs<Update.Latest>(state)
        assertNull(store().updateSettings().manifest)
        restart()
        raw = publisher.sign(publisher.body("0.9.0"))
        checkNow()
        assertEquals(Update.Latest(0), state)
        updates.install()
        advance()
        assertTrue(downloads.isEmpty())
    }

    @Test fun disconnectedSessionResumesUsingNewRouteAndChecksCachedFileBeforeReuse() = updatesTest {
        checkNow()
        link = TestSession
        transfer = { file, progress ->
            if (downloads.size == 1) {
                file.writeText("pac")
                progress(3)
                throw IOException("canceled")
            }
            check(file.readText() == "pac")
            file.appendText("kage")
            publisher.hash
        }
        updates.install()
        advance()
        assertEquals(3f / 7, assertIs<Update.Loading>(state).progress)
        assertFalse(target.exists())
        link = null
        advance(2_000)
        assertEquals(Reason.Declined, assertIs<Update.Failed>(state).reason)
        assertEquals(listOf<Link?>(null, TestSession, null), routes)
        assertEquals("$BASE/download/v1.1.0/Ferry.exe", requests.last())
        assertEquals(listOf(target), installs)
        assertFalse(part.exists())
        assertContentEquals(publisher.bytes, target.readBytes())
        restart()
        target.writeText("changed")
        updates.install()
        until { state is Update.Failed }
        assertEquals(Reason.Untrusted, assertIs<Update.Failed>(state).reason)
        assertFalse(target.exists())
        assertEquals(2, downloads.size)
        assertEquals(1, installs.size)
    }

    @Test fun deferredSystemConfirmationReturnsToFoundAndReusesVerifiedPackage() = updatesTest {
        checkNow()
        val found = assertIs<Update.Found>(state)
        install = { _, _ -> null }
        updates.install()
        advance()
        assertEquals(found.copy(remind = false), state)
        assertContentEquals(publisher.bytes, target.readBytes())
        restart()
        install = { _, _ -> Reason.Declined }
        updates.install()
        until { state is Update.Failed }
        assertEquals(Update.Failed(found.release, Reason.Declined), state)
        assertEquals(1, downloads.size)
    }

    @Test fun cancelledInstallDoesNotRemindAgain() = updatesTest {
        checkNow()
        assertTrue(assertIs<Update.Found>(state).remind)
        transfer = { _, _ -> awaitCancellation() }
        updates.install()
        advance()
        updates.cancel()
        advance()
        assertFalse(assertIs<Update.Found>(state).remind)
        restart()
        assertFalse(assertIs<Update.Found>(state).remind)
    }

    @Test fun threeStalledRetriesKeepThePartialAndNewProgressResetsBackoff() = updatesTest {
        checkNow()
        transfer = { file, _ ->
            if (downloads.size == 2) file.writeText("pa")
            throw IOException("unreachable")
        }
        updates.install()
        for (ms in listOf(2_000L, 2_000L, 4_000L, 8_000L)) advance(ms)
        assertEquals(listOf(0L, 2_000L, 4_000L, 8_000L, 16_000L), downloads)
        assertEquals(Reason.Unreachable, assertIs<Update.Failed>(state).reason)
        assertEquals("pa", part.readText())
        restart()
        transfer = { file, _ ->
            check(file.readText() == "pa")
            file.appendText("ckage")
            publisher.hash
        }
        link = TestSession
        updates.install()
        advance()
        assertEquals(listOf(target), installs)
        assertContentEquals(publisher.bytes, target.readBytes())
    }

    @Test fun badHashWrongSizeAndKernelInvalidDeletePartialButSpaceKeepsIt() = updatesTest {
        checkNow()
        for (error in listOf("hash", "length", "invalid", "space")) {
            transfer = { file, _ ->
                file.writeText(if (error == "hash") "changed" else "p")
                when (error) {
                    "hash" -> "0".repeat(64)
                    "length" -> publisher.hash
                    else -> throw IOException(error)
                }
            }
            updates.install()
            advance()
            val reason = if (error == "space") Reason.NoSpace else Reason.Untrusted
            assertEquals(reason, assertIs<Update.Failed>(state).reason)
            assertEquals(error == "space", part.exists())
            assertFalse(target.exists())
        }
        assertTrue(installs.isEmpty())
    }

    @Test fun cancellationStopsTransferAndBackoffButNotInstallation() = updatesTest {
        checkNow()
        var canceled = false
        transfer = { file, _ ->
            file.writeText("p")
            try { awaitCancellation() } finally { canceled = true }
        }
        updates.install()
        advance()
        updates.cancel()
        advance()
        assertTrue(canceled)
        assertIs<Update.Found>(state)
        assertEquals("p", part.readText())
        transfer = { _, _ -> throw IOException("status:503") }
        updates.install()
        advance()
        updates.cancel()
        advance(10_000)
        assertIs<Update.Found>(state)
        assertEquals(2, downloads.size)
        transfer = { file, _ -> file.writeBytes(publisher.bytes); publisher.hash }
        install = { _, _ -> awaitCancellation() }
        updates.install()
        advance()
        updates.cancel()
        advance()
        assertIs<Update.Installing>(state)
    }

    @Test fun linksCannotRedirectWritesOrDeletes() = updatesTest {
        if (isWindows) return@updatesTest
        checkNow()
        cache.mkdirs()
        val outside = home.resolve("untouched").apply { writeText("original") }
        Files.createSymbolicLink(part.toPath(), outside.toPath())
        updates.install()
        advance()
        assertEquals(Reason.Untrusted, assertIs<Update.Failed>(state).reason)
        assertEquals("original", outside.readText())
        assertTrue(downloads.isEmpty())
    }
}
