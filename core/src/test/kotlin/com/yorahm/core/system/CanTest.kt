package com.yorahm.core.system

import com.yorahm.core.system.Can.AGAIN
import com.yorahm.core.system.Can.END
import com.yorahm.core.system.Can.KEYS
import com.yorahm.core.system.Can.LABEL
import com.yorahm.core.system.Can.READ
import com.yorahm.core.system.Can.RELAY
import com.yorahm.core.system.Can.REMOVE
import com.yorahm.core.system.Can.START
import com.yorahm.core.system.Can.WORDS
import com.yorahm.core.hc.HcSystem
import kotlin.test.Test
import kotlin.test.assertEquals

class CanTest {
    @Test
    fun `each word of a system says what the phone can do by it, and one that is new says nothing`() {
        val words = mapOf(
            "read" to setOf(READ), "type" to setOf(WORDS, KEYS), "start" to setOf(START), "kill" to setOf(END), "remove" to setOf(REMOVE), "label" to setOf(LABEL),
            "relay" to setOf(RELAY), "again" to setOf(AGAIN), "fly" to emptySet(), "KILL" to emptySet(), "" to emptySet(),
        )
        assertEquals(words, words.mapValues { Can.of(listOf(it.key)) })
        assertEquals(Can.ALL, Can.of(words.keys))
        // What hc's adapter says of itself (hc_here.py). The phone does not ask it: hc's stream does not say.
        val hc = Regex("can = \\[(.*)]").find(javaClass.getResource("/com/yorahm/core/system/hc_here.py")!!.readText())!!.groupValues[1]
        assertEquals(Can.HC, Can.of(hc.split(", ").map { it.trim('"') }))
    }

    @Test
    fun `nobody adds to what another allows`() {
        fun some(bits: Int) = Can.entries.filterTo(mutableSetOf()) { bits shr it.ordinal and 1 == 1 }
        for (one in 0 until 512 step 13) for (other in 0 until 512 step 11) {
            val left = Can.allowed(some(one), some(other))
            assertEquals(emptySet(), left - (some(one) intersect some(other)), "$one $other")
            assertEquals(left, Can.allowed(some(other), some(one)))
            assertEquals(left, Can.allowed(left), "once is enough")
        }
        for (set in listOf(Can.ALL, setOf(READ), emptySet())) assertEquals(set, Can.allowed(Can.ALL, set))
    }

    @Test
    fun `nothing is typed where nobody can look first, no words without the Enter behind them, and no session begun without its command`() {
        val table = mapOf(
            Can.ALL - READ to setOf(END, REMOVE, LABEL, RELAY, AGAIN),
            Can.ALL - WORDS to setOf(READ, KEYS, END, REMOVE, LABEL, RELAY, AGAIN),
            Can.ALL - KEYS to setOf(READ, END, REMOVE, LABEL, RELAY, AGAIN),
            // The others stand each by itself.
            Can.ALL - START to Can.ALL - START, Can.ALL - END to Can.ALL - END, Can.ALL - REMOVE to Can.ALL - REMOVE, Can.ALL - LABEL to Can.ALL - LABEL, Can.ALL - RELAY to Can.ALL - RELAY,
            setOf(WORDS, KEYS) to emptySet(), setOf(READ, WORDS, KEYS, START) to setOf(READ, WORDS, KEYS, START), setOf(READ, START, END) to setOf(READ, END),
        )
        assertEquals(table, table.mapValues { Can.allowed(it.key) })
    }

    @Test
    fun `where the phone cannot type yet there is only something to look at, whatever the system can`() {
        assertEquals(setOf(READ, RELAY), Adapter("/a.py").can)
        assertEquals(Can.HC, Adapter(listOf("/a.py"), listOf("/a.py"), listOf("/a.py"), presses = listOf("/b.py")).can)
        assertEquals(listOf(Can.HC, Can.ALL), listOf(HcSystem.adapter.can, OwnSystem.adapter.can))
        assertEquals(emptySet(), Can.allowed(TestSystems.small.adapter.can, setOf(WORDS, KEYS)))
    }
}
