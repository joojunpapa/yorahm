package com.yorahm.core.hc

import com.yorahm.core.system.Adapter

/**
 * What keeps the terminals on a machine and tells what goes on in them: hc ([HcSystem]), so far. A machine can have several of these at
 * once, each with a stream of its own, so one of them knows nothing of the machine that it is asked on, nor of the others there. Which ones
 * the phone knows, and which a machine has, is for [com.yorahm.core.system.SessionSystems].
 *
 * The phone runs one of its two commands, the one for the app's mode, and reads it line by line: first all the terminals there are
 * ([HcMessage.Snapshot], [HcMessage.Listed]; after a drop that shows what was missed, D54), then each change. A system that has to leave
 * changes out sends all the terminals again, also in the background, or alerts would be lost. The command goes on until its stdin closes
 * ([RemoteCommand.untilStdinCloses]). One that ends by itself says that this system gives no answer, and is begun again after a while.
 */
interface SessionSystem {
    /** What it calls itself in its lines. No two systems of a machine have the same. */
    val name: String

    /**
     * What the names of its terminals begin with, with a dot behind it (`h` for `h.term_1`), "" only for hc. So two systems of one machine
     * never have a terminal of the same name, and what one of them says of a name that is not its own does not count
     * ([com.yorahm.core.state.StreamState]).
     */
    val letter: String

    /** What goes out with every command that asks something of it. */
    val adapter: Adapter

    /** While the app is in front: everything there is to tell. */
    val full: String

    /**
     * In the background (D53): what alerts need and nothing else. The machine keeps the rest to itself, so the phone's radio can sleep.
     * [includeWorking] = the switch into working too, for the notification of the sessions at work (D15). Only one machine is asked
     * then (D47): a session on another one rings only if this system passes it on, as hc does.
     */
    fun background(includeWorking: Boolean): String

    /** Opens a session that was cut off once more ([com.yorahm.core.system.Can.AGAIN]): the reply has its new address. */
    fun again(terminal: String): String = throw CannotThere(this)

    /** What a line of either says. Never throws: a bad line from a machine ([HcMessage.Malformed]) must not end the stream. */
    fun parse(line: String): HcMessage
}

/** hc, with a stream of its own ([HcStreamParser]). All others tell whole records ([com.yorahm.core.system.ListedSystem]). */
object HcSystem : SessionSystem {
    override val name = "hc"
    override val letter = ""
    private const val FILES = "/com/yorahm/core/system"
    private val reads = listOf("$FILES/hc.py")
    private val knows = reads + listOf(RemotePython.PROGRAMS, "$FILES/hc_records.py")

    private val presses = knows + "$FILES/hc_acts.py"
    private val pastes = presses + "$FILES/hc_window.py"

    override val adapter = Adapter(
        reads, knows, lists = knows + "$FILES/hc_here.py", here = reads + "$FILES/hc_here.py",
        presses = presses, messages = pastes, dialogText = listOf("$FILES/hc_window.py"), stops = pastes + "$FILES/hc_stop_view.py",
        launches = knows + listOf("$FILES/hc_here.py", "$FILES/hc_acts.py", "$FILES/hc_window.py", "$FILES/hc_stop_view.py"),
    )
    override val full: String get() = HcCommands.full
    override fun background(includeWorking: Boolean): String = HcCommands.background(includeWorking)
    override fun parse(line: String): HcMessage = HcStreamParser.parse(line)
}
