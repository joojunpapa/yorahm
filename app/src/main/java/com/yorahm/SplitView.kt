package com.yorahm

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.yorahm.core.layout.Direction
import com.yorahm.core.layout.MAX_RATIO
import com.yorahm.core.layout.MIN_RATIO
import com.yorahm.core.layout.Node
import com.yorahm.ui.Tokens

/**
 * One of the desk's split trees drawn (D138 — the tab groups, and the panes inside a tab): the two children of each
 * split side by side or stacked by their ratio, with a thin divider between that a mouse or finger drags to resize.
 * While dragging, the ratio lives here; [onRatio] gets it once, on release, so the save is not rewritten every move.
 */
@Composable
fun SplitView(
    node: Node, t: Tokens, onRatio: (path: List<Int>, ratio: Float) -> Unit, modifier: Modifier = Modifier,
    path: List<Int> = emptyList(), leaf: @Composable (Int) -> Unit,
) {
    when (node) {
        is Node.Leaf -> Box(modifier) { key(node.id) { leaf(node.id) } }
        is Node.Split -> {
            val across = node.direction == Direction.HORIZONTAL
            val grip = with(LocalDensity.current) { GRIP.roundToPx() }
            var room by remember { mutableIntStateOf(0) } // the pixels the two children share
            var live by remember { mutableStateOf<Float?>(null) }
            val saved by rememberUpdatedState(node.ratio)
            val commit by rememberUpdatedState(onRatio)
            val ratio = live ?: node.ratio
            val divider = @Composable {
                Divider(
                    across, t,
                    onDrag = { d -> if (room > 0) live = ((live ?: saved) + d / room).coerceIn(MIN_RATIO, MAX_RATIO) },
                    onEnd = { live?.let { commit(path, it) }; live = null },
                    onReset = { live = null; commit(path, 0.5f) },
                )
            }
            if (across) {
                Row(modifier.onSizeChanged { room = it.width - grip }) {
                    SplitView(node.first, t, onRatio, Modifier.weight(ratio).fillMaxHeight(), path + 0, leaf)
                    divider()
                    SplitView(node.second, t, onRatio, Modifier.weight(1 - ratio).fillMaxHeight(), path + 1, leaf)
                }
            } else {
                Column(modifier.onSizeChanged { room = it.height - grip }) {
                    SplitView(node.first, t, onRatio, Modifier.weight(ratio).fillMaxWidth(), path + 0, leaf)
                    divider()
                    SplitView(node.second, t, onRatio, Modifier.weight(1 - ratio).fillMaxWidth(), path + 1, leaf)
                }
            }
        }
    }
}

private val GRIP = 6.dp

/**
 * The gap between two panes, raised like the sidebar (D151: a gutter in place of a line), and the grip to drag; the
 * mouse pointer turns into a resize arrow over it (DeX). Pressed twice, it goes back to half and half (D155).
 */
@Composable
private fun Divider(across: Boolean, t: Tokens, onDrag: (Float) -> Unit, onEnd: () -> Unit, onReset: () -> Unit) {
    val arrow = if (across) android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW else android.view.PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW
    Box(
        (if (across) Modifier.width(GRIP).fillMaxHeight() else Modifier.height(GRIP).fillMaxWidth())
            .pointerHoverIcon(PointerIcon(arrow))
            .pointerInput(across) {
                detectDragGestures(onDragEnd = onEnd, onDragCancel = onEnd) { change, amount ->
                    change.consume()
                    onDrag(if (across) amount.x else amount.y)
                }
            }
            // D155: a double click or tap puts this divider back in the middle.
            .pointerInput(across) { detectTapGestures(onDoubleTap = { onReset() }) }
            .background(t.raised),
    )
}
