package com.yorahm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** One tap copies [text] whole — a message (D108) or a code block in an answer (D140). */
@Composable
fun CopyButton(text: String, t: Tokens) {
    val clipboard = LocalClipboardManager.current
    var done by remember(text) { mutableStateOf(false) }
    LaunchedEffect(done) { if (done) { kotlinx.coroutines.delay(1500); done = false } }
    // An icon; a check for a moment after copying.
    Icon(
        if (done) SctIcons.Check else SctIcons.Copy, contentDescription = stringResource(if (done) R.string.copied else R.string.copy),
        modifier = Modifier.clickable { clipboard.setText(AnnotatedString(text)); done = true }.padding(4.dp).size(16.dp),
        tint = t.muted,
    )
}
