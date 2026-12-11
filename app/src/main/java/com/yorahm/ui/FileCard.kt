package com.yorahm.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.yorahm.core.transcript.FileKind
import com.yorahm.core.transcript.Previews
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** D14·D112: what the conversation can do with a file it names. */
interface FileHooks {
    /** D147: a photo or video full screen in the app; another file in the app that shows it — fetched into the cache once. */
    fun open(path: String)

    /** A copy in the phone's Downloads (from the cache when it is there). */
    fun save(path: String)

    /** A small picture of it, made on the phone (D113); null when there is none to make. */
    suspend fun thumbnail(path: String): ImageBitmap?

    object None : FileHooks {
        override fun open(path: String) = Unit
        override fun save(path: String) = Unit
        override suspend fun thumbnail(path: String): ImageBitmap? = null
    }
}

/**
 * A file in the conversation (D112, like a messenger): a photo shows itself, a video its frame with ▶; a tap opens it,
 * Download keeps a copy. The picture is made only while the card is on screen (the list composes what it shows).
 */
@Composable
fun FileCard(path: String, files: FileHooks, t: Tokens, modifier: Modifier = Modifier) {
    val kind = Previews.kindOf(path)
    val name = path.substringAfterLast('/')
    Column(modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (kind != FileKind.OTHER) {
            val picture by produceState<ImageBitmap?>(null, path) { value = files.thumbnail(path) }
            picture?.let { bmp ->
                Box(Modifier.clip(Corner.control).clickable { files.open(path) }, contentAlignment = Alignment.Center) {
                    Image(bmp, name, Modifier.widthIn(max = 260.dp).heightIn(max = 220.dp), contentScale = ContentScale.Fit)
                    if (kind == FileKind.VIDEO) {
                        Text("▶", Modifier.background(Color(0x99000000), Corner.pill).padding(horizontal = 14.dp, vertical = 6.dp), color = Color.White, style = SctType.title)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val icon = when (kind) { FileKind.IMAGE -> "🖼"; FileKind.VIDEO -> "🎞"; FileKind.OTHER -> "📄" }
            Text("$icon $name", Modifier.clickable { files.open(path) }, color = t.working, style = SctType.sub)
            Text(stringResource(R.string.download), Modifier.clickable { files.save(path) }, color = t.muted, style = SctType.meta)
        }
    }
}
