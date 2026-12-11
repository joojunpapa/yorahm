package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yorahm.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * D217: the app's own licence and the libraries it ships, with their licence texts (res/raw/open_source.txt, written
 * by tools/oss_notices.py). The build drops the libraries' own licence files from the APK, so this is where they are.
 * Paragraphs in a lazy list: the text is about 50 kB.
 */
@Composable
fun OpenSourceDialog(t: Tokens, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val paragraphs by produceState<List<String>>(emptyList()) {
        value = withContext(Dispatchers.IO) {
            context.resources.openRawResource(R.raw.open_source).bufferedReader().use { it.readText() }.split("\n\n").map(::reflow)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(t.background).safeDrawingPadding().padding(Gap.l)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.open_source_title), Modifier.weight(1f), color = t.text, style = SctType.title)
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Gap.m)) {
                items(paragraphs) { Text(it, color = t.text, style = SctType.codeDense) }
            }
        }
    }
}

private val LIBRARY = Regex("""^\s+\S+:\S+:\S+$""")
private val INDENT = Regex("""(?m)^ +""")

/**
 * The licence texts are wrapped at about 75 columns and a phone shows about 50, so each line would wrap again
 * (2026-12-05, emulator). A line that long was wrapped by hand: it joins the next. Library lines and short lines keep
 * their breaks. Leading spaces become no-break spaces, or a long name drops below its own indent as a blank line.
 */
private fun reflow(paragraph: String): String {
    val lines = paragraph.split("\n")
    val out = StringBuilder()
    lines.forEachIndexed { i, line ->
        out.append(if (i > 0 && out.isNotEmpty() && out.last() == ' ') line.trimStart() else line)
        if (i < lines.lastIndex) out.append(if (line.length >= 60 && !LIBRARY.matches(line)) ' ' else '\n')
    }
    return INDENT.replace(out.toString()) { "\u00A0".repeat(it.value.length) }
}

