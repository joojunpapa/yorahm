package com.yorahm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.yorahm.R
import com.yorahm.watch.EndRule

/**
 * D98: end a session. Live: kill, with rm checked by default — kill alone leaves it listed as finished.
 * Already finished: rm only (hc refuses rm on a live one). What there is to say and to do, [EndRule] knows.
 */
@Composable
fun EndSessionDialog(
    window: EndRule.Window,
    busy: Boolean,
    error: String?,
    t: Tokens,
    onDismiss: () -> Unit,
    onConfirm: (entry: EndRule.Entry, alsoRemove: Boolean) -> Unit,
) {
    var remove by remember { mutableStateOf(true) }
    val entry = window.entry
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (entry == EndRule.Entry.REMOVE) R.string.remove_title else R.string.end_title, window.shown)) },
        text = {
            Column {
                when (entry) {
                    EndRule.Entry.END -> {
                        if (window.working) Text(stringResource(R.string.end_working_warning), color = t.blocked, style = SctType.sub)
                        window.background?.let { Text(if (it.isNotEmpty()) stringResource(R.string.end_background_named, it) else stringResource(R.string.end_background), color = t.blocked, style = SctType.sub) }
                        if (window.children.isNotEmpty()) Text(stringResource(R.string.end_children, window.children.joinToString(", ")), color = t.blocked, style = SctType.sub)
                        window.resume?.let { Text(stringResource(R.string.end_resume_note, it.agent, it.command), color = t.muted, style = SctType.meta) }
                        if (window.stays) Row(Modifier.clickable { remove = !remove }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(remove, { remove = it })
                            Text(stringResource(R.string.end_also_remove), style = SctType.row)
                        } else Text(stringResource(R.string.end_leaves_itself), color = t.muted, style = SctType.meta)
                        if (window.files) Text(stringResource(R.string.remove_files_note), color = t.muted, style = SctType.meta)
                    }
                    EndRule.Entry.REMOVE -> Text(stringResource(if (window.files) R.string.remove_note else R.string.remove_note_plain), color = t.muted, style = SctType.sub)
                    // It has ended, or can no longer be ended from here, since the window was opened.
                    EndRule.Entry.ONLY_THERE, EndRule.Entry.LEAVES_ITSELF -> Text(endEntry(entry) {}.label, color = t.muted, style = SctType.sub)
                }
                error?.let { Text(it, Modifier.padding(top = 6.dp), color = t.error, style = SctType.sub) }
            }
        },
        confirmButton = {
            if (entry.offered) TextButton(onClick = { onConfirm(entry, remove) }, enabled = !busy) {
                Text(stringResource(if (busy) R.string.working_ellipsis else if (entry == EndRule.Entry.END) R.string.end else R.string.remove), color = t.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** The 「End…」 of a session's menus. Where there is no way to it from here that stands in its place, for whoever looks for it. */
@Composable
fun endEntry(entry: EndRule.Entry, onEnd: () -> Unit): MenuEntry = when (entry) {
    EndRule.Entry.END, EndRule.Entry.REMOVE -> MenuEntry(stringResource(R.string.end_ellipsis), onClick = onEnd)
    EndRule.Entry.ONLY_THERE -> MenuEntry(stringResource(R.string.end_only_there), enabled = false) {}
    EndRule.Entry.LEAVES_ITSELF -> MenuEntry(stringResource(R.string.end_over), enabled = false) {}
}

/** D22: the session's subagents; tap one to read its conversation. */
@Composable
fun SubagentsDialog(list: List<com.yorahm.core.transcript.HelperLine.Subagent>, t: Tokens, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.subagents_title)) },
        text = {
            Column {
                list.asReversed().forEach { a ->
                    Column(Modifier.fillMaxWidth().clickable { onOpen(a.agentId) }.padding(vertical = 8.dp)) {
                        Text(a.description ?: a.agentId, color = t.text, style = SctType.row)
                        Text(listOfNotNull(a.agentType, stringResource(if (a.finished) R.string.subagent_done else R.string.subagent_running)).joinToString(" · "), color = if (a.finished) t.muted else t.working, style = SctType.meta)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
