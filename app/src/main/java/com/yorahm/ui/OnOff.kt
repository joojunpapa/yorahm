package com.yorahm.ui

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable

/**
 * The switch of all screens. Material draws one that is off in the colour of our hairlines, which on cream and on light nobody took for a switch
 * (2026-12-26). Off it is an outline in the colour of small text; one that cannot be used now is paler, on or off.
 */
@Composable
fun OnOff(on: Boolean, t: Tokens, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val pale = t.idle.copy(alpha = 0.6f)
    Switch(
        on, onChange, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = t.background, checkedTrackColor = t.text, checkedBorderColor = t.text,
            uncheckedThumbColor = t.muted, uncheckedTrackColor = t.background, uncheckedBorderColor = t.muted,
            disabledCheckedThumbColor = t.background, disabledCheckedTrackColor = pale, disabledCheckedBorderColor = pale,
            disabledUncheckedThumbColor = pale, disabledUncheckedTrackColor = t.background, disabledUncheckedBorderColor = pale,
        ),
    )
}
