package com.yorahm.core.hc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UltracodeTest {
    /** Real screens, by width and by what had been done (「=== 45 on, idle, then」). */
    private val screens = javaClass.getResource("/hc/screens/ultracode.txt")!!.readText().split(Regex("(?m)^=== ")).drop(1).map { it.substringBefore('\n') to it.substringAfter('\n') }

    @Test
    fun `on and off as Claude Code shows it, at every width, idle and at work`() {
        val seen = screens.filter { "without workflows" !in it.first }
        assertEquals(4 * 13, seen.size)
        for ((name, screen) in seen) {
            val done = name.substringAfter(' ')
            val on = !done.startsWith("before") && !done.startsWith("off") && done != "a name, then"
            val now = Ultracode.seen(screen)
            // Another notice took the place there, so only the edge of the box says it.
            assertEquals(on.takeUnless { "ctrl+y to paste" in screen }, now.on, "$name\n$screen")
            assertEquals(on && "a name" !in done, now.named, name)
            assertNull(now.refused, name)
        }
    }

    @Test
    fun `refused where workflows are off, idle and at work, and never taken for on`() {
        val seen = screens.filter { "without workflows" in it.first }.associate { it.first.substringAfter("workflows ") to Ultracode.seen(it.second) }
        assertEquals(13, seen.size)
        val why = "Ultracode needs dynamic workflows turned on (see /config). Options: low, medium, high, xhigh, max, auto"
        for ((name, s) in seen) {
            assertEquals(false, s.on == true, name)
            assertEquals(why.takeIf { name.startsWith("on, idle") || name.startsWith("on, 6 s") || name.startsWith("on, words") || name.startsWith("on again") || name.startsWith("6 s") || name.startsWith("a name, on") }, s.refused, name)
        }
    }

    @Test
    fun `an answer that begins like it, a session that is named ultracode, and a screen without the input box`() {
        fun box(above: String, name: String = " ultracode ─") = "$above\n────────$name\n❯ \n────────────────────\n"
        assertEquals(false, Ultracode.seen(box("      ◐ high · /effort")).on)
        assertEquals(false, Ultracode.seen(box("❯ /effort ultracode off\n  ⎿  Ultracode off. Effort stays high.\n")).on)
        assertEquals(null to true, Ultracode.seen(box("● Done.")).let { it.on to it.named })
        for (said in listOf("● The label:\n  Ultracode on is the label.", "● So:\n  Ultracode off", "● So:\n  Ultracode needs a plan", "● So:\n  Ultracode…"))
            assertEquals(null to null, Ultracode.seen(box(said, "")).let { it.on to it.refused }, said)
        // Even word for word: what is said in the talk stands over the row that is Claude Code's own.
        for (words in listOf("Ultracode on (this session only): dynamic workflows on every task.", "Ultracode off. Effort stays high.", "◐ high · ultracode · /effort"))
            assertEquals(null to null, Ultracode.seen(box("● It says:\n  $words\n", "")).let { it.on to it.refused }, words)
        assertEquals(null to null, Ultracode.seen("  Effort\n\n   Ultracode  on").let { it.on to it.named })
    }
}
