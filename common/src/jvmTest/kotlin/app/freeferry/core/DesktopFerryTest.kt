package app.freeferry.core

import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

internal val testKey = SecretKeySpec(ByteArray(32) { 7 }, "AES")

internal fun fixture(test: suspend (File) -> Unit) = runBlocking {
    val home = Files.createTempDirectory(File(".").toPath(), "ferry-test-").toFile()
    try {
        withTimeout(30_000) { test(home) }
    } finally {
        home.deleteRecursively()
    }
}

private fun withDesktop(
    create: () -> FakeCore = { FakeCore() },
    initial: Settings? = null,
    test: suspend Desktop.(FakeCore) -> Unit,
) = fixture { home ->
    val desktop = Desktop()
    lateinit var pipe: FakeCore
    try {
        val store = DesktopStore(home, { testKey }, {})
        if (initial != null) store.save(initial)
        desktop.init({ create().also { pipe = it } }, { store }, "1").join()
        desktop.test(pipe)
    } finally {
        desktop.shutdown()
    }
}

private fun connected(
    create: () -> FakeCore = { FakeCore() },
    initial: Settings? = null,
    test: suspend Desktop.(FakeCore) -> Unit,
) = withDesktop(create, initial) { pipe ->
    assertIs<AddResult.Added>(add("https://example.test/sub"))
    until { delays.value.values.count { it is Delay.Ms } == 2 }
    open()
    test(pipe)
}

private fun FakeCore.controls() = history.mapNotNull {
    when (val op = it.getString("do")) {
        "start" -> if (it.getBoolean("tun")) "tun" else "start"
        "stop", "delay", "uninstall" -> op
        "system" -> if (it.getBoolean("on")) "on" else "off"
        else -> null
    }
}

class DesktopFerryTest {
    @Test fun updateCanReconnectWithLoginDisabled() = fixture { home ->
        val store = DesktopStore(home, { testKey }, {})
        assertFalse(store.settings().openOnBoot)
        assertTrue(store.write(UUID.randomUUID().toString(), Document(null, "test", "", "", 0, null)))
        val desktop = Desktop()
        try {
            desktop.init({ FakeCore() }, { store }, "1", connect = true).join()
            until { desktop.state.value is FerryState.Open }
            assertFalse(desktop.settings.value.openOnBoot)
        } finally {
            desktop.shutdown()
        }
    }

    @Test fun firstEnableInstallsWithoutOpeningAndDisableKeepsHelper() = withDesktop { pipe ->
        assertEquals(1, pipe.calls("helper").size)
        assertFalse(helper.value)
        assertNull(setTunnel(true))
        assertTrue(helper.value)
        assertTrue(settings.value.tunnel)
        assertNull(setTunnel(false))
        assertFalse(settings.value.tunnel)
        assertTrue(helper.value)
        assertNull(setTunnel(true))
        assertEquals(1, pipe.calls("install").size)
        assertTrue(pipe.controls().isEmpty())
        assertEquals(FerryState.Closed, state.value)
    }

    @Test fun doubleClickSharesCancellationWhileOtherCommandsStillWork() = connected({
        FakeCore { it.getString("do") == "install" }
    }) { pipe ->
        until { state.value is FerryState.Open }
        coroutineScope {
            val first = async { setTunnel(true) }
            until { pipe.calls("install").isNotEmpty() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { setTunnel(true) }
            setSystemProxy(false)
            until { "off" in pipe.controls() }
            close()
            until { "stop" in pipe.controls() }
            assertFalse(settings.value.tunnel)
            pipe.reply(pipe.calls("install").single(), "canceled", "error")
            assertEquals(Problem.NoPermission, first.await())
            assertEquals(Problem.NoPermission, second.await())
        }
        assertFalse(helper.value)
        assertEquals(Settings(systemProxy = false), settings.value)
        assertEquals(1, pipe.calls("install").size)
        assertEquals(1, pipe.calls("start").size)
    }

    @Test fun installFailureLeavesConnectionAndSettingsAlone() = connected({
        FakeCore {
            val fail = it.getString("do") == "install"
            if (fail) reply(it, "helper", "error")
            fail
        }
    }) { pipe ->
        until { state.value is FerryState.Open }
        val open = state.value
        val before = settings.value
        assertEquals(Problem.NoTunnel, setTunnel(true))
        assertEquals(before, settings.value)
        assertEquals(open, state.value)
        assertFalse(helper.value)
        assertEquals(listOf("start", "delay", "on"), pipe.controls())
    }

    @Test fun lateInstallCannotUndoDisable() = withDesktop({
        FakeCore { it.getString("do") == "install" }
    }) { pipe ->
        coroutineScope {
            val enabling = async { setTunnel(true) }
            until { pipe.calls("install").isNotEmpty() }
            assertNull(setTunnel(false))
            pipe.installed = true
            pipe.reply(pipe.calls("install").single(), true)
            assertNull(enabling.await())
        }
        assertTrue(helper.value)
        assertFalse(settings.value.tunnel)
        assertTrue(pipe.controls().isEmpty())
    }

    @Test fun restoreBeforeTunnelAndApplyProxyOnlyAfterOrdinaryProbe() = connected({
        FakeCore().apply { installed = true }
    }) { pipe ->
        until { state.value is FerryState.Open }
        assertTrue(helper.value)
        assertNull(setTunnel(true))
        until { pipe.calls("start").size == 2 && state.value is FerryState.Open }
        assertEquals(7900, port.value)
        setSystemProxy(false)
        until { !settings.value.systemProxy }
        setSystemProxy(true)
        until { settings.value.systemProxy }
        assertNull(setTunnel(false))
        until { pipe.calls("start").size == 3 && state.value is FerryState.Open }
        assertTrue(pipe.calls("install").isEmpty())
        assertEquals(listOf("start", "delay", "on", "off", "tun", "delay", "start", "delay", "on"), pipe.controls())
    }

    @Test fun missingHelperOnStartupFailsWithoutPromptOrNodeRetry() = connected(initial = Settings(tunnel = true)) { pipe ->
        until { state.value == FerryState.Broken(Problem.NoTunnel) && "stop" in pipe.controls() }
        assertTrue(settings.value.tunnel)
        assertFalse(helper.value)
        assertTrue(pipe.calls("install").isEmpty())
        assertEquals(listOf("tun", "stop"), pipe.controls())
        assertTrue(delays.value.values.all { it is Delay.Ms })
        assertNull(port.value)
        assertNull(problem.value)
        assertNull(setTunnel(true))
        assertTrue(helper.value)
        assertEquals(1, pipe.calls("install").size)
        open()
        until { state.value is FerryState.Open }
        assertEquals(listOf("tun", "stop", "tun", "delay"), pipe.controls())
    }

    @Test fun tunnelSurvivesNodeFailureAndSwitchUntilOfflineOrClosed() = connected({
        FakeCore {
            val fail = it.getString("do") == "start" && calls("start").size == 1
            if (fail) reply(it, "invalid", "error")
            fail
        }.apply { installed = true }
    }, Settings(tunnel = true)) { pipe ->
        until { state.value is FerryState.Open }
        assertEquals(nodes.value.last().id, current.value)
        choose(nodes.value.first().id)
        until { pipe.calls("start").size == 3 && state.value is FerryState.Open }
        assertEquals(listOf("tun", "tun", "delay", "tun", "delay"), pipe.controls())
        pipe.send(JSONObject().put("event", "network").put("up", false))
        until { state.value == FerryState.Broken(Problem.NoNetwork) && pipe.calls("stop").size == 1 }
        pipe.send(JSONObject().put("event", "network").put("up", true))
        until { state.value is FerryState.Open }
        close()
        until { pipe.calls("stop").size == 2 }
        assertEquals(listOf("stop", "tun", "delay", "stop"), pipe.controls().takeLast(4))
        assertTrue(pipe.calls("system").isEmpty())
    }

    @Test fun uninstallAfterOrdinaryStartAndCancelLeavesModeOff() = connected({
        FakeCore {
            it.getString("do") == "uninstall" && calls("uninstall").size == 1
        }.apply { installed = true }
    }, Settings(tunnel = true)) { pipe ->
        until { state.value is FerryState.Open }
        setSystemProxy(false)
        until { !settings.value.systemProxy }
        coroutineScope {
            val removal = async { removeHelper() }
            until { pipe.calls("uninstall").isNotEmpty() && state.value is FerryState.Open }
            assertFalse(settings.value.tunnel)
            assertEquals(listOf("tun", "start", "uninstall"), pipe.controls().filterNot { it == "delay" })
            pipe.reply(pipe.calls("uninstall").single(), "canceled", "error")
            assertEquals(Problem.NoPermission, removal.await())
        }
        assertTrue(helper.value)
        assertFalse(settings.value.tunnel)
        assertNull(removeHelper())
        assertFalse(helper.value)
        assertEquals(2, pipe.calls("uninstall").size)
        assertEquals(2, pipe.calls("start").size)
    }

    @Test fun failedUninstallWhileClosedKeepsHelperButDisablesMode() = withDesktop({
        FakeCore {
            val fail = it.getString("do") == "uninstall"
            if (fail) reply(it, "helper", "error")
            fail
        }.apply { installed = true }
    }, Settings(tunnel = true)) { pipe ->
        assertEquals(Problem.NoTunnel, removeHelper())
        assertFalse(settings.value.tunnel)
        assertTrue(helper.value)
        assertEquals(listOf("uninstall"), pipe.controls())
        assertEquals(FerryState.Closed, state.value)
    }

    @Test fun onlyTakeOverAfterProbeAndRestoreBeforeStop() = connected({
        FakeCore { it.getString("do") == "delay" }
    }) { pipe ->
        until { pipe.calls("delay").isNotEmpty() }
        assertEquals(7899, pipe.calls("start").single().getInt("port"))
        assertNull(port.value)
        assertEquals(listOf("start", "delay"), pipe.controls())
        pipe.reply(pipe.calls("delay").single(), 18)
        until { state.value is FerryState.Open && exitIp.value != null }
        assertEquals(7900, port.value)
        assertEquals(7900, pipe.calls("system").single().getInt("port"))
        testBand()
        assertIs<Band.Done>(band.value)
        until { usedToday.value == 40L }
        toggle()
        until { state.value == FerryState.Closed && pipe.calls("stop").isNotEmpty() }
        assertNull(port.value)
        assertNull(exitIp.value)
        assertEquals(listOf("start", "delay", "on", "off", "stop"), pipe.controls())
    }

    @Test fun proxyFailureIsNonfatalAndSwitchDoesNotReconnect() {
        val refuse = AtomicBoolean(true)
        connected({
            FakeCore {
                if (it.getString("do") == "system" && it.getBoolean("on") && refuse.getAndSet(false)) {
                    reply(it, "system-proxy", "error")
                    true
                } else false
            }
        }) { pipe ->
            until { state.value is FerryState.Open }
            val open = state.value
            assertEquals(Problem.NoSystemProxy, problem.value)
            setSystemProxy(false)
            until { problem.value == null && !settings.value.systemProxy }
            setSystemProxy(true)
            until { pipe.calls("system").size == 3 }
            assertEquals(open, state.value)
            assertEquals(listOf("start", "delay", "on", "off", "on"), pipe.controls())
        }
    }

    @Test fun switchIgnoresOldStopAndShutdownWaitsForEof() = connected { pipe ->
        until { state.value is FerryState.Open }
        choose(nodes.value.last().id)
        until { pipe.calls("start").size == 2 && state.value is FerryState.Open }
        pipe.send(JSONObject().put("event", "stopped").put("run", 1))
        pipe.send(JSONObject().put("event", "wake"))
        until { pipe.calls("delay").size >= 3 }
        assertEquals(2, pipe.calls("start").size)
        assertIs<FerryState.Open>(state.value)
        pipe.send(JSONObject().put("event", "stopped").put("run", 2))
        until { pipe.calls("start").size == 3 && state.value is FerryState.Open }
        assertTrue(pipe.calls("system").all { it.getBoolean("on") })
        assertTrue(pipe.calls("stop").isEmpty())
        shutdown()
        assertEquals(listOf("off", "stop"), pipe.controls().takeLast(2))
        assertTrue(pipe.eof)
        assertFalse(pipe.killed)
        assertNull(port.value)
        assertEquals(FerryState.Closed, state.value)
    }

    @Test fun networkFlapKeepsProxyUntilOfflineAndRecovers() = connected { pipe ->
        until { state.value is FerryState.Open }
        fun network(up: Boolean) = pipe.send(JSONObject().put("event", "network").put("up", up))
        network(false)
        network(true)
        until { pipe.calls("start").size == 2 && state.value is FerryState.Open }
        assertFalse("off" in pipe.controls())
        network(false)
        until { state.value == FerryState.Broken(Problem.NoNetwork) && pipe.calls("stop").size == 1 }
        assertEquals(listOf("off", "stop"), pipe.controls().takeLast(2))
        network(true)
        until { state.value is FerryState.Open }
        assertEquals(3, pipe.calls("start").size)
    }

    @Test fun shutdownWhileTakingOverStillRestores() = connected({
        FakeCore { it.getString("do") == "system" && it.getBoolean("on") }
    }) { pipe ->
        until { pipe.calls("system").size == 1 }
        shutdown()
        assertEquals(listOf("on", "off", "stop"), pipe.controls().takeLast(3))
        assertTrue(pipe.eof)
        assertFalse(pipe.killed)
    }

    @Test fun crashReconnectsUntilThirdDeath() {
        val children = CopyOnWriteArrayList<FakeCore>()
        connected({ FakeCore().apply { installed = children.isNotEmpty() }.also { children.add(it) } }) {
            repeat(3) { i ->
                until { children.size == i + 1 && state.value is FerryState.Open }
                assertEquals(1, children[i].calls("helper").size)
                assertEquals(i > 0, helper.value)
                children[i].crash()
                until { state.value !is FerryState.Open }
                assertNull(port.value)
            }
            until { state.value == FerryState.Broken(Problem.Failed) }
            delay(1_200)
            assertEquals(3, children.size)
        }
    }

    @Test fun exhaustedRetriesRefreshOnceThenReleaseProxy() = connected({
        FakeCore {
            val fail = it.getString("do") == "delay" && calls("start").size > 1 && calls("stop").isEmpty()
            if (fail) reply(it, REFUSED)
            fail
        }
    }) { pipe ->
        until { state.value is FerryState.Open }
        choose(nodes.value.last().id)
        until(22_000) { state.value is FerryState.Broken && pipe.calls("stop").isNotEmpty() }
        assertEquals(FerryState.Broken(Problem.NodeRefused), state.value)
        assertEquals(2, pipe.calls("fetch").size)
        assertEquals(listOf("off", "stop"), pipe.controls().takeLast(2))
        assertEquals(1, pipe.controls().count { it == "off" })
        // 失败后改选一个能用的，不用再点连接
        choose(nodes.value.first().id)
        until { state.value is FerryState.Open }
    }

    @Test fun refusedNodesAreNotTimeouts() = withDesktop({
        FakeCore {
            val batch = it.getString("do") == "delays"
            if (batch) {
                for ((i, ms) in listOf(REFUSED, -1).withIndex()) reply(it, JSONArray().put(it.getJSONArray("nodes").getJSONObject(i).getString("id")).put(ms), "on")
                reply(it, true)
            }
            batch
        }
    }) {
        assertIs<AddResult.Added>(add("https://example.test/sub"))
        testDelays()
        assertEquals(listOf(Delay.Refused, Delay.Timeout), nodes.value.map { delays.value[it.id] })
    }

    @Test fun shutdownPersistsLastSample() = fixture { home ->
        val pipe = FakeCore {
            if (it.getString("do") == "traffic") {
                reply(it, JSONObject().put("down", 400).put("up", 100))
                true
            } else false
        }
        val desktop = Desktop()
        try {
            desktop.init({ pipe }, { DesktopStore(home, { testKey }, {}) }, "1").join()
            desktop.add("test")
            desktop.open()
            until { desktop.state.value is FerryState.Open }
        } finally {
            desktop.shutdown()
        }
        assertEquals(500L, DesktopStore(home, { testKey }, {}).usage().bytes)
        assertTrue(pipe.eof)
    }

    @Test fun lockedKeychainStillAllowsTemporaryUse() = fixture { home ->
        val desktop = Desktop()
        try {
            desktop.init({ FakeCore() }, { DesktopStore(home, { null }, {}) }, "1").join()
            assertEquals(AddResult.Failed(Problem.CannotSave), desktop.add("temporary"))
            desktop.open()
            until { desktop.state.value is FerryState.Open }
            assertTrue(home.listFiles().orEmpty().none { it.extension == "gcm" })
        } finally {
            desktop.shutdown()
        }
    }
}
