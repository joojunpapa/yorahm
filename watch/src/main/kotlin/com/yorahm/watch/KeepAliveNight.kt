package com.yorahm.watch

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * D86: one night comparing the background link's SSH keepalive, 60 s against 300 s, on the phone's battery — the
 * same method as the battery nights (D57): a thrown-away warm-up, then blocks in the order A B B A so drift through
 * the night (deeper Doze, falling charge, temperature) weighs on both alike. The app runs it by itself.
 *
 * The phone wakes the app with ordinary allow-while-idle alarms at most [TICK_MS] apart (no exact-alarm permission):
 * an inexact alarm can fire late by up to 3/4 of its lead, so short leads keep the block edges within minutes, and
 * every tick costs the same in both conditions. The log stamps the real switch time; the report uses that.
 */
object KeepAliveNight {
    enum class Condition(val keepAliveSec: Int) { WARMUP(60), KA60(60), KA300(300) }

    data class Block(val index: Int, val condition: Condition, val startMs: Long, val endMs: Long)

    val ORDER = listOf(Condition.KA60, Condition.KA300, Condition.KA300, Condition.KA60)
    const val WARMUP_MS = 30 * 60_000L
    const val TICK_MS = 10 * 60_000L

    // Previous nights the phone came off the charger 23:18 and 00:27; the alarm is 06:00, so stop with margin for
    // a late last tick.
    val START_AT: LocalTime = LocalTime.MIDNIGHT
    val STOP_AT: LocalTime = LocalTime.of(5, 45)

    /** Less than this left before [STOP_AT] (still charging, still full): skip tonight, try the next. */
    const val MIN_SPAN_MS = 3 * 60 * 60_000L

    /** The next [START_AT] after [nowMs]. */
    fun nextStart(nowMs: Long, zone: ZoneId): Long = next(nowMs, START_AT, zone)

    /** The [STOP_AT] that ends a night started (or waiting) at [fromMs]. */
    fun stopAfter(fromMs: Long, zone: ZoneId): Long = next(fromMs, STOP_AT, zone)

    /**
     * Whether a waiting night can start now. Off the charger only (the charger hides the drain), and below 100 %:
     * right after a full charge the charge counter stands still for about two hours (night 2, 2026-12-01).
     */
    fun canStart(plugged: Boolean, levelPercent: Int): Boolean = !plugged && levelPercent in 0..99

    fun tooLate(nowMs: Long, stopMs: Long): Boolean = stopMs - nowMs < MIN_SPAN_MS

    /** Warm-up, then [ORDER] in equal parts until [stopMs]. A short trial run passes a short warm-up. */
    fun blocks(startMs: Long, stopMs: Long, warmupMs: Long = WARMUP_MS): List<Block> {
        val warmupEnd = startMs + warmupMs
        val step = (stopMs - warmupEnd) / ORDER.size
        return listOf(Block(0, Condition.WARMUP, startMs, warmupEnd)) + ORDER.mapIndexed { i, c ->
            Block(i + 1, c, warmupEnd + i * step, if (i == ORDER.lastIndex) stopMs else warmupEnd + (i + 1) * step)
        }
    }

    /** The block running at [nowMs]; null once the night is over. */
    fun blockAt(blocks: List<Block>, nowMs: Long): Block? = blocks.firstOrNull { nowMs < it.endMs }

    /** When to wake next: the next block edge, but no later than [TICK_MS] from now. */
    fun nextTick(blocks: List<Block>, nowMs: Long): Long {
        val edge = blocks.map { it.endMs }.firstOrNull { it > nowMs } ?: return nowMs + TICK_MS
        return minOf(edge, nowMs + TICK_MS)
    }

    private fun next(fromMs: Long, at: LocalTime, zone: ZoneId): Long {
        val from = ZonedDateTime.ofInstant(Instant.ofEpochMilli(fromMs), zone)
        var t = from.with(at)
        if (!t.isAfter(from)) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }
}
