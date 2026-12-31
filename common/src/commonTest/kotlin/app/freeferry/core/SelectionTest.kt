package app.freeferry.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException

class SelectionTest {
    @Test fun latencyAgeFailureExclusionAndStableTies() {
        val readings = Latencies()
        val ids = listOf("a", "b", "c", "d")
        readings.record("b", 80, 30)
        readings.record("a", 80, 30)
        readings.record("c", 15, 0)
        readings.record("d", -1, 10)
        assertEquals("c", readings.best(ids, emptySet(), 599_999))
        assertEquals("a", readings.best(ids, emptySet(), 600_000))
        assertEquals("b", readings.best(ids, setOf("a", "c"), 500))
        assertNull(readings.best(ids, emptySet(), 600_030))
        readings.retain(setOf("d"))
        assertNull(readings.result("b"))
        assertEquals(Delay.Timeout, readings.result("d"))
        readings.record("d", REFUSED, 10)
        assertEquals(Delay.Refused, readings.result("d"))
    }

    @Test fun manualFailureNeverFallsThroughToOtherSources() {
        val retries = Retries()
        val ids = setOf("a:1", "b:1")
        assertFalse(retries.tryAnother("a:1", "a:1", ids))
        retries.resetBackoff()
        assertTrue(retries.tryAnother("a:1", null, ids))
        assertFalse(retries.tryAnother("b:1", null, ids))
        retries.healthy(0)
        assertTrue(retries.tryAnother("b:1", null, ids))
    }

    @Test fun fastWindowRequiresAnEligibleResult() {
        val readings = Latencies()
        val ids = listOf("a", "b")
        readings.record("a", FAST_MS + 1, 0)
        readings.record("b", FAST_MS, 0)
        assertNull(readings.best(ids, setOf("b"), 2, FAST_MS))
        assertEquals("b", readings.best(ids, emptySet(), 2, FAST_MS))
        assertEquals("a", readings.best(ids, setOf("b"), 2))
    }

    @Test fun retriesAndLastRefreshHaveDifferentLifetimes() {
        val retries = Retries()
        retries.failed.add("id")
        assertEquals(listOf(2000L, 4000L, 8000L, null), List(4) { retries.nextWait() })
        assertTrue(retries.failed.isEmpty())
        assertTrue(retries.takeRefresh())
        retries.resetBackoff()
        assertFalse(retries.takeRefresh())
        assertEquals(2000L, retries.nextWait())
        retries.healthy(1_799_999)
        assertEquals(0, retries.attempt)
        assertFalse(retries.takeRefresh())
        retries.healthy(1_800_000)
        assertTrue(retries.takeRefresh())
    }

    @Test fun expiredOnlyWhenRelevantQuotaExhausted() {
        fun source(id: String, quota: Quota?) = Source(id, "测试", true, 1, 0, quota, 0, false, null)
        val sources = listOf(source("a", Quota(0, 42, 120)), source("b", Quota(21, 21, null)))
        assertEquals(Problem.NodeDown, connectionProblem("a:id", sources, 119))
        assertEquals(Problem.NodeRefused, connectionProblem("a:id", sources, 119, refused = true))
        assertEquals(Problem.Expired, connectionProblem("b:id", sources, 119, refused = true))
        assertEquals(Problem.Expired, connectionProblem("b:id", sources, 119))
        assertEquals(Problem.AllDown, connectionProblem(null, sources, 119))
        assertEquals(Problem.Expired, connectionProblem(null, sources, 120))
        assertEquals(Problem.AllDown, connectionProblem(null, sources + source("c", null), 120))
    }

    @Test fun probeRemembersReachableSiteAndHonorsCancellation() {
        val probe = DelayProbe()
        assertEquals(17, probe.measure { if (it == PROBE_URL) error("失败") else 17 })
        val seen = mutableListOf<String>()
        assertEquals(0, probe.measure { seen += it; 0 })
        assertEquals(listOf(BACKUP_URL), seen)
        assertEquals(-1, probe.measure { -1 })
        seen.clear()
        assertEquals(REFUSED, probe.measure { seen += it; REFUSED })
        assertEquals(2, seen.size)
        assertEquals(9, probe.measure { if (it == PROBE_URL) REFUSED else 9 })
        assertFailsWith<CancellationException> { probe.measure { throw CancellationException() } }
    }

    @Test fun threeMissesAfterOpening() {
        assertEquals(ProbeState.Reconnect, ProbeState.Opening.next(true, -1))
        val miss = ProbeState.Healthy.next(true, -1)
        assertEquals(ProbeState.Miss, miss)
        val twice = miss.next(true, -1)
        assertEquals(ProbeState.TwoMisses, twice)
        assertEquals(ProbeState.Healthy, twice.next(true, 0))
        assertEquals(ProbeState.Reconnect, twice.next(true, -1))
        assertEquals(ProbeState.Reconnect, ProbeState.Healthy.next(false, 1))
    }

    @Test fun unvalidatedTvAndLateNetworkEvents() {
        val events = mutableListOf<String?>()
        val upstream = Upstream<String> { events += it }
        upstream.available("wire")
        repeat(3) { upstream.capabilities("wire", online = false, blocked = false) }
        repeat(3) { upstream.capabilities("wire", online = true, blocked = false) }
        upstream.capabilities("wire", online = false, blocked = false)
        upstream.capabilities("wire", online = true, blocked = true)
        upstream.capabilities("wire", online = true, blocked = false)
        upstream.available("wifi")
        upstream.lost("wire")
        upstream.lost("wifi")
        assertEquals(listOf("wire", "wire", null, "wire", "wifi", null), events)
    }

    @Test fun allowlistCannotAccidentallyCoverAllApps() {
        val saved = Settings(appMode = AppMode.Only, apps = setOf("self", "gone"))
        assertFalse(saved.applyApps("self", { it == "self" }, { error("排除") }))
        val edited = saved.withApps(AppMode.Only, setOf("active")) { it != "gone" }
        assertEquals(setOf("active", "gone"), edited.apps)
        assertTrue(edited.applyApps("self", { it == "active" }, { false }))
        val excluded = mutableSetOf<String>()
        assertTrue(edited.copy(appMode = AppMode.Except).applyApps("self", { false }, excluded::add))
        assertEquals(setOf("active", "gone", "self"), excluded)
        assertFailsWith<IllegalStateException> { Settings().applyApps("self", { true }, { false }) }
    }
}
