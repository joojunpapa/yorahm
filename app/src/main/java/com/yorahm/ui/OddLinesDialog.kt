package com.yorahm.ui

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.TranscriptShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.yorahm.R
import androidx.compose.ui.platform.LocalContext
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * D157 B: which lines of this conversation the app could not wholly read, and their shapes to copy — the words left
 * out (core TranscriptShape) — for the person to hand over themselves, e.g. in an issue. Nothing leaves the phone from
 * here (D37). Each kind shows the shape that Copy shape takes, so what is copied can be read first.
 */
@Composable
fun OddLinesDialog(count: Int, load: suspend () -> List<Pair<String, HelperLine>>, t: Tokens, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val words = OddWords(context.resources)
    // D157: the report goes into an issue, so it is in English whatever the app's language (2026-12-05).
    val reportWords = OddWords(context.createConfigurationContext(Configuration(LocalConfiguration.current).apply { setLocale(Locale.ENGLISH) }).resources)
    val odd by produceState<List<Pair<String, HelperLine>>?>(null, load) { value = load() }
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.odd_title, count, count)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gap.m)) {
                val lines = odd
                if (lines == null) {
                    Text(stringResource(R.string.loading), color = t.muted, style = SctType.sub)
                    return@Column
                }
                Text(
                    stringResource(R.string.odd_intro),
                    color = t.text, style = SctType.sub,
                )
                lines.mapNotNull { TranscriptShape.version(it.first) }.distinct().sorted().takeIf { it.isNotEmpty() }?.let {
                    Text("Claude Code ${it.joinToString(", ")}", color = t.muted, style = SctType.meta)
                }
                TranscriptShape.groups(lines).forEach { g ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(pluralStringResource(R.plurals.odd_group, g.count, words.why(g.why), g.count), color = t.text, style = SctType.row)
                        Text(g.signature, color = t.muted, style = SctType.meta)
                        g.shape?.let {
                            Text(
                                it, Modifier.fillMaxWidth().padding(top = Gap.xs).background(t.raised, Corner.control).padding(Gap.s),
                                color = t.muted, style = SctType.codeDense, maxLines = 6, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                (count - lines.size).takeIf { it > 0 }?.let { Text(pluralStringResource(R.plurals.odd_not_json, it, it), color = t.muted, style = SctType.meta) }
                Text(
                    stringResource(R.string.odd_copy_note),
                    color = t.muted, style = SctType.meta,
                )
            }
        },
        confirmButton = {
            val lines = odd
            TextButton(enabled = !lines.isNullOrEmpty(), onClick = {
                clipboard.setText(AnnotatedString(TranscriptShape.report(lines.orEmpty(), reportWords)))
                copied = true
            }) { Text(stringResource(if (copied) R.string.copied else R.string.odd_copy_shape)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** D157 · D161: the reasons and the report from one language's strings. */
private class OddWords(private val res: Resources) : TranscriptShape.ReportWords {
    override fun why(why: TranscriptShape.OddWhy): String = when (why) {
        TranscriptShape.OddWhy.Unreadable -> res.getString(R.string.odd_why_unreadable)
        TranscriptShape.OddWhy.Salvaged -> res.getString(R.string.odd_why_salvaged)
        is TranscriptShape.OddWhy.Skipped -> res.getQuantityString(R.plurals.odd_why_skipped, why.fields, why.fields)
    }

    override fun header(lines: Int) = res.getQuantityString(R.plurals.odd_report_header, lines, lines)
    override val textLeftOut: String get() = res.getString(R.string.odd_report_text_left_out)
    override fun lines(n: Int) = res.getQuantityString(R.plurals.odd_lines, n, n)
    override val notJson: String get() = res.getString(R.string.odd_report_not_json)
}
