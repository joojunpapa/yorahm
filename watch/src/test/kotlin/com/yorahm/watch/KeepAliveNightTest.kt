package com.yorahm.watch

import com.yorahm.watch.KeepAliveNight.Condition
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeepAliveNightTest {
    private val seoul = ZoneId.of("Asia/Seoul")
    private fun at(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, seoul).toInstant().toEpochMilli()
    private val minute = 60_000L

    @Test
    fun `armed in the morning, the night starts at the coming midnight and stops 05 45`() {
        val start = KeepAliveNight.nextStart(at(2, 7), seoul)
        assertEquals(at(3, 0), start)
        assertEquals(at(3, 5, 45), KeepAliveNight.stopAfter(start, seoul))
        assertEquals(at(3, 0), KeepAliveNight.nextStart(at(2, 23, 59), seoul))
    }

    @Test
    fun `warm-up, then 60 300 300 60 in equal parts up to the stop`() {
        val b = KeepAliveNight.blocks(at(3, 0), at(3, 5, 45))
        assertEquals(listOf(Condition.WARMUP, Condition.KA60, Condition.KA300, Condition.KA300, Condition.KA60), b.map { it.condition })
        assertEquals(at(3, 0, 30), b[1].startMs)
        assertEquals(at(3, 5, 45), b.last().endMs)
        assertTrue(b.zipWithNext().all { (x, y) -> x.endMs == y.startMs })
        assertEquals(setOf(315 * minute / 4), b.drop(1).map { it.endMs - it.startMs }.toSet()) // 00:30–05:45
        assertEquals(listOf(60, 60, 300, 300, 60), b.map { it.condition.keepAliveSec })
    }

    @Test
    fun `ticks never more than 10 minutes apart and land on block edges`() {
        val b = KeepAliveNight.blocks(at(3, 0), at(3, 5, 45))
        assertEquals(at(3, 0, 10), KeepAliveNight.nextTick(b, at(3, 0)))
        assertEquals(at(3, 0, 30), KeepAliveNight.nextTick(b, at(3, 0, 25)))
        assertEquals(Condition.KA60, KeepAliveNight.blockAt(b, at(3, 0, 30))?.condition)
        assertNull(KeepAliveNight.blockAt(b, at(3, 5, 45)))
    }

    @Test
    fun `starts only off the charger and below full, gives up with under 3 hours left`() {
        assertTrue(KeepAliveNight.canStart(plugged = false, levelPercent = 99))
        assertFalse(KeepAliveNight.canStart(plugged = true, levelPercent = 80))
        assertFalse(KeepAliveNight.canStart(plugged = false, levelPercent = 100))
        assertFalse(KeepAliveNight.tooLate(at(3, 2, 45), at(3, 5, 45)))
        assertTrue(KeepAliveNight.tooLate(at(3, 2, 46), at(3, 5, 45)))
    }
}
