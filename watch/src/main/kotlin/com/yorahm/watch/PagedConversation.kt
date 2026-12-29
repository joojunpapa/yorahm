package com.yorahm.watch

import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.TranscriptPage
import com.yorahm.core.transcript.fold
import java.util.TreeMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A conversation that its machine gives out in pages of the agent's own record (Codex D199, Antigravity D236), for as long as it is on
 * the screen: the newest page, then what has come since, and the pages before when they are asked for. Claude Code's comes line by line
 * and stays on the phone ([ConversationFeed]).
 */
class PagedConversation<R>(
    /** The rows of the conversation the phone knows from byte `start` on, or with -1 the last ones before byte `end`; null: no answer. */
    private val read: suspend (known: String?, start: Long, end: Long) -> TranscriptPage<R>?,
    /** Where in the record a row stands. Of two in the same place the one that came later counts. */
    order: Comparator<R>,
    /** What all the rows that are held say: the words, the model, and what else [State] has a place for. */
    private val draw: (rows: List<R>) -> State,
) {
    data class State(
        val view: ConversationView = ConversationView(),
        /** Room in the context, in percent; null where the record does not say how much there is. */
        val contextLeft: Int? = null,
        /** The limits of its account as the record last had them, for when the account itself cannot be asked (Codex). */
        val usage: CodexTranscript.UsageReport? = null,
        /** The person has to say which conversation it is (D201). */
        val needsLink: Boolean = false,
        /** The person has said so. */
        val linked: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val lock = Mutex()
    private val rows = TreeMap<R, R>(order)
    private var id: String? = null
    private var from = 0L
    private var to = -1L

    /** One page more: what is new, or the page [older] than all that is held. */
    suspend fun update(older: Boolean = false) = lock.withLock {
        if (older && (id == null || from <= 0)) return@withLock
        val before = _state.value
        if (older) show(before.copy(view = before.view.copy(loadingOlder = true)))
        val page = if (older) read(id, -1, from) else read(id, to, -1)
        when {
            // Nobody knows: what is there stays (D261).
            page == null || page.state == "unavailable" ->
                show(before.copy(view = before.view.copy(phase = FeedPhase.OFFLINE, loadingOlder = false)))
            page.state == "empty" || page.state == "unlinked" -> {
                rows.clear()
                id = null
                from = 0
                to = -1
                show(State(ConversationView(phase = FeedPhase.LIVE), needsLink = page.state == "unlinked"))
            }
            page.id != null -> {
                val same = page.id == id && !page.reset
                if (!same) {
                    rows.clear()
                    id = page.id
                    from = page.from
                    to = page.to
                } else if (older) {
                    from = if (page.from < from) page.from else 0 // a line wider than the page may leave no bytes to go on from
                } else {
                    to = page.to
                }
                // Most pages bring nothing. What is held is not worked through again for each of them.
                if (page.rows.isEmpty() && before.view.phase == FeedPhase.LIVE && !older && !page.reset) {
                    show(before.copy(needsLink = false, linked = page.linked, contextLeft = page.left ?: before.contextLeft))
                    return@withLock
                }
                page.rows.forEach { rows[it] = it }
                val now = draw(rows.values.toList())
                val left = page.left ?: now.contextLeft ?: before.contextLeft.takeIf { same } // an older page does not say it
                show(now.copy(view = now.view.copy(phase = FeedPhase.LIVE, hasOlder = from > 0), linked = page.linked, contextLeft = left))
            }
        }
    }

    /**
     * An equal view stays the object it was: for another one the screen draws its whole list again. Rows do come that show nothing,
     * Codex counts its tokens in some.
     */
    private fun show(next: State) {
        val shown = _state.value.view
        _state.value = if (next.view == shown) next.copy(view = shown) else next
    }

    /** Goes on until it is cancelled. Where the newest page has nothing to show, the one before it comes along. */
    suspend fun follow() {
        while (true) {
            update()
            val view = _state.value.view
            if (view.phase == FeedPhase.LIVE && view.hasOlder && view.items.isEmpty()) update(older = true)
            delay(EVERY_MS)
        }
    }

    companion object {
        private const val EVERY_MS = 1_500L

        fun codex(address: String, control: SessionControl) = PagedConversation<CodexTranscript.Row>(
            { known, start, end -> control.codexPage(address, known, start, end) }, compareBy { it.offset },
        ) { rows ->
            val latest = rows.asReversed()
            State(
                ConversationView(
                    items = fold(rows.map { it.record() }),
                    model = latest.firstNotNullOfOrNull { it.model }, effort = latest.firstNotNullOfOrNull { it.effort },
                ),
                contextLeft = latest.firstNotNullOfOrNull { row ->
                    val room = row.window?.takeIf { it > 0 } ?: return@firstNotNullOfOrNull null
                    row.tokens?.let { (100 - (it * 100.0 / room).toInt()).coerceIn(0, 100) }
                },
                usage = latest.firstOrNull { it.limits.isNotEmpty() }?.let { CodexTranscript.UsageReport(it.at, it.limits) },
            )
        }

        /** One line of its record can be several rows. How much room is left comes with the page ([TranscriptPage.left]). */
        fun agy(address: String, control: SessionControl) = PagedConversation<AgyTranscript.Row>(
            { known, start, end -> control.agyPage(address, known, start, end) }, compareBy({ it.offset }, { it.part }),
        ) { rows ->
            val latest = rows.asReversed()
            State(
                ConversationView(
                    items = fold(AgyTranscript.foldRecords(rows)),
                    model = latest.firstNotNullOfOrNull { it.model }, effort = latest.firstNotNullOfOrNull { it.effort },
                ),
            )
        }
    }
}
