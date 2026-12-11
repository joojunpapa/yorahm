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

internal data class CodexPicker(val heading: String, val reasoning: Boolean, val options: List<Option>) {
    data class Option(val raw: String, val label: String, val detail: String?, val selected: Boolean)

    companion object {
        private val row = Regex("""(›)?\s*\d+\.\s+(.*)""")
        private val columns = Regex("""\s{2,}""")

        fun from(screen: String?): CodexPicker? {
            val lines = screen?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)?.toList() ?: return null
            val heading = lines.lastOrNull { it == "Select Model and Effort" || it.startsWith("Select Reasoning Level") } ?: return null
            val reasoning = heading.startsWith("Select Reasoning Level")
            val footer = lines.last()
            if (reasoning && "OK · session" !in footer || !reasoning && "enter select" !in footer) return null
            val options = lines.drop(lines.indexOf(heading) + 1).mapNotNull { line ->
                val match = row.matchEntire(line) ?: return@mapNotNull null
                val raw = match.groupValues[2]
                val parts = raw.split(columns, limit = 2)
                Option(raw, parts.first(), parts.getOrNull(1), match.groupValues[1].isNotEmpty())
            }
            return options.takeIf { list -> list.any(Option::selected) }?.let { CodexPicker(heading, reasoning, it) }
        }
    }
}

@Composable
internal fun CodexPickerDialog(
    picker: CodexPicker,
    busy: Boolean,
    feedback: String?,
    t: Tokens,
    onPick: (CodexPicker.Option) -> Unit,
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
                picker.options.forEach { option ->
                    FilterChip(
                        selected = option.selected, onClick = { onPick(option) }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Column {
                                Text(option.label, style = SctType.row)
                                option.detail?.let { Text(it, style = SctType.meta, color = t.muted) }
                            }
                        },
                    )
                }
                feedback?.let { Text(it, color = t.error, style = SctType.meta) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
