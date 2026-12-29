package com.yorahm.watch

import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu

/**
 * D104: no standing key pad. Keys show only while a menu the app cannot turn into buttons waits on the terminal —
 * a dialog hc reports that is no tool permission, question or plan, or one a / command opened.
 */
object KeyPadRule {
    /**
     * A question, permission or plan is a menu too, but it has its own buttons (2026-12-03: the pad sat under them).
     * Where it cannot have them, its card brings the keys itself ([DialogReads]).
     */
    fun ownButtons(prompt: Prompt?) = prompt is Prompt.Permission || prompt is Prompt.Question || prompt is Prompt.Plan || prompt is Prompt.Untold || prompt is Prompt.Request

    /** [can]: keys go to that session at all ([Ability.KEYS]). */
    fun needed(state: DisplayState?, prompt: Prompt?, menuOpen: Boolean, can: Boolean = true): Boolean =
        can && !ownButtons(prompt) && (menuOpen || state == DisplayState.BLOCKED)

    /** It works, so there is something to stop. That takes a key, and no words ([can] as in [needed]). */
    fun stops(state: DisplayState?, can: Boolean): Boolean = can && state == DisplayState.WORKING

    /** It waits, and nothing shows yet what for: a machine that tells what stands there has seen neither a request nor a menu. */
    fun undrawn(state: DisplayState?, menu: Menu): Boolean = state == DisplayState.BLOCKED && !menu.open && menu.request == null

    /**
     * D173 · D240: the menu to keep from a screen read while the session showed [before] (when the read began) and
     * [after] (when it came back). A question or permission dialog's own footer (「Esc to cancel」) reads as a menu;
     * kept, it outlived the dialog (2026-12-05). Likewise, a `/model` or `/effort` picker opened by the app's own
     * model dialog ([appPickingBefore] / [appPickingAfter]) must not pop up the terminal key pad behind the dialog
     * and stay stuck after the dialog closes it (2026-12-18).
     */
    fun kept(
        read: Menu,
        before: Prompt?,
        after: Prompt?,
        appPickingBefore: Boolean = false,
        appPickingAfter: Boolean = false,
    ): Menu =
        if (ownButtons(before) || ownButtons(after) || appPickingBefore || appPickingAfter) Menu(false, read.sideways) else read
}
