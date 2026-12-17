package com.yorahm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.fold
import com.yorahm.watch.ConversationView
import com.yorahm.watch.FeedPhase
import com.yorahm.watch.SessionControl
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Live transcript feed for an Antigravity CLI (agy) session (D236). */
internal class AgyConversation(private val address: String, private val control: SessionControl) {
    private val lock = Mutex()
    private val rows = sortedMapOf<RowKey, AgyTranscript.Row>(compareBy<RowKey> { it.offset }.thenBy { it.part })
    private var id: String? = null
    private var from = 0L
    private var to = -1L
    var view by mutableStateOf(ConversationView())
        private set

    private data class RowKey(val offset: Long, val part: Int)

    suspend fun update(older: Boolean = false) = lock.withLock {
        if (older && (id == null || from <= 0)) return@withLock
        if (older) view = view.copy(loadingOlder = true)
        val page = if (older) control.agyPage(address, id, -1, from) else control.agyPage(address, id, to)
        when {
            page == null || page.state == "unavailable" -> view = view.copy(phase = FeedPhase.OFFLINE, loadingOlder = false)
            page.state == "empty" -> {
                rows.clear()
                id = null
                from = 0
                to = -1
                view = ConversationView(phase = FeedPhase.LIVE)
            }
            page.id != null -> {
                if (page.id != id || page.reset) {
                    rows.clear()
                    id = page.id
                    from = page.from
                    to = page.to
                } else if (older) {
                    from = if (page.from < from) page.from else 0
                } else {
                    to = page.to
                }
                if (page.rows.isEmpty() && view.phase == FeedPhase.LIVE && !older && !page.reset) return@withLock
                page.rows.forEach { rows[RowKey(it.offset, it.part)] = it }
                val latest = rows.values.reversed()
                view = ConversationView(
                    items = fold(AgyTranscript.foldRecords(rows.values)),
                    phase = FeedPhase.LIVE,
                    hasOlder = from > 0,
                    model = latest.firstNotNullOfOrNull { it.model },
                    effort = latest.firstNotNullOfOrNull { it.effort },
                )
            }
        }
    }
}

@Composable
internal fun rememberAgyConversation(address: String, control: SessionControl, started: Boolean, enabled: Boolean): AgyConversation {
    val conversation = remember(address, control) { AgyConversation(address, control) }
    LaunchedEffect(conversation, started, enabled) {
        if (!started || !enabled) return@LaunchedEffect
        while (isActive) {
            conversation.update()
            if (conversation.view.phase == FeedPhase.LIVE && conversation.view.hasOlder && conversation.view.items.isEmpty()) {
                conversation.update(older = true)
            }
            delay(1_500)
        }
    }
    return conversation
}
