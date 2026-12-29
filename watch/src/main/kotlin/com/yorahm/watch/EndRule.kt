package com.yorahm.watch

import com.yorahm.core.hc.Resume
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can

/**
 * How a session goes from the phone (D98): one that runs is ended, one that has ended is taken off the list. What keeps it may have no way for the
 * one or for the other (D264). Every place that offers it goes by this, and so does the window that stands behind them.
 */
object EndRule {
    /** What stands for it in the menus of a session, and beside one that has ended in the list. */
    enum class Entry {
        /** It runs, and can be ended. */
        END,

        /** It has ended, and can be taken off the list. */
        REMOVE,

        /** It runs, and only somebody at its machine can end it. That is said where it would stand, for whoever looks for it. */
        ONLY_THERE,

        /** It has ended, and nobody has to take it off the list. */
        LEAVES_ITSELF;

        val offered: Boolean get() = this == END || this == REMOVE
    }

    fun entry(alive: Boolean, can: Set<Can>): Entry =
        if (alive) (if (Can.END in can) Entry.END else Entry.ONLY_THERE) else (if (Can.REMOVE in can) Entry.REMOVE else Entry.LEAVES_ITSELF)

    /**
     * It was cut off and can be opened again as it was. Only with its conversation: a shell alone would be a new session under an old name. Whoever is not
     * offered that can still take it off the list ([entry]).
     */
    fun opensAgain(session: Session): Boolean = !session.alive && session.cutOff != null && session.conversation != null && Can.AGAIN in session.can

    /** What the window says and asks. It can change while the window is open: a session ends by itself, too. */
    data class Window(
        val shown: String,
        val entry: Entry,
        /** An answer is under way, and is lost with it. */
        val working: Boolean,
        /** Its answer is finished and something that it has started runs on, in its own words. That ends too. Null: nothing does. */
        val background: String?,
        /** How its conversation goes on afterwards. Null for a shell. */
        val resume: Resume?,
        /** The sessions that end with it, as a person knows them. */
        val children: List<String>,
        /** It stays in the list until somebody takes it off, so both can be done at once. Else it leaves by itself. */
        val stays: Boolean,
        /** What was sent to it with hc's own command goes with it. */
        val files: Boolean,
    )

    fun window(state: WatchState, address: String): Window {
        val session = state.sessions[address]
        return Window(
            shown = state.shown(address), entry = state.end(address), working = session?.state == DisplayState.WORKING,
            background = session?.takeIf { it.state == DisplayState.BACKGROUND }?.let { it.status?.msg.orEmpty() }, resume = session?.let { Resume.of(it.agent) },
            children = state.sessions.values.filter { it.parent == address && it.alive }.map { it.shown },
            stays = Can.REMOVE in state.can(address), files = state.filesGoWith(address),
        )
    }
}
