package com.yorahm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yorahm.core.hc.Pickers
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.yorahm.R

/**
 * D103: model and effort for this session only, as pills (buttons, not a menu). The model list is what the
 * session's own /model picker offers (account-dependent), read when this opens; [models] null = still reading.
 */
@Composable
fun ModelEffortDialog(
    model: String?,
    effort: String?,
    models: List<Pickers.ModelOption>?,
    busy: Boolean,
    error: String?,
    t: Tokens,
    onModel: (Pickers.ModelOption) -> Unit,
    onEffort: (String) -> Unit,
    /** Whether Claude Code spreads each task of this session over many agents, at any effort. Null: not known, so there is nothing to switch. */
    ultracode: Boolean?,
    onUltracode: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    /** Claude Code's 「Switch model?」 warning waiting for an answer (its words), and the answer. */
    confirm: String? = null,
    onConfirm: (Boolean) -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.model_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.model_note), color = t.muted, style = SctType.meta)
                Text("effort", color = t.muted, style = SctType.meta)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Both pickers live on the session's one screen: nothing else may press keys there while the
                    // model list is being read (an effort change racing it could land its keys in the model picker).
                    Pickers.EFFORTS.forEach { e -> FilterChip(e == effort, { if (!busy && models != null && e != effort) onEffort(e) }, { Text(e) }, enabled = models != null) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ultracode", style = SctType.row)
                        Text(stringResource(R.string.ultracode_note), color = t.muted, style = SctType.meta)
                    }
                    OnOff(ultracode == true, t, enabled = !busy && ultracode != null, onChange = onUltracode)
                }
                Text(stringResource(R.string.model), color = t.muted, style = SctType.meta)
                if (models == null) Text(stringResource(R.string.loading), color = t.muted, style = SctType.sub)
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    models.forEach { m -> FilterChip(m.shownAs == model, { if (!busy && m.shownAs != model) onModel(m) }, { Text(m.label) }) }
                }
                if (confirm != null) {
                    Text(stringResource(R.string.model_switch_warning), color = t.blocked, style = SctType.row)
                    Text(confirm, color = t.muted, style = SctType.tiny)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.Button(onClick = { onConfirm(true) }, enabled = !busy) { Text(stringResource(R.string.model_switch)) }
                        androidx.compose.material3.OutlinedButton(onClick = { onConfirm(false) }, enabled = !busy) { Text(stringResource(R.string.keep)) }
                    }
                }
                if (busy) Text(stringResource(R.string.switching), color = t.working, style = SctType.sub)
                error?.let { Text(it, color = t.error, style = SctType.sub) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
