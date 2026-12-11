package com.yorahm

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/** What is being dragged on the desk (D131): a session from the sidebar, or a tab by its id. */
internal sealed interface Dragged {
    data class Session(val address: String) : Dragged
    data class Tab(val id: Int) : Dragged
}

/**
 * A drag source (D131): with a mouse (DeX) it starts as soon as the pointer moves; with a finger only after a long
 * press, so lists still scroll. Positions are in root coordinates, like the groups' rectangles. Keyed on [what], so a
 * reused list row drags what it shows now; the handlers stay the first ones given, so they must work through state.
 */
internal fun Modifier.dragSource(what: Dragged, onStart: (Dragged, Offset) -> Unit, onMove: (Offset) -> Unit, onEnd: (dropped: Boolean) -> Unit): Modifier =
    composed {
        // One holder for the row's whole life: a plain local was a new one each composition, and the gesture read the
        // first, no longer updated.
        val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
        onGloballyPositioned { coords[0] = it }.pointerInput(what) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val started = if (down.type == PointerType.Mouse) {
                    awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                } else {
                    awaitLongPressOrCancellation(down.id)
                } ?: return@awaitEachGesture
                val root = coords[0] ?: return@awaitEachGesture
                onStart(what, root.localToRoot(started.position))
                // Ended either way: a list change that takes this row away mid-drag cancels the gesture, and the drag
                // must not stay behind as the one being dragged (2026-12-03: the wrong session came along).
                var dropped = false
                try {
                    dropped = drag(started.id) { change ->
                        change.consume()
                        onMove(root.localToRoot(change.position))
                    }
                } finally {
                    onEnd(dropped)
                }
            }
        }
    }

/** Tapping or clicking anywhere in a pane gives it the keyboard — without taking the touch from what is under it. */
internal fun Modifier.focusOnPress(key: Any, onPress: () -> Unit) = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.type == PointerEventType.Press) onPress()
        }
    }
}

/** A key as [com.yorahm.core.layout.Keymap] spells it: `Ctrl+Shift+T`, `Alt+1`, `ESCAPE` … */
internal fun chordOf(e: KeyEvent): String = listOfNotNull(
    "Ctrl".takeIf { e.isCtrlPressed },
    "Shift".takeIf { e.isShiftPressed },
    "Alt".takeIf { e.isAltPressed },
    android.view.KeyEvent.keyCodeToString(e.nativeKeyEvent.keyCode).removePrefix("KEYCODE_"),
).joinToString("+")
