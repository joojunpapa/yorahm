package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.state.DisplayState
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What stands on a session's terminal over the key pad (D104, D127), and when it is read: a menu that opens or closes there tells nobody. There
 * is one for each conversation on the screen, whichever agent it is with.
 */
class MenuReads(
    /** The pane's. On a phone the next conversation takes the same pane: a look that is under way then is still made, and nobody sees what it brings. */
    private val scope: CoroutineScope,
    /** What stands there now; null when it cannot be read. Then the last one stays: closing it took the keys away with a dialog still open. */
    private val look: suspend () -> Menu?,
    /** The app itself is at a picker there, in a window of its own: that is no menu for the pad (D240). */
    private val picking: () -> Boolean,
    /** Comes back once the app is in front. */
    private val inFront: suspend () -> Unit,
) {
    /** [stale] = from before the last key that went there: what shows is the step before. */
    data class State(val menu: Menu = Menu(open = false, sideways = false), val stale: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val menu get() = _state.value.menu

    /** One at a time: a read begun before the last key would bring back the step before it. */
    private var reading: Job? = null

    private suspend fun read(): Menu? {
        if (picking()) return null
        return look()?.let { KeyPadRule.kept(it, before = null, after = null, appPickingAfter = picking()) }
    }

    /** The machine has seen this one, as it refused something over it. */
    fun show(menu: Menu) {
        _state.value = _state.value.copy(menu = menu)
    }

    /** Reads it in [after] ms. After a key it goes on until it could be read: OK stays off for so long. */
    fun again(after: Long = SOON_MS) {
        reading?.cancel()
        reading = scope.launch {
            delay(after)
            while (true) {
                read()?.let { _state.value = State(it) }
                if (!_state.value.stale) return@launch
                delay(DialogReads.PAUSE_MS)
                inFront() // only while someone looks
            }
        }
    }

    /** A key or an answer went there, or was refused: what shows is the step before, until it has been read again. */
    fun pressed(after: Long = DialogReads.DRAW_MS) {
        _state.value = _state.value.copy(stale = true)
        again(after)
    }

    /**
     * As the conversation comes on the screen. A menu may already be open (left from the desktop, or before an update), or open just after: a
     * new session draws its startup dialog seconds after the app opens it (2026-12-04, the autocompact notice — the first read had found none
     * and the app looked no more, so it showed nothing until a send was refused). Looks for 15 s, or until one is found.
     */
    suspend fun begin() {
        repeat(LOOKS) {
            read()?.let { show(it); if (it.open || it.request != null) return }
            delay(DialogReads.PAUSE_MS)
        }
    }

    /**
     * The session has moved on, to this [state]. A menu closed on the terminal (Esc there) sends no event of its own: look again, or the pad
     * and the old menu stay (2026-12-03: a dialog already gone still showed while it worked). Waiting on something with no buttons of its
     * own: read what it asks, to show it over the pad.
     */
    fun moved(state: DisplayState?) {
        if (menu.open || menu.request != null || state == DisplayState.BLOCKED) again()
    }

    /** Looks for what is not drawn yet ([AgentConversation.undrawn]), until it is cancelled. */
    suspend fun untilDrawn() {
        while (true) {
            delay(DialogReads.PAUSE_MS)
            read()?.let(::show)
        }
    }

    /** [text] was sent, and this came of it. */
    fun sent(text: String, result: ActionResult) {
        when {
            // The key pad shows, with the menu the helper saw when it refused (D127) — on 2026-12-04 it showed the refusal's line alone: no
            // keys, no words, answered in a terminal app.
            result.why == MENU || result.why == DIALOG -> (result.agent?.let(Menu::of) ?: result.screen?.let { Menu.of(it, open = true) })?.let(::show) ?: unseen()
            // After a / command, and after any try while a menu shows — it may have been closed on the terminal.
            menu.open || (result.ok && text.trimStart().startsWith("/")) -> again()
        }
    }

    /** Files were sent, and this came of it. A menu of Claude Code's that came along is not taken, unlike in [sent]: it shows with the next look. */
    fun sentFiles(result: ActionResult) {
        if (result.why == MENU || result.why == DIALOG) result.agent?.let { show(Menu.of(it)) } ?: unseen()
    }

    /** One is open there, and no more is known of it: the keys come first, then its text. */
    private fun unseen() {
        show(menu.copy(open = true))
        again()
    }

    companion object {
        /** For what was typed to be drawn. */
        const val SOON_MS = 900L

        private const val LOOKS = 10
        private const val MENU = "menu"
        private const val DIALOG = "dialog"
    }
}
