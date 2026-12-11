package com.yorahm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yorahm.core.layout.Bounds
import com.yorahm.core.layout.Landing
import com.yorahm.core.layout.Layout
import com.yorahm.core.layout.Layouts
import com.yorahm.core.layout.Place
import com.yorahm.core.layout.bounds
import com.yorahm.ui.Corner
import com.yorahm.ui.Gap
import com.yorahm.ui.SctType
import com.yorahm.ui.Tokens
import androidx.compose.ui.draw.shadow
import kotlinx.coroutines.delay
import androidx.compose.ui.res.stringResource

/**
 * The placement picker (D31·D34 → D138): a miniature of the tab groups in their real proportions, numbered in reading
 * order. Hover or the arrows show where it would really open — the empty pane alone when it fills one, the whole group
 * when it becomes a new tab (hcl, D45) — the hover after 0.15 s so a mouse passing over does not flicker it. Digits
 * pick, Enter picks the lit one ([hover], a group id), Esc closes; the sidebar keeps working underneath.
 */
@Composable
internal fun PlacePicker(
    layout: Layout, name: String, hover: Int?, t: Tokens,
    onHover: (group: Int) -> Unit, onPick: (group: Int) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier,
) {
    val choices = Layouts.choices(layout)
    val groups = layout.tree.bounds()
    val panes = Layouts.paneBounds(layout)
    Column(
        modifier.shadow(8.dp, Corner.floating).background(t.raised, Corner.floating).padding(Gap.l + Gap.xs),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.place_title, name), color = t.text, style = SctType.head)
        Box(Modifier.size(MINI_WIDTH, MINI_HEIGHT)) {
            choices.forEachIndexed { i, group ->
                key(group) {
                    val landing = Layouts.landing(layout, Place.In(group))
                    val lit = hover == group
                    val whole = lit && landing is Landing.NewTab
                    val source = remember { MutableInteractionSource() }
                    val hovered by source.collectIsHoveredAsState()
                    LaunchedEffect(hovered) {
                        if (hovered) { delay(HOVER_DELAY_MS); onHover(group) } // a mouse moving on takes it only when it rests
                    }
                    val area = groups.getValue(group)
                    Box(
                        Modifier.at(area).padding(2.dp).hoverable(source)
                            .background(if (whole) t.working.copy(alpha = 0.15f) else Color.Transparent, Corner.control)
                            .border(if (whole) 3.dp else 1.dp, if (lit) t.working else t.line, Corner.control)
                            .clickable { onPick(group) },
                    )
                    // The group's panes; lit alone when the session fills that empty one.
                    layout.group(group).current.shown.forEach { p ->
                        val fills = lit && landing is Landing.Fill && landing.pane == p.id
                        Box(
                            Modifier.at(panes.getValue(p.id)).padding(6.dp)
                                .background(if (fills) t.working.copy(alpha = 0.35f) else Color.Transparent, Corner.mark)
                                .border(1.dp, if (fills) t.working else t.line, Corner.mark),
                        )
                    }
                    Column(Modifier.at(area), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${i + 1}", color = if (lit) t.working else t.text, style = SctType.title)
                        Text(stringResource(if (landing is Landing.Fill) R.string.place_empty_pane else R.string.new_tab), color = t.muted, style = SctType.tiny)
                    }
                }
            }
        }
        Text(stringResource(R.string.place_hint, choices.size), color = t.muted, style = SctType.tiny)
        Text(stringResource(R.string.close), Modifier.align(Alignment.End).clickable(onClick = onCancel).padding(6.dp), color = t.muted, style = SctType.sub)
    }
}

private val MINI_WIDTH = 420.dp
private val MINI_HEIGHT = 260.dp
private const val HOVER_DELAY_MS = 150L

/** Placed at [r] (shares of the miniature). */
private fun Modifier.at(r: Bounds) =
    offset(MINI_WIDTH * r.left, MINI_HEIGHT * r.top).size(MINI_WIDTH * (r.right - r.left), MINI_HEIGHT * (r.bottom - r.top))
