package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.input.Attachments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Messages with files on their way to a session (D233, D268). They belong to the app and not to the screen that sent them: a photo takes its
 * time, and meanwhile the person puts the phone away, goes on to another conversation or turns the phone.
 */
class Outbox(
    /** The app's own. */
    private val scope: CoroutineScope,
    private val kept: Kept,
) {
    /** The phone's storage, for when the app is ended in the middle. */
    interface Kept {
        /** On its way, or not sent and not seen yet: until then the words stand nowhere else. [delivering] = the session is being told by now. */
        fun going(address: String, name: String?, words: String, delivering: Boolean): Boolean
        fun sent(address: String, files: List<Attachments.Pending>)
        /** The conversation has the words back. The files wait where they waited before. */
        fun taken(address: String, draft: String?): String?
        /** What stands there from an app that was ended. */
        fun left(): List<Left>
    }

    data class Left(val address: String, val name: String?, val words: String, val delivering: Boolean)

    data class Message(
        val files: List<Attachments.Pending>,
        val words: String,
        /** What the person calls the session. A machine that cannot be reached any more no longer says it. */
        val name: String? = null,
        /** Where each file is, by its copy on the phone. */
        val stages: Map<String, Attachments.Stage> = emptyMap(),
        /** Null: on its way. */
        val end: End? = null,
        /** The conversation has shown how it ended. */
        val seen: Boolean = false,
    ) {
        /** It can have arrived. */
        val unknown: Boolean get() = (end as? End.Failed)?.why?.why == UNKNOWN.why
    }

    sealed interface End {
        data object Sent : End

        /** [why] = the session did not take the message, or nobody knows whether it did; null: a file did not go up, and nothing was said to the session. */
        data class Failed(val why: ActionResult?) : End
    }

    // The app was ended with these on their way. Whether one arrived nobody knows, so nothing is sent again by itself.
    private val _messages = MutableStateFlow(kept.left().associate { it.address to Message(emptyList(), it.words, it.name, end = End.Failed(if (it.delivering) UNKNOWN else null)) })

    /** The last one of each conversation, until the next, or until it has been sent and that was seen. */
    val messages: StateFlow<Map<String, Message>> = _messages

    /** Something is on its way: the app has to stay awake for it. */
    val isGoing: Boolean get() = _messages.value.values.any { it.end == null }
    fun isGoing(address: String): Boolean = _messages.value[address]?.let { it.end == null } == true

    /** Files that are up already, by their copy on the phone: a message that is tried again does not send them twice. */
    private val up: MutableMap<String, String> = ConcurrentHashMap()

    /**
     * Sends [words] with [files], in this order, as one message. False, and nothing is sent, while another one of this conversation is on its way or
     * how it ended has not been seen. [linked] keeps the machine linked until its block is done ([Supervisor.holding]). [upload] gives the path of
     * a file on the machine, null: it did not go up; then nothing is said to the session.
     */
    @Synchronized
    fun send(
        address: String, name: String?, files: List<Attachments.Pending>, words: String,
        linked: suspend (suspend () -> Unit) -> Unit, upload: suspend (Attachments.Pending) -> String?, deliver: suspend (paths: List<String>) -> ActionResult,
    ): Boolean {
        if (_messages.value[address]?.let { it.end == null || !it.seen } == true) return false
        if (!kept.going(address, name, words, delivering = false)) return false
        val stages = files.filter { it.local in up }.associate { it.local to Attachments.Stage.SENT }
        _messages.update { it + (address to Message(files, words, name, stages)) }
        scope.launch {
            var end: End = End.Failed(null)
            try {
                linked {
                    val paths = files.map { file -> up[file.local] ?: goUp(address, file, upload) }
                    if (null !in paths && kept.going(address, name, words, delivering = true)) {
                        end = End.Failed(UNKNOWN)
                        end = deliver(paths.filterNotNull()).let { if (it.ok) End.Sent else End.Failed(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // the settings were applied meanwhile, and with them went the connection
            } finally {
                if (end == End.Sent) {
                    files.forEach { up -= it.local }
                    kept.sent(address, files)
                }
                change(address) { copy(end = end) }
            }
        }
        return true
    }

    private suspend fun goUp(address: String, file: Attachments.Pending, upload: suspend (Attachments.Pending) -> String?): String? {
        // One that did not go up ends it: the rest would only make the person wait.
        if (_messages.value[address]?.stages?.containsValue(Attachments.Stage.FAILED) == true) return null
        change(address) { copy(stages = stages + (file.local to Attachments.Stage.UPLOADING)) }
        val path = try {
            upload(file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        path?.let { up[file.local] = it }
        change(address) { copy(stages = stages + (file.local to if (path != null) Attachments.Stage.SENT else Attachments.Stage.FAILED)) }
        return path
    }

    /** The conversation has shown how the message ended, and has its words back if it failed. Of such a one the stages of its files stay, for the next try. */
    @Synchronized
    fun seen(address: String, draft: String? = null): String? {
        val message = _messages.value[address]?.takeIf { it.end != null && !it.seen } ?: return null
        val restored = if (message.end is End.Failed) kept.taken(address, draft) ?: return null else null
        _messages.update { all -> if (message.end == End.Sent) all - address else all + (address to message.copy(seen = true)) }
        return restored
    }

    /** The person took this file back: it is on its way no more, and would go up anew. */
    fun forget(address: String, file: Attachments.Pending) {
        up -= file.local
        change(address) { copy(stages = stages - file.local) }
    }

    private fun change(address: String, how: Message.() -> Message) = _messages.update { all -> all[address]?.let { all + (address to it.how()) } ?: all }

    companion object {
        private val UNKNOWN = ActionResult(false, "unconfirmed", null, emptyList())

        /** The words of a message that failed, and what has been written since: neither goes for the other. */
        fun back(words: String, since: String): String = listOf(words, since).filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
