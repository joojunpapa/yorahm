package com.yorahm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.fold
import com.yorahm.watch.ConversationView
import com.yorahm.watch.FeedPhase
import com.yorahm.watch.SessionControl
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CodexConversation(private val address: String, private val control: SessionControl) {
    private val lock = Mutex()
    private val rows = sortedMapOf<Long, CodexTranscript.Row>()
    private var id: String? = null
    private var from = 0L
    private var to = -1L
    var view by mutableStateOf(ConversationView())
        private set
    var linked by mutableStateOf(false)
        private set
    var needsLink by mutableStateOf(false)
        private set
    var usage by mutableStateOf<CodexTranscript.UsageReport?>(null)
        private set
    var contextLeft by mutableStateOf<Int?>(null)
        private set

    suspend fun update(older: Boolean = false) = lock.withLock {
        if (older && (id == null || from <= 0)) return@withLock
        if (older) view = view.copy(loadingOlder = true)
        val page = if (older) control.codexPage(address, id, -1, from) else control.codexPage(address, id, to)
        when {
            page == null || page.state == "unavailable" -> view = view.copy(phase = FeedPhase.OFFLINE, loadingOlder = false)
            page.state == "empty" || page.state == "unlinked" -> {
                rows.clear()
                id = null
                from = 0
                to = -1
                usage = null
                contextLeft = null
                linked = false
                needsLink = page.state == "unlinked"
                view = ConversationView(phase = FeedPhase.LIVE)
            }
            page.id != null -> {
                linked = page.linked
                needsLink = false
                if (page.id != id || page.reset) {
                    rows.clear()
                    id = page.id
                    from = page.from
                    to = page.to
                } else if (older) {
                    // A line wider than the page may leave no bytes to prepend.
                    from = if (page.from < from) page.from else 0
                } else {
                    to = page.to
                }
                if (page.rows.isEmpty() && view.phase == FeedPhase.LIVE && !older && !page.reset) return@withLock
                page.rows.forEach { rows[it.offset] = it }
                val latest = rows.values.reversed()
                val stats = latest.firstOrNull { it.tokens != null && (it.window ?: 0) > 0 }
                contextLeft = stats?.let { (100 - (it.tokens!! * 100.0 / it.window!!).toInt()).coerceIn(0, 100) }
                usage = latest.firstOrNull { it.limits.isNotEmpty() }?.let {
                    CodexTranscript.UsageReport(it.at, it.limits)
                }
                view = ConversationView(
                    items = fold(rows.values.map(CodexTranscript.Row::record)),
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
internal fun rememberCodexConversation(address: String, control: SessionControl, started: Boolean, enabled: Boolean): CodexConversation {
    val conversation = remember(address, control) { CodexConversation(address, control) }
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
