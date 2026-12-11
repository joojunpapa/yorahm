package com.yorahm.core.input

/**
 * D143: which Enter sends the input box. A hardware keyboard (DeX, Bluetooth) sends on Enter or Ctrl+Enter and makes a
 * newline on Shift+Enter, as Orca, Paseo, ChatGPT and claude.ai do on a desktop. The on-screen keyboard has no
 * modifiers, so its Enter stays a newline and the button sends — messages to Claude often run several lines.
 */
object SendKey {
    /** Alt and Meta are left alone: no app sends with them, and DeX keeps Win+Enter for itself. */
    fun sends(softKeyboard: Boolean, shift: Boolean, ctrl: Boolean, alt: Boolean, meta: Boolean): Boolean =
        !softKeyboard && !shift && !alt && !meta

    /** The hardware keys the shortcut list names (D152), and whether each sends — checked against [sends] in a test. */
    val HARDWARE: List<Pair<String, Boolean>> = listOf("ENTER" to true, "Ctrl+ENTER" to true, "Shift+ENTER" to false)
}
