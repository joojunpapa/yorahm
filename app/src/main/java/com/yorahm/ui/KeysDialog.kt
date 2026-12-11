package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yorahm.core.layout.KeyHelp
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** D152: every shortcut on one card, in two columns — from [KeyHelp]. Esc, Ctrl+/ again, or a press outside closes it. */
@Composable
fun KeysDialog(t: Tokens, onDismiss: () -> Unit) {
    val sections = remember { KeyHelp.sections() }
    val half = (sections.sumOf { it.rows.size + 1 } + 1) / 2
    // Split where the first column holds about half the lines, sections kept whole.
    val split = sections.runningFold(0) { n, s -> n + s.rows.size + 1 }.drop(1).indexOfFirst { it >= half } + 1
    val keys = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { keys.requestFocus() } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.width(720.dp).heightIn(max = 640.dp).background(t.raised, Corner.floating).padding(Gap.xl)
                .focusRequester(keys).focusable()
                .onPreviewKeyEvent { e ->
                    val close = e.type == KeyEventType.KeyDown && (e.key == Key.Escape || (e.isCtrlPressed && e.key == Key.Slash))
                    if (close) onDismiss()
                    close
                },
            verticalArrangement = Arrangement.spacedBy(Gap.l),
        ) {
            Text(stringResource(R.string.keys_title), color = t.text, style = SctType.title)
            Row(Modifier.verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Gap.xl)) {
                listOf(sections.take(split), sections.drop(split)).forEach { column ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Gap.l)) {
                        column.forEach { section ->
                            Column(verticalArrangement = Arrangement.spacedBy(Gap.xs)) {
                                Text(stringResource(shortcutGroup(section.group)), color = t.muted, style = SctType.meta)
                                section.rows.forEach { row ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(shortcutLabel(row.label)), Modifier.weight(1f), color = t.text, style = SctType.sub)
                                        Text(
                                            row.keys, Modifier.background(t.raisedHigh, Corner.mark).padding(horizontal = 6.dp, vertical = 2.dp),
                                            color = t.text, style = SctType.codeSmall,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
