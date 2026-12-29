package com.yorahm.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * A page that stays where it was read when the phone is turned. A scroll in pixels alone does not: the page is made anew with rows of another width, and what
 * it asks the machine for is missing at first, so it is short for a moment and the place is lost (2026-12-26). The headings on it are the marks to go by.
 */
class KeptScroll internal constructor(val state: ScrollState, private val kept: Kept) {
    internal class Kept(var mark: String? = null, var below: Int = 0)

    private val marks = mutableStateMapOf<String, Int>()

    /** For a heading that stands directly in the page. */
    fun mark(name: String): Modifier = Modifier.onPlaced { marks[name] = it.positionInParent().y.roundToInt() }

    internal suspend fun keep(taken: () -> Boolean) {
        val (mark, below) = kept.mark to kept.below
        // Until all is there again, or somebody scrolls.
        if (mark != null) withTimeoutOrNull(COMES_WITHIN_MS) {
            snapshotFlow { Triple(marks[mark], state.maxValue, taken()) }.first { (at, _, mine) ->
                if (!mine && at != null) state.scrollTo(at + below)
                mine
            }
        }
        snapshotFlow { state.value to marks.toMap() }.collect { (now, all) ->
            val over = all.entries.filter { it.value <= now }.maxByOrNull { it.value }
            kept.mark = over?.key
            kept.below = now - (over?.value ?: 0)
        }
    }

    private companion object {
        const val COMES_WITHIN_MS = 4_000L
    }
}

@Composable
fun rememberKeptScroll(): KeptScroll {
    val kept = rememberSaveable(saver = listSaver<KeptScroll.Kept, Any?>({ listOf(it.mark, it.below) }, { KeptScroll.Kept(it[0] as String?, it[1] as Int) })) { KeptScroll.Kept() }
    val state = rememberScrollState()
    val scroll = remember { KeptScroll(state, kept) }
    val dragged by state.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(scroll) { scroll.keep { dragged } }
    return scroll
}
