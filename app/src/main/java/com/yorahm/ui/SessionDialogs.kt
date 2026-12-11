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

/**
 * D98: end a session. Live: kill, with rm checked by default — kill alone leaves it listed as finished.
 * Already finished: rm only (hc refuses rm on a live one).
 */
@Composable
fun EndSessionDialog(
    address: String,
    alive: Boolean,
    working: Boolean,
    /** hc's msg while the answer is done but background work still runs (D139); ending kills that work too. */
    background: String?,
    children: List<String>,
    busy: Boolean,
    error: String?,
    t: Tokens,
    onDismiss: () -> Unit,
    onConfirm: (alsoRemove: Boolean) -> Unit,
) {
    var remove by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (alive) R.string.end_title else R.string.remove_title, address)) },
        text = {
            Column {
                if (alive) {
                    if (working) Text(stringResource(R.string.end_working_warning), color = t.blocked, style = SctType.sub)
                    background?.let { Text(if (it.isNotEmpty()) stringResource(R.string.end_background_named, it) else stringResource(R.string.end_background), color = t.blocked, style = SctType.sub) }
                    if (children.isNotEmpty()) Text(stringResource(R.string.end_children, children.joinToString(", ")), color = t.blocked, style = SctType.sub)
                    Text(stringResource(R.string.end_claude_note), color = t.muted, style = SctType.meta)
                    Row(Modifier.clickable { remove = !remove }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(remove, { remove = it })
                        Text(stringResource(R.string.end_also_remove), style = SctType.row)
                    }
                    Text(stringResource(R.string.remove_files_note), color = t.muted, style = SctType.meta)
                } else {
                    Text(stringResource(R.string.remove_note), color = t.muted, style = SctType.sub)
                }
                error?.let { Text(it, Modifier.padding(top = 6.dp), color = t.error, style = SctType.sub) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(if (alive) remove else true) }, enabled = !busy) {
                Text(stringResource(if (busy) R.string.working_ellipsis else if (alive) R.string.end else R.string.remove), color = t.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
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
