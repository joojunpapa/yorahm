package com.yorahm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yorahm.R
import com.yorahm.core.hc.AgyPickers

/**
 * D240: pill picker for an open Antigravity CLI (agy) session's model and effort.
 * Shows a concise footer note warning that agy persists in-session changes to the host's
 * global settings.json, plus a shortcut to Terminal view.
 */
@Composable
fun AgyModelDialog(
    currentModel: String?,
    currentEffort: String?,
    menu: AgyPickers.ModelMenu?,
    busy: Boolean,
    error: String?,
    t: Tokens,
    onModel: (String) -> Unit,
    onEffort: (String) -> Unit,
    onTerminal: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.agy_model_global_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.model), color = t.muted, style = SctType.meta, fontWeight = FontWeight.SemiBold)
                if (menu == null) {
                    Text(stringResource(R.string.loading), color = t.muted, style = SctType.meta)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        menu.options.forEach { option ->
                            val selected = option.label == currentModel || (currentModel == null && option.current)
                            FilterChip(
                                selected = selected,
                                onClick = { if (!selected) onModel(option.label) },
                                enabled = !busy,
                                label = { Text(option.label) },
                            )
                        }
                    }
                    if (menu.efforts.isNotEmpty()) {
                        Text("effort", color = t.muted, style = SctType.meta, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            menu.efforts.forEachIndexed { idx, level ->
                                val selected = level == currentEffort || (currentEffort == null && idx == menu.effortCursor)
                                FilterChip(
                                    selected = selected,
                                    onClick = { if (!selected) onEffort(level) },
                                    enabled = !busy,
                                    label = { Text(level) },
                                )
                            }
                        }
                    }
                }
                error?.let { Text(it, color = t.error, style = SctType.sub) }
                Text(
                    stringResource(R.string.agy_model_global_note),
                    Modifier.padding(top = 4.dp),
                    color = t.muted,
                    style = SctType.tiny,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.close)) }
        },
        dismissButton = {
            TextButton(onClick = onTerminal, enabled = !busy) { Text(stringResource(R.string.codex_terminal_view)) }
        },
    )
}
