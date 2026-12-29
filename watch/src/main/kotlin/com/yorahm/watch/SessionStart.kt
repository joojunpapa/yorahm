package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.LaunchTicket
import com.yorahm.core.system.Can
import kotlinx.coroutines.delay

/**
 * The start of a session that the phone follows ([LaunchTicket]). Its machine says how far that has come, in one word for each step (`startup`,
 * launch.py). The agents have different ones; what follows from them is the same.
 */
object SessionStart {
    /**
     * Asks until the agent is there, then comes back. [seen] gets every answer before that. All that is known of a start stands on the terminal: where
     * that cannot be read (D264) nobody would ever hear that the agent is there, so nothing is waited for.
     */
    suspend fun follow(control: SessionControl, address: String, launch: LaunchTicket, seen: (ActionResult) -> Unit) {
        while (true) {
            val step = control.startup(address, launch)
            if (step.startup == "ready" || step.why == "cannot") return
            seen(step)
            delay(if (step.startup in OVER) 4_000L else 1_500L)
        }
    }

    /** It goes on by itself, or nothing is known of it yet. */
    fun goesOn(step: ActionResult?): Boolean = step == null || step.startup in GOES_ON

    /** The version it has updated itself to: it has ended with that, and the command has to be given once more. */
    fun updated(step: ActionResult?): String? = step?.version?.takeIf { step.startup == "complete" }

    /** The terminal itself can be looked at meanwhile, by what can be done with the session ([WatchState.can]). */
    fun shows(can: Set<Can>): Boolean = Can.READ in can

    /** The command can be given once more from here ([updated]): it is typed, with Enter behind it. */
    fun restarts(can: Set<Can>): Boolean = Can.WORDS in can && Can.KEYS in can

    private val GOES_ON = setOf("starting", "updating", "downloading", "installing")

    /** Nothing comes after these unless somebody does something at the terminal. */
    private val OVER = setOf("complete", "failed", "missing", "unavailable")
}
