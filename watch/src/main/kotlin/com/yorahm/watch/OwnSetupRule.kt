package com.yorahm.watch

import com.yorahm.core.system.OwnCommands
import com.yorahm.core.system.OwnProgram
import com.yorahm.core.system.OwnReply

/** What the settings show of Yorahm's own session system on a machine, and what they offer there (D254). */
object OwnSetupRule {
    enum class There {
        /** It has not been asked, or says nothing. */
        UNKNOWN,

        /** Another system keeps the sessions there. Nothing is offered: that one is what the person has chosen. */
        OTHER,

        /** Nothing is there, and ours can be put there. */
        FREE,

        /** Its Python is too old, or it has none. */
        NO_PYTHON,

        /** Something of somebody else's stands in its place. */
        TAKEN,

        /** Ours, as this app has it. */
        HERE,

        /** Ours, and this app has a newer one: for new sessions, for one that runs keeps what it was begun with. */
        OLDER,

        /** Ours, put there by a newer app. */
        NEWER,

        /** The program is gone, and sessions of it run on. */
        LEFT_OVER,
    }

    /** [others] = the systems that keep sessions there. [stray]: how many sessions run whose folder is gone. */
    data class View(
        val there: There, val others: List<String> = emptyList(), val version: String? = null, val stray: Int = 0,
        val install: Boolean = false, val update: Boolean = false, val remove: Boolean = false,
        /** Sessions there end with the last login, and nobody has been asked yet whether that is to stay so. */
        val asksLinger: Boolean = false,
        /** D282: the per-machine agent session limits switch is shown only where Yorahm's own runner is installed. */
        val showLimits: Boolean = false,
        val limitsRelaxed: Boolean = false,
    )

    fun view(told: OwnReply?, own: String = OwnProgram.version): View {
        if (told == null || !told.ok) return View(if (told?.why == "python") There.NO_PYTHON else There.UNKNOWN)
        val version = told.version
        val there = when {
            version != null -> compared(version, own).let { if (it == 0) There.HERE else if (it > 0) There.NEWER else There.OLDER }
            told.free != true -> There.TAKEN
            told.unreachable.isNotEmpty() || told.sessions.isNotEmpty() -> There.LEFT_OVER
            told.others.isNotEmpty() -> There.OTHER
            else -> There.FREE
        }
        val ours = version != null || there == There.LEFT_OVER
        return View(
            there, told.others, version, stray = told.unreachable.size,
            install = there == There.FREE || there == There.LEFT_OVER && told.others.isEmpty(), update = there == There.OLDER, remove = ours,
            asksLinger = version != null && told.ends == true && told.lingers != true && !told.asked,
            showLimits = version != null,
            limitsRelaxed = version != null && told.limitsRelaxed,
        )
    }

    /** What a removal takes along, as the person is asked: the names of the sessions that end, and whether the switch for logging out can go back too. */
    data class Removal(val shown: OwnCommands.Removal, val names: List<String>, val nameless: Int, val lingers: Boolean)

    fun removal(told: OwnReply): Removal {
        val names = told.live.map { told.sessions[it] }
        return Removal(
            OwnCommands.Removal(told.version, told.live + told.unreachable), names.filterNotNull().sorted(), names.count { it == null } + told.unreachable.size,
            lingers = told.lingeringOwned,
        )
    }

    private fun compared(a: String, b: String): Int {
        val (one, other) = listOf(a, b).map { version -> version.split('.').map { it.toLongOrNull() ?: 0 } }
        return (0 until maxOf(one.size, other.size)).map { (one.getOrNull(it) ?: 0).compareTo(other.getOrNull(it) ?: 0) }.firstOrNull { it != 0 } ?: 0
    }
}
