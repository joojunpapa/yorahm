package com.yorahm.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yorahm.R
import com.yorahm.core.hc.CodexPicker

@Composable
internal fun CodexPickerDialog(
    picker: CodexPicker,
    busy: Boolean,
    /** The list is from before the last key: nothing is picked from it until it has been read again. */
    stale: Boolean,
    feedback: String?,
    t: Tokens,
    onPick: (CodexPicker.Option) -> Unit,
    /** The next row under (true) or over the ones Codex shows at once. */
    onMore: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(if (picker.reasoning) R.string.codex_reasoning else R.string.model)) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                if (!picker.reasoning) {
                    Text(
                        stringResource(R.string.codex_model_reasoning_hint),
                        Modifier.padding(bottom = Gap.s),
                        color = t.muted,
                        style = SctType.meta,
                    )
                }
                if (picker.above) More(R.string.codex_more_above, busy || stale) { onMore(false) }
                picker.options.forEach { option ->
                    FilterChip(
                        selected = option.selected, onClick = { onPick(option) }, enabled = !busy && !stale,
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Column {
                                Text(option.label, style = SctType.row)
                                option.detail?.let { Text(it, style = SctType.meta, color = t.muted) }
                            }
                        },
                    )
                }
                if (picker.below) More(R.string.codex_more_below, busy || stale) { onMore(true) }
                feedback?.let { Text(it, color = t.error, style = SctType.meta) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun More(label: Int, waits: Boolean, onClick: () -> Unit) =
    TextButton(enabled = !waits, onClick = onClick) { Text(stringResource(label), style = SctType.sub) }
