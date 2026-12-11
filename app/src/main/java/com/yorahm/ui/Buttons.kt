package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** One line of a ⋯ menu; [startsGroup] draws a thin rule above it (the pane's items, then the session's). */
/** [hint]: the shortcut that does the same (D152), shown faintly at the item's end. */
data class MenuEntry(val label: String, val enabled: Boolean = true, val startsGroup: Boolean = false, val hint: String? = null, val onClick: () -> Unit)

/**
 * D151: an icon in a circle — the header's back and ⋯, the list's settings, the input box's +. [fill] null = no
 * circle drawn (it still presses round).
 */
@Composable
fun RoundIconButton(
    icon: ImageVector, label: String, t: Tokens, onClick: () -> Unit, modifier: Modifier = Modifier,
    size: Dp = 36.dp, fill: Color? = t.raised, tint: Color = t.text, enabled: Boolean = true,
) {
    Box(
        modifier.size(size).clip(Corner.pill).then(if (fill != null) Modifier.background(fill) else Modifier)
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (enabled) tint else t.muted, modifier = Modifier.size(size * 0.5f))
    }
}

/** D151: ⋯ and its menu — on a phone the conversation's own items (End), in a desk pane the pane's first. */
@Composable
fun MoreMenu(entries: List<MenuEntry>, t: Tokens, modifier: Modifier = Modifier) {
    if (entries.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        RoundIconButton(SctIcons.More, stringResource(R.string.more), t, onClick = { open = true }, fill = null, tint = t.muted)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = Corner.surface, containerColor = t.raised) {
            entries.forEach { e ->
                if (e.startsGroup) HorizontalDivider(color = t.line)
                DropdownMenuItem(
                    text = { Text(e.label, style = SctType.row) }, enabled = e.enabled, onClick = { open = false; e.onClick() },
                    trailingIcon = e.hint?.let { { Text(it, Modifier.padding(start = Gap.l), color = t.muted, style = SctType.meta) } },
                )
            }
        }
    }
}
