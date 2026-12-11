package com.yorahm.watch

import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu

/**
 * D104: no standing key pad. Keys show only while a menu the app cannot turn into buttons waits on the terminal —
 * a dialog hc reports that is neither a tool permission nor a question, or one a / command opened.
 */
object KeyPadRule {
    /** A question or permission dialog is a menu too, but it has its own buttons (2026-12-03: the pad sat under them). */
    fun ownButtons(prompt: Prompt?) = prompt is Prompt.Permission || prompt is Prompt.Question

    fun needed(state: DisplayState?, prompt: Prompt?, menuOpen: Boolean): Boolean =
        !ownButtons(prompt) && (menuOpen || state == DisplayState.BLOCKED)

    /**
     * D173: the menu to keep from a screen read while the session showed [before] (when the read began) and [after]
     * (when it came back). A question or permission dialog's own footer (「Esc to cancel」) reads as a menu; kept, it
     * outlived the dialog — once answered, its text and the key pad showed until the next read (2026-12-05).
     */
    fun kept(read: Menu, before: Prompt?, after: Prompt?): Menu =
        if (ownButtons(before) || ownButtons(after)) Menu(false, read.sideways) else read
}
