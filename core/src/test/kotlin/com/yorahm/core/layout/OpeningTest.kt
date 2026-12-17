package com.yorahm.core.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** D238: the phone's conversation stays on the phone; only a session asked to open reaches the desk. */
class OpeningTest {
    @Test
    fun `a conversation left open on the phone is not asked of the desk when the screen grows wide`() {
        val desk = Opening().show("desk/t1").onDesk()
        assertNull(desk.asked) // nothing for the placement picker
        assertNull(desk.phone)
    }

    @Test
    fun `back on the phone after the desk - the session list`() {
        assertEquals(Opening(), Opening().show("desk/t1").onDesk().onPhone())
    }

    @Test
    fun `a session asked on the desk waits for the desk, then is gone`() {
        val asked = Opening().ask("desk/t2").onDesk()
        assertEquals("desk/t2", asked.asked)
        assertEquals(Opening(), asked.taken())
    }

    @Test
    fun `a session asked on the phone becomes its conversation`() {
        assertEquals(Opening(phone = "desk/t2"), Opening().show("desk/t1").ask("desk/t2").onPhone())
        assertEquals(Opening(phone = "desk/t1"), Opening(phone = "desk/t1").onPhone()) // nothing asked: unchanged
    }

    @Test
    fun `ending the session the phone shows goes back to the list, ending another does not`() {
        assertNull(Opening(phone = "desk/t1").closed("desk/t1").phone)
        assertEquals("desk/t1", Opening(phone = "desk/t1").closed("desk/t9").phone)
    }
}
