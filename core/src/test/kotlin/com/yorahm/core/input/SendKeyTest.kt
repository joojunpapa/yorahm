package com.yorahm.core.input

import kotlin.test.Test
import kotlin.test.assertEquals

class SendKeyTest {
    private fun hw(shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false) =
        SendKey.sends(softKeyboard = false, shift, ctrl, alt, meta)

    @Test
    fun `hardware keyboard - Enter and Ctrl+Enter send, Shift+Enter is a newline, Alt and Win do not send`() {
        assertEquals(true, hw())
        assertEquals(true, hw(ctrl = true))
        assertEquals(false, hw(shift = true))
        assertEquals(false, hw(ctrl = true, shift = true)) // the desk's zoom
        assertEquals(false, hw(alt = true))
        assertEquals(false, hw(meta = true))
    }

    @Test
    fun `on-screen keyboard - Enter is always a newline`() {
        assertEquals(false, SendKey.sends(softKeyboard = true, shift = false, ctrl = false, alt = false, meta = false))
        assertEquals(false, SendKey.sends(softKeyboard = true, shift = false, ctrl = true, alt = false, meta = false))
    }
}
