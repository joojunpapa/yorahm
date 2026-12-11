package com.yorahm.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yorahm.core.transcript.FileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** What the viewer has of the file: still coming (bytes so far of the whole), there, or not to be had. */
sealed interface ViewerState {
    data class Loading(val bytes: Long, val total: Long?) : ViewerState
    data class Ready(val file: File) : ViewerState
    data class Failed(val why: String) : ViewerState
}

/**
 * D147: a photo or a video from the conversation, full screen inside the app — as Telegram shows them. Photos zoom
 * with two fingers (and a double tap) and pan; videos play here with the platform's controls. Download copies the
 * cached file to the phone's Downloads; Open with hands it to another app.
 */
@Composable
fun MediaViewer(
    name: String, kind: FileKind, state: ViewerState, feedback: String?,
    onClose: () -> Unit, onSave: (File) -> Unit, onOpenWith: (File) -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler(onBack = onClose)
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (state) {
                is ViewerState.Loading -> Column(Modifier.align(Alignment.Center).width(240.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val total = state.total
                    if (total != null && total > 0) LinearProgressIndicator(progress = { (state.bytes.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        listOfNotNull(stringResource(R.string.media_downloading), mb(state.bytes) + (total?.let { " / " + mb(it) } ?: "")).joinToString(" · "),
                        Modifier.padding(top = 10.dp), color = Color.White, style = SctType.sub,
                    )
                }
                is ViewerState.Failed -> Text(state.why, Modifier.align(Alignment.Center).padding(24.dp), color = Color.White, style = SctType.row)
                is ViewerState.Ready -> if (kind == FileKind.VIDEO) VideoPane(state.file) else PhotoPane(state.file, name)
            }
            TopBar(name, (state as? ViewerState.Ready)?.file, feedback, onClose, onSave, onOpenWith)
        }
    }
}

@Composable
private fun TopBar(name: String, file: File?, feedback: String?, onClose: () -> Unit, onSave: (File) -> Unit, onOpenWith: (File) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color(0x99000000)).safeDrawingPadding().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            RoundIconButton(SctIcons.Back, stringResource(R.string.close), Dark, onClose, fill = null, tint = Color.White)
            Column(Modifier.weight(1f)) {
                Text(name, color = Color.White, style = SctType.row, maxLines = 1, overflow = TextOverflow.Ellipsis)
                file?.let { Text(mb(it.length()), color = Color(0xFFBBBBBB), style = SctType.meta) }
            }
            if (file != null) {
                Text(stringResource(R.string.download), Modifier.clickable { onSave(file) }.padding(6.dp), color = Color.White, style = SctType.row)
                Text(stringResource(R.string.media_open_with), Modifier.clickable { onOpenWith(file) }.padding(6.dp), color = Color.White, style = SctType.row)
            }
        }
        feedback?.let { Text(it, Modifier.padding(start = 48.dp, top = 2.dp), color = Color(0xFFDDDDDD), style = SctType.meta) }
    }
}

/** Decoded to about twice the screen, so a 50-megapixel photo does not take the app's memory; EXIF turns it upright. */
@Composable
private fun PhotoPane(file: File, name: String) {
    val config = LocalConfiguration.current
    val px = with(LocalDensity.current) { maxOf(config.screenWidthDp, config.screenHeightDp).dp.roundToPx() } * 2
    val bitmap by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val longer = maxOf(info.size.width, info.size.height)
                    if (longer > px) {
                        val f = px.toFloat() / longer
                        decoder.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1))
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
        }
    }
    var scale by remember(file) { mutableFloatStateOf(1f) }
    var offset by remember(file) { mutableStateOf(Offset.Zero) }
    val bmp = bitmap ?: return Box(Modifier.fillMaxSize()) {
        Text(stringResource(R.string.media_opening), Modifier.align(Alignment.Center), color = Color.White, style = SctType.sub)
    }
    Image(
        bmp.asImageBitmap(), name,
        Modifier.fillMaxSize()
            .pointerInput(file) {
                detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f })
            }
            .pointerInput(file) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        contentScale = ContentScale.Fit,
    )
}

/** The platform's player and its controls (play, pause, seek) — no library; the file is whole in the cache by now. */
@Composable
private fun VideoPane(file: File) {
    AndroidView(
        factory = { context ->
            VideoView(context).apply {
                val controls = MediaController(context)
                controls.setAnchorView(this)
                setMediaController(controls)
                setVideoPath(file.path)
                setOnPreparedListener { start(); controls.show(3_000) }
            }
        },
        modifier = Modifier.fillMaxSize().padding(top = 56.dp),
        onRelease = { it.stopPlayback() },
    )
}

private fun mb(bytes: Long): String = if (bytes >= 1024 * 1024) "%.1fMB".format(bytes / 1048576.0) else "${bytes / 1024}KB"
