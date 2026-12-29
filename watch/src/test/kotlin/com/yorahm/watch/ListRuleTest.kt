package com.yorahm.watch

import com.yorahm.watch.ListRule.Dot.COMING
import com.yorahm.watch.ListRule.Dot.WAITS
import com.yorahm.watch.ListRule.Dot.WELL
import com.yorahm.watch.ListRule.Dot.WRONG
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the list shows of the machines (D9). The sessions that have ended: [EndRuleTest]. What is said over it: [WatchStateTest]. */
class ListRuleTest {
    @Test
    fun `the dot is red where a machine ought to be there and is not, and grey where nothing is wrong with it`() {
        val table = mapOf(
            Link.CONNECTING to COMING, Link.UP to WELL, Link.CLOSED to WAITS, Link.DOWN to WRONG,
            // It is connected, and somebody has to install something.
            Link.NO_SYSTEM to WAITS,
            Link.NOT_FOUND to WRONG, Link.NEEDS_VPN to WAITS, Link.AWAY to WAITS, Link.OFFLINE to WAITS, Link.OTHER_KEY to WRONG, Link.REFUSED to WRONG, Link.UNCHECKED to WAITS,
        )
        assertEquals(table, Link.entries.associateWith(ListRule::dot))
    }
}
