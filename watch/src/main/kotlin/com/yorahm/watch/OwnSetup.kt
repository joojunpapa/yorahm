package com.yorahm.watch

import com.yorahm.core.system.OwnCommands
import com.yorahm.core.system.OwnReply
import com.yorahm.ssh.SshConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Yorahm's own session system on the machines, as far as a person puts it there and takes it away (D254): what each of them says of it, and what is
 * being done there. What of that is to be shown and offered says [OwnSetupRule].
 *
 * The app holds it, not the screen: an install goes on when somebody leaves the settings, or the app. Of each machine one thing at a time.
 */
class OwnSetup(
    private val scope: CoroutineScope,
    /** Keeps the machine linked until its block is done ([Supervisor.holding]). */
    private val linked: suspend (host: String, suspend () -> Unit) -> Unit,
    private val connection: suspend (host: String) -> SshConnection?,
    /** What session systems the machine has is another matter now: it is asked for that once more ([Supervisor.retry]). */
    private val changed: (host: String) -> Unit,
) {
    enum class Doing { LOOKING, INSTALLING, REMOVING, SETTING }

    /** How the last thing that a person asked for has ended. */
    sealed interface End {
        data object Done : End

        /** Nothing was sent: the machine is not linked. */
        data object Offline : End

        /** The machine was asked and its answer never came. What has become of it the next look says. */
        data object Unknown : End

        /** It says no, and why ([OwnReply.why]). */
        data class Refused(val reply: OwnReply) : End
    }

    /** [told] = what it said last, null: nothing yet, or nothing that can be read. [asked]: it has been asked at least once. */
    data class Machine(val told: OwnReply? = null, val asked: Boolean = false, val doing: Doing? = null, val last: Doing? = null, val end: End? = null)

    private val _machines = MutableStateFlow<Map<String, Machine>>(emptyMap())
    val machines: StateFlow<Map<String, Machine>> = _machines

    /** Something that changes a machine is under way: keep the app's connection alive until it ends. */
    val isGoing: Boolean get() = _machines.value.values.any { it.doing != null && it.doing != Doing.LOOKING }

    fun of(host: String): Machine = _machines.value[host] ?: Machine()

    /** Asks what is there. Waits briefly for a machine that is still connecting; writes nothing on the machine. */
    fun look(host: String) = go(host, Doing.LOOKING) { ask(host, waitMs = RECONNECT_WAIT_MS) { OwnCommands.look() } }

    /** Puts it there, or this app's version in the place of an older one. */
    fun install(host: String) = change(host, Doing.INSTALLING, OwnCommands.program) { OwnCommands.install() }

    /** [shown] = what the person was told would go. If there is more by now nothing goes, and the reply says changed. */
    fun remove(host: String, shown: OwnCommands.Removal, alsoLinger: Boolean) = change(host, Doing.REMOVING) { OwnCommands.remove(alsoLinger, shown) }

    /** Whether programs of the account outlive its logins; null: it stays as it is, and is not asked again. */
    fun linger(host: String, on: Boolean?) = change(host, Doing.SETTING) { OwnCommands.linger(on) }

    /** D282: whether agents on [host] may pass extra options and folder settings when opening child sessions. */
    fun limits(host: String, relaxed: Boolean) = change(host, Doing.SETTING) { OwnCommands.limits(relaxed) }

    /** The person has read how it ended. */
    fun seen(host: String) = put(host) { copy(last = null, end = null) }

    private fun change(host: String, what: Doing, input: ByteArray? = null, command: () -> String) = go(host, what) {
        put(host) { copy(last = null, end = null) }
        val end = when (val said = ask(host, input = input, command = command)) {
            is Said.Reply -> if (said.reply.ok) End.Done else End.Refused(said.reply)
            Said.Nothing -> End.Unknown
            Said.Offline -> End.Offline
        }
        put(host) { copy(last = what, end = end) }
        if (end == End.Offline) return@go Said.Offline
        changed(host)
        ask(host) { OwnCommands.look() }
    }

    private sealed interface Said {
        data class Reply(val reply: OwnReply) : Said
        data object Nothing : Said
        data object Offline : Said
    }

    private suspend fun connectionWithin(host: String, waitMs: Long): SshConnection? {
        var waited = 0L
        while (true) {
            connection(host)?.let { return it }
            if (waited >= waitMs) return null
            delay(POLL_MS); waited += POLL_MS
        }
    }

    private suspend fun ask(host: String, waitMs: Long = 0L, input: ByteArray? = null, command: () -> String): Said {
        val at = connectionWithin(host, waitMs) ?: return Said.Offline
        return try {
            OwnReply.parseOrNull(if (input == null) at.exec(command()) else at.exec(command(), input))?.let(Said::Reply) ?: Said.Nothing
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Said.Nothing
        }
    }

    /** False, and nothing is done, while something else is under way there. [does] ends with a look: what the machine said of itself then is what is known. */
    private fun go(host: String, what: Doing, does: suspend () -> Said): Boolean {
        var free = false
        _machines.update { all ->
            val now = all[host] ?: Machine()
            free = now.doing == null
            if (free) all + (host to now.copy(doing = what)) else all
        }
        if (!free) return false
        scope.launch {
            var said: Said = Said.Nothing
            try {
                // A look changes nothing and may be cut off. It held the connections for the 15 s that it waits for a machine, and with them what was
                // paired meanwhile from being followed.
                if (what == Doing.LOOKING) said = does() else linked(host) { said = does() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // the settings were applied meanwhile, and with them went the connection
            } finally {
                put(host) { copy(told = (said as? Said.Reply)?.reply, asked = true, doing = null) }
            }
        }
        return true
    }

    private fun put(host: String, what: Machine.() -> Machine) = _machines.update { it + (host to (it[host] ?: Machine()).what()) }

    private companion object {
        const val RECONNECT_WAIT_MS = 15_000L
        const val POLL_MS = 500L
    }
}
