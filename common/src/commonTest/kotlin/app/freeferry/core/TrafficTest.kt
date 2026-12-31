package app.freeferry.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrafficTest {
    @Test fun readersShareDeltaCounters() {
        val start = Traffic(500, 1)
        val ui = start + Traffic(630, 18)
        val notice = ui + Traffic(-1, 9) + Traffic(870, 33)
        assertEquals(Speed(630, 18), ui.speedSince(start, 1_000))
        assertEquals(Speed(500, 20), notice.speedSince(start, 3_000))
        assertEquals(Speed(0, 0), notice.speedSince(notice, 0))
    }

    @Test fun newLocalDayAndSaturation() {
        val saved = Usage(10, 400)
        assertEquals(Usage(11, 0), saved.add(11, 0))
        assertEquals(Usage(9, 12), saved.add(9, 12))
        assertEquals(saved, saved.add(10, -1))
        assertEquals(Usage(10, Long.MAX_VALUE), saved.add(10, Long.MAX_VALUE))
    }

    @Test fun bandwidthInterpolatesWarmupAndHandlesShortTransfers() {
        val meter = BandMeter()
        meter.progress(80_000, 800)
        meter.progress(120_000, 1_200)
        assertEquals(Band.Failed, meter.result("a"))
        meter.progress(1_100_000, 2_000)
        assertEquals(Band.Done("a", 8f), meter.result("a"))
        assertEquals(Band.Running(16f, 0.5f), meter.progress(3_100_000, 3_000))
        val fast = BandMeter()
        assertEquals(1f, fast.progress(BAND_BYTES, 800).progress)
        assertEquals(Band.Done("b", 1000f), fast.result("b"))
    }

    @Test fun exitTraceRejectsNamesAndAmbiguousAnswers() {
        assertEquals("203.0.113.14", traceIp("colo=test\r\nip=203.0.113.14\r\n"))
        for (bad in listOf("example.com", "203.0.113.001", "203.0.113.256", "203.0.113.7:443", "203.0.113.7\nip=203.0.113.8")) {
            assertNull(traceIp("ip=$bad"))
        }
    }

    @Test fun onlyPublicDestinationsRouted() {
        fun matches(vararg bytes: Int) = publicRoutes.count { route ->
            route.address.size == bytes.size && (0 until route.length).all {
                val mask = 128 ushr (it % 8)
                (route.address[it / 8].toInt() xor bytes[it / 8]) and mask == 0
            }
        }
        assertEquals(1, matches(203, 0, 113, 55))
        assertEquals(0, matches(10, 0, 0, 0))
        assertEquals(0, matches(192, 168, 0, 0))
        assertEquals(0, matches(172, 31, 0, 0))
        assertEquals(0, matches(224, 0, 0, 0))
        assertEquals(0, matches(*IntArray(16) { if (it == 0) 0xfc else 0 }))
    }
}
