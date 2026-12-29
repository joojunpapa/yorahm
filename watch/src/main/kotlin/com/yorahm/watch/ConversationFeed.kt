package com.yorahm.watch

import com.yorahm.core.state.ownerOf
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.CompactWindow
import com.yorahm.core.transcript.Entry
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.TranscriptCommands
import com.yorahm.core.transcript.TranscriptParser
import com.yorahm.core.transcript.fold
import com.yorahm.ssh.SshConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class FeedPhase { LOADING, LIVE, NO_CONVERSATION, OFFLINE }

/** What the conversation screen draws for one session. */
data class ConversationView(
    val items: List<ChatItem> = emptyList(),
    /**
     * Transcript lines the app could not wholly read (D62 ③): unreadable, with blocks left out, or read from an
     * unexpected shape (D157 A) — shown, so a format change is not silent. [ConversationFeed.oddLines] says which.
     */
    val unreadable: Int = 0,
    val phase: FeedPhase = FeedPhase.LOADING,
    /** Why there is no conversation, for the screen's wording: the machine's word (NotFound.why), or the phone's ([ConversationFeed.moved]). */
    val why: String? = null,
    val hasOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val cwd: String? = null,
    /** From the latest reply in the transcript (D103) — a change made since shows from the next reply on. */
    val model: String? = null,
    val effort: String? = null,
    /** Tokens in the context at the latest reply (D83). */
    val contextTokens: Long? = null,
    /** What the machine sets for the session's auto-compact window (D191); null until the machine was asked. */
    val compactWindow: CompactWindow? = null,
    /** The session's subagents (D22), read when the transcript is found, when it says that one has begun or ended, and on request. */
    val subagents: List<HelperLine.Subagent> = emptyList(),
)

/**
 * Reads one session's transcript on the machine that owns it (D96·D97): the last page, then new records as Claude Code
 * writes them, and older pages on request. Runs only while the conversation is open — the background keeps to the
 * filtered event stream (D47·D53). On /clear or a restarted Claude the follower stops and the transcript is found
 * again; on a drop it waits for the supervisor's connection to come back.
 */
class ConversationFeed(
    private val address: String,
    private var connection: suspend (host: String) -> SshConnection?,
    private val scope: CoroutineScope,
    private val retryMs: Long = 3_000,
    /** No Claude in that terminal right now: look again less often (each look sends the helper over SSH). */
    private val absentRetryMs: Long = 10_000,
    private val pageBytes: Int = TranscriptCommands.PAGE_BYTES,
    /** A subagent of the session instead of the conversation itself (D22, read-only). */
    private val agentId: String? = null,
    /** D148: what a cache kept of this conversation, read once before the first connection. */
    private val preload: (suspend () -> FeedSnapshot?)? = null,
    /** For the session systems that the phone knows. */
    private val commands: TranscriptCommands = TranscriptCommands,
) {
    private val host = ownerOf(address)
    private val terminal = address.substringAfter('/')
    private val _view = MutableStateFlow(ConversationView())
    val view: StateFlow<ConversationView> = _view

    private val lock = Mutex()
    private val records = sortedMapOf<Long, HelperLine.Record>()
    /**
     * The helper's own line for each record, and for each line that could not be read, kept for the cache (D148):
     * a line left out of the cache would no longer be counted, nor read by a newer parser (2026-12-04).
     */
    private val rawLines = sortedMapOf<Long, String>()
    /** The session the records belong to — from the machine, or from the cache before it answers. */
    private var knownSession: String? = null
    private var preloaded = false
    private val unreadable = mutableSetOf<Long>()
    private var unreadableNoOffset = 0
    private var session: HelperLine.Resolved? = null
    private var oldestFrom = 0L
    private var job: Job? = null
    /** Why there may be no conversation, where the phone knows more of that than the machine's helper, which has only not found one. */
    @Volatile private var known: () -> String? = { null }
    private val steps = Channel<Unit>(Channel.CONFLATED)
    /** How often it was looked for already since the session's last step, while one was about to begin. */
    private var soon = 0
    /** The tool calls that have started a subagent: what answers one of them says that it has ended. */
    private val agentCalls = mutableSetOf<String>()
    private var relisting: Job? = null

    /**
     * Starts reading; again after [stop] it carries on from what it holds (D148). [with] replaces the connection
     * source (a new supervisor after settings are applied).
     */
    fun start(with: (suspend (host: String) -> SshConnection?)? = null) {
        with?.let { connection = it }
        if (job != null) return // already reading — a screen opened twice in one frame
        if (_view.value.items.isNotEmpty()) update { copy(phase = FeedPhase.LOADING) }
        job = scope.launch {
            if (!preloaded) {
                preloaded = true
                preload?.let { load -> runCatching { load() }.getOrNull()?.let { lock.withLock { seed(it) } } }
            }
            var waited = 0L
            while (isActive) {
                val c = connection(host)
                val next = if (c == null) {
                    // Back from the background the machine's link takes a moment to come up again: that is fetching,
                    // not a lost connection, until it has taken a while.
                    update { copy(phase = if (waited < RECONNECT_GRACE_MS) FeedPhase.LOADING else FeedPhase.OFFLINE) }
                    waited += retryMs
                    retryMs
                } else try {
                    run(c)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    update { copy(phase = FeedPhase.OFFLINE) }
                    retryMs
                }
                if (_view.value.phase == FeedPhase.NO_CONVERSATION) withTimeoutOrNull(next) { steps.receive(); soon = 0 } else delay(next)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** A conversation has been found there before. */
    val began: Boolean get() = session != null

    /**
     * The session has taken a step. Where no conversation was found one may have begun with it: it is looked for now. [why] = the phone's own
     * word for it while there is none, [STARTING]; null: the machine's holds.
     */
    fun moved(why: () -> String?) {
        known = why
        steps.trySend(Unit)
    }

    /**
     * D148: what to keep for later — the session, the newest records' own lines up to [maxBytes], and from where
     * older ones are to be asked for. Null when nothing was read.
     */
    suspend fun snapshot(maxBytes: Int): FeedSnapshot? = lock.withLock {
        val sessionId = knownSession ?: return null
        if (rawLines.isEmpty()) return null
        var size = 0
        val kept = rawLines.entries.reversed().takeWhile { (_, line) -> (size + line.length + 1 <= maxBytes).also { if (it) size += line.length + 1 } }.reversed()
        if (kept.isEmpty()) return null
        val from = if (kept.size == rawLines.size) oldestFrom else kept.first().key
        FeedSnapshot(sessionId, _view.value.cwd, from, kept.map { it.value })
    }

    /**
     * D157 B: the lines behind [ConversationView.unreadable], oldest first — each line as the helper sent it, with what
     * the parser made of it. Lines without an offset (not JSON) are only counted.
     */
    suspend fun oddLines(): List<Pair<String, HelperLine>> = lock.withLock {
        unreadable.sorted().mapNotNull { offset -> rawLines[offset]?.let { raw -> raw to (records[offset] ?: parse(raw)) } }
    }

    /** The cache's records, shown at once; the machine's last page joins them when it is the same session. */
    private fun seed(s: FeedSnapshot) {
        if (records.isNotEmpty()) return
        knownSession = s.sessionId
        oldestFrom = s.oldestFrom
        s.lines.forEach { raw -> take(raw, parse(raw)) }
        _view.value = _view.value.copy(phase = FeedPhase.LOADING, cwd = s.cwd)
        publish()
    }

    /** One pass: find the transcript, show its last page, follow until it moves or the stream ends. Returns the wait before the next pass. */
    private suspend fun run(c: SshConnection): Long {
        if (steps.tryReceive().isSuccess) soon = 0 // what the session has done so far this look sees
        when (val found = TranscriptParser.parse(c.exec(commands.resolve(terminal)).trim())) {
            is HelperLine.Resolved -> {
                val to = loadLast(c, found)
                refreshSubagents(c, found.sessionId)
                var moved: HelperLine.Moved? = null
                c.lines(commands.follow(found.pid, target(found.sessionId), to))
                    .map { it to parse(it) }
                    .takeWhile { (_, line) -> (line !is HelperLine.Moved).also { if (line is HelperLine.Moved) moved = line } }
                    .collect { (raw, line) ->
                        val listed = lock.withLock { take(raw, line); publish(); aboutSubagents(raw, line) }
                        if (listed) refreshSubagents(SUBAGENT_FILE_MS)
                    }
                return when (moved?.why) {
                    null -> retryMs
                    "gone" -> SOON_MS // the phone hears half a second later that it has ended: until then it would be one that starts
                    else -> 0 // a /clear: find the new transcript at once
                }
            }
            is HelperLine.NotFound -> return absent(known() ?: found.why)
            else -> {
                // The machine cannot tell just now which one it is. What is shown stays, also that one is about to begin: that the phone knows by itself.
                if (_view.value.why == STARTING && known() == STARTING) return absent(STARTING)
                update { copy(phase = FeedPhase.OFFLINE) }
                return retryMs
            }
        }
    }

    /** There is no conversation, or none yet. Returns the wait before the next look. */
    private fun absent(why: String?): Long {
        update { copy(phase = FeedPhase.NO_CONVERSATION, why = why, items = emptyList(), hasOlder = false) }
        // One that waits for a login, or for somebody to trust the folder, can stand there for hours. Its next step is heard anyway.
        return if (why == STARTING && soon++ < SOON_LOOKS) SOON_MS else absentRetryMs
    }

    /** The last page. Earlier records stay when the new page joins them without a gap (a reconnect, not a /clear). */
    private suspend fun loadLast(c: SshConnection, found: HelperLine.Resolved): Long {
        val lines = c.exec(commands.page(target(found.sessionId), -1, pageBytes)).lineSequence().filter { it.isNotBlank() }.map { it to parse(it) }.toList()
        val page = lines.firstOrNull()?.second as? HelperLine.Page ?: error("no page header")
        lock.withLock {
            // The same session and no gap: what is held (a reconnect, or the cache — D148) stays and the page joins it.
            val joins = knownSession == found.sessionId && records.isNotEmpty() && page.from <= (records.lastKey())
            if (!joins) {
                records.clear(); rawLines.clear(); unreadable.clear(); unreadableNoOffset = 0
                oldestFrom = page.from
            }
            session = found
            knownSession = found.sessionId
            lines.drop(1).forEach { (raw, line) -> take(raw, line) }
            oldestFrom = minOf(oldestFrom, page.from)
            _view.value = _view.value.copy(phase = FeedPhase.LIVE, why = null, cwd = found.cwd, compactWindow = found.window)
            publish()
        }
        // A last page of nothing but tool calls (a subagent's last 256 KB of 1 MB, 2026-12-03) shows no words and
        // leaves nothing to scroll up to ask for more — go back until a message shows, a few pages at most.
        repeat(FILL_PAGES) {
            if (!_view.value.hasOlder || _view.value.items.any { it is ChatItem.User || it is ChatItem.Assistant }) return page.to
            if (!takeOlder(c, found)) return page.to
        }
        return page.to
    }

    /** One page before the oldest shown, into the records; false when there was none or the session changed. */
    private suspend fun takeOlder(c: SshConnection, s: HelperLine.Resolved): Boolean {
        val lines = c.exec(commands.page(target(s.sessionId), oldestFrom, pageBytes)).lineSequence().filter { it.isNotBlank() }.map { it to parse(it) }.toList()
        val page = lines.firstOrNull()?.second as? HelperLine.Page ?: return false
        lock.withLock {
            if (session?.sessionId != s.sessionId) return false // a /clear came in meanwhile
            lines.drop(1).forEach { (raw, line) -> take(raw, line) }
            oldestFrom = minOf(oldestFrom, page.from)
            publish()
        }
        return true
    }

    /** Older records, one page before the oldest shown. */
    fun loadOlder() {
        val s = session ?: return
        val v = _view.value
        if (!v.hasOlder || v.loadingOlder) return
        update { copy(loadingOlder = true) }
        scope.launch {
            try {
                val c = connection(host) ?: return@launch
                takeOlder(c, s)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // stays as it was; the next scroll asks again
            } finally {
                update { copy(loadingOlder = false) }
            }
        }
    }

    private fun target(sessionId: String) = agentId?.let { "$sessionId/$it" } ?: sessionId

    private fun parse(line: String) = TranscriptParser.parse(line, sidechain = agentId != null)

    /** Reads the session's subagent list again (D22) — e.g. when the person opens it —, [afterMs] from now; what was still waiting is dropped. */
    fun refreshSubagents(afterMs: Long = 0) {
        val s = session ?: return
        relisting?.cancel()
        relisting = scope.launch {
            delay(afterMs)
            connection(host)?.let { runCatching { refreshSubagents(it, s.sessionId) } }
        }
    }

    /** Whether this line says that a subagent has begun, or that one has ended: in its result, or in a notice where it ran beside the conversation. */
    private fun aboutSubagents(raw: String, line: HelperLine): Boolean = agentId == null && line is HelperLine.Record &&
        ("<task-notification>" in raw || line.entries.any { it is Entry.ToolUse && it.id in agentCalls || it is Entry.ToolResult && it.toolUseId in agentCalls })

    private suspend fun refreshSubagents(c: SshConnection, sessionId: String) {
        val list = (TranscriptParser.parse(c.exec(commands.subagents(sessionId)).trim()) as? HelperLine.Subagents)?.list ?: return
        update { copy(subagents = list) }
    }

    private fun take(raw: String, line: HelperLine) {
        when (line) {
            is HelperLine.Record -> {
                records[line.offset] = line
                rawLines[line.offset] = raw
                line.entries.forEach { if (it is Entry.ToolUse && it.name in AGENT_TOOLS) agentCalls += it.id }
                if (line.skipped > 0 || line.salvaged) unreadable += line.offset
            }
            is HelperLine.Unreadable -> line.offset?.let { unreadable += it; rawLines[it] = raw } ?: unreadableNoOffset++
            else -> Unit
        }
    }

    private fun publish() {
        val latest = records.values.lastOrNull { it.model != null }
        _view.value = _view.value.copy(
            model = latest?.model, effort = latest?.effort, contextTokens = latest?.contextTokens,
            items = fold(records.values.toList()),
            unreadable = unreadable.size + unreadableNoOffset,
            // Not while there is only the cache's part. The machine has not answered yet, and a screen with nothing to scroll asks once, when
            // it hears of older ones: that was lost, and the beginning of a short conversation with it (2026-12-24).
            hasOlder = oldestFrom > 0 && session != null,
        )
    }

    private fun update(change: ConversationView.() -> ConversationView) {
        _view.value = _view.value.change()
    }

    companion object {
        /** A [ConversationView.why]: it is about to begin one. It is looked for often then. */
        const val STARTING = "starting"

        /** Between two looks for a conversation that is about to begin, and so many of them. */
        private const val SOON_MS = 1_000L
        private const val SOON_LOOKS = 20

        /** At most this many pages (256 KB each) back before showing what there is. */
        private const val FILL_PAGES = 8

        /** What Claude Code calls the tool that starts a subagent; Task is its older name. */
        private val AGENT_TOOLS = setOf("Agent", "Task")

        /** A subagent's own file comes a moment after the line that tells of it. */
        private const val SUBAGENT_FILE_MS = 1_000L

        /** How long a link coming up again counts as fetching rather than offline. */
        private const val RECONNECT_GRACE_MS = 10_000L
    }
}
