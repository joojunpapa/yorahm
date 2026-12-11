package com.yorahm.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Content wider than its place — a Markdown table, a code block — scrolled sideways by finger, by a sideways wheel,
 * by Shift + wheel, or by the bar under it when it overflows. With a mouse, dragging the content itself selects text
 * (the answer is selectable), so the bar and Shift + wheel are the mouse's way (2026-12-04, DeX).
 */
@Composable
fun SideScroll(t: Tokens, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberScrollState()
    var viewport by remember { mutableIntStateOf(0) }
    val step = android.view.ViewConfiguration.get(LocalContext.current).scaledHorizontalScrollFactor
    Column(modifier) {
        Box(Modifier.fillMaxWidth().onSizeChanged { viewport = it.width }.shiftWheel(state, step).horizontalScroll(state)) { content() }
        if (viewport > 0 && state.maxValue in 1 until Int.MAX_VALUE) ScrollBar(state, viewport, t)
    }
}

/** Shift + a vertical wheel scrolls sideways (wheel down = right, as in desktop browsers); taken before the list scrolls. */
private fun Modifier.shiftWheel(state: ScrollState, step: Float) = pointerInput(state) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.type != PointerEventType.Scroll || !e.keyboardModifiers.isShiftPressed) continue
            val d = e.changes.first().scrollDelta
            state.dispatchRawDelta((if (d.x != 0f) d.x else d.y) * step)
            e.changes.forEach { it.consume() }
        }
    }
}

/** Where the view is along the content; dragging it moves the content by the same share. */
@Composable
private fun ScrollBar(state: ScrollState, viewport: Int, t: Tokens) {
    val content = viewport + state.maxValue
    val ratio by rememberUpdatedState(content.toFloat() / viewport)
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(16.dp)
            .pointerInput(state) { detectHorizontalDragGestures { change, dx -> change.consume(); state.dispatchRawDelta(dx * ratio) } }
            .padding(vertical = 5.dp),
    ) {
        Box(Modifier.fillMaxSize().background(t.muted.copy(alpha = 0.15f), Corner.pill))
        Box(
            Modifier.offset(x = maxWidth * (state.value.toFloat() / content)).width(maxWidth * (viewport.toFloat() / content)).fillMaxHeight()
                .background(t.muted.copy(alpha = 0.6f), Corner.pill),
        )
    }
}
