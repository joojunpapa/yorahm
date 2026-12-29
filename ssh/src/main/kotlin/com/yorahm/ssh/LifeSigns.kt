package com.yorahm.ssh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Whether the machine at the other end is still there (D86): it is asked every so often, and given up when it stays silent.
 *
 *  - **Anything that comes in is a sign of life**, not only the answer: behind a file on a slow way the answer comes much later, and
 *    counting answers alone cut downloads that were under way. Only in the first moment after a question nothing but the answer counts
 *    ([alive]).
 *  - **Lost rounds are counted, not time.** The waits stand still while the phone sleeps, and before a machine is given up it is asked once
 *    more, with the phone awake: a phone that wakes up hears what has come in the meantime before it judges.
 *  - **Judging takes none of sshj's locks.** Asking does: a question waits behind an upload that no longer moves, and sshj's own counter
 *    waits with it — such a machine was still "connected" after 25 intervals (sshj 0.41.2). So one question is asked at a time, apart.
 */
internal class LifeSigns(
    private val scope: CoroutineScope,
    private val line: Line,
    /** False once the connection has ended by itself. */
    private val running: () -> Boolean,
    /** Sends a question. What it returns tells whether it has been answered by then. */
    private val ask: () -> () -> Boolean,
    everyMs: Long,
    private val checkMs: Long,
    private val strayMs: Long,
) {
    private val every = MutableStateFlow(everyMs)
    private val asking = AtomicBoolean()

    init {
        scope.launch { every.collectLatest { if (it > 0) watch(it) } }
    }

    fun every(ms: Long) {
        every.value = ms
    }

    private suspend fun watch(everyMs: Long) {
        delay(everyMs)
        var lost = 0
        while (true) {
            val before = line.heard
            question()
            delay(everyMs)
            if (line.heard != before) lost = 0 else lost++
            if (lost == LOST_ROUNDS) {
                if (!alive(checkMs)) return
                lost = 0
            }
        }
    }

    /**
     * Asks now; a machine that does not show within [withinMs] that it is there is cut off. What comes in the first moment and is not the answer was on
     * its way before, so it has to go on: one packet of an upload whose network had just gone kept its connection for minutes (measured, 2026-12-24).
     */
    suspend fun alive(withinMs: Long): Boolean {
        var answered = question()
        val there = withTimeoutOrNull(withinMs) {
            var before = line.heard
            var stray = strayMs
            while (running() && answered?.invoke() != true && line.heard == before) {
                delay(LOOK_MS)
                if (answered == null) answered = question()
                stray -= LOOK_MS
                if (stray > 0) before = line.heard
            }
            running()
        } ?: false
        if (!there) line.cut()
        return there
    }

    /**
     * Whether it has been answered by now. Null while the one before still waits for its turn to go out: nothing was asked, and the answer to that one may come
     * in the first moment, where it does not count. So whoever waits asks again then, or a machine that is there was cut off.
     */
    private fun question(): (() -> Boolean)? {
        if (!asking.compareAndSet(false, true)) return null
        val answered = AtomicReference<() -> Boolean> { false }
        scope.launch(Dispatchers.IO) {
            try {
                answered.set(ask())
            } catch (_: Exception) {
                // the connection has ended, and everything that waits on it hears that by itself
            } finally {
                asking.set(false)
            }
        }
        return { answered.get()() }
    }

    private companion object {
        const val LOST_ROUNDS = 3
        const val LOOK_MS = 25L
    }
}
