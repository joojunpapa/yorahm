package com.yorahm.ui

import androidx.compose.ui.graphics.Color
import com.yorahm.core.state.DisplayState
import com.yorahm.R

/**
 * Colour tokens (D12: light · dark · cream). State colours follow hcl's board so the phone and the PC's board read the same
 * (D9); in dark they are the lighter tones of the same hues so they stay readable on a dark ground.
 * D151: no lines between things — a surface one step up ([raised]: my messages, the input box, chips, menus) and
 * two steps ([raisedHigh]: pressed, selected, buttons inside the input box) do the separating. The controls
 * themselves are black and white ([text] on [background]); colour is for states.
 */
data class Tokens(
    val background: Color,
    val raised: Color,
    val raisedHigh: Color,
    val text: Color,
    val muted: Color,
    val line: Color,
    val blocked: Color,
    val error: Color,
    val working: Color,
    val done: Color,
    val idle: Color,
)

val Light = Tokens(
    background = Color(0xFFFFFFFF),
    raised = Color(0xFFF3F3F5),
    raisedHigh = Color(0xFFE7E7EA),
    text = Color(0xFF1B1B1F),
    muted = Color(0xFF6B6B74),
    line = Color(0xFFE4E4E8),
    blocked = Color(0xFFD93025),
    error = Color(0xFFB3261E),
    working = Color(0xFF1A73E8),
    done = Color(0xFF188038),
    idle = Color(0xFF9AA0A6),
)

val Dark = Tokens(
    background = Color(0xFF131313),
    raised = Color(0xFF1F1F1F),
    raisedHigh = Color(0xFF2B2B2B),
    text = Color(0xFFECECEC),
    muted = Color(0xFF9B9B9B),
    line = Color(0xFF2C2C2C),
    blocked = Color(0xFFF28B82),
    error = Color(0xFFF2B8B5),
    working = Color(0xFF8AB4F8),
    done = Color(0xFF81C995),
    idle = Color(0xFF80868B),
)

/**
 * Warm paper — easier on the eyes for long reading than white (D12). Called beige until 2026-12-04, then cream,
 * the word people use for this colour. The app's signature colour and its default (D165).
 */
val Cream = Tokens(
    background = Color(0xFFF5EFE3),
    raised = Color(0xFFECE4D5),
    raisedHigh = Color(0xFFE2D8C6),
    text = Color(0xFF2B2620),
    muted = Color(0xFF7A6F60),
    line = Color(0xFFE6DCC9),
    blocked = Color(0xFFC5392C),
    error = Color(0xFFA4281F),
    working = Color(0xFF2F6DB5),
    done = Color(0xFF2E7D32),
    idle = Color(0xFF9E9585),
)

/** D12: the person's pick; SYSTEM follows the phone's dark mode (light or dark). The settings list them in this
 *  order — cream, the app's own colour (D165), ahead of light and dark. Saved by name, so the order can change. */
enum class ThemeChoice(@androidx.annotation.StringRes val label: Int) {
    SYSTEM(R.string.theme_system), CREAM(R.string.theme_cream), LIGHT(R.string.theme_light), DARK(R.string.theme_dark)
}

fun tokensFor(choice: ThemeChoice, systemDark: Boolean): Tokens = when (choice) {
    ThemeChoice.LIGHT -> Light
    ThemeChoice.DARK -> Dark
    ThemeChoice.CREAM -> Cream
    ThemeChoice.SYSTEM -> if (systemDark) Dark else Light
}

/** Material's own parts (buttons, chips, fields, dialogs) in the same colours as the app's tokens. */
fun schemeFor(t: Tokens): androidx.compose.material3.ColorScheme {
    val dark = t == Dark
    val base = if (dark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()
    // D151: Material's filled buttons are black and white like the send button; menus and dialogs sit one step up.
    return base.copy(
        primary = t.text, onPrimary = t.background,
        secondaryContainer = t.raisedHigh, onSecondaryContainer = t.text,
        background = t.background, onBackground = t.text,
        surface = t.background, onSurface = t.text,
        surfaceVariant = t.raised, onSurfaceVariant = t.muted,
        surfaceContainerLowest = t.background, surfaceContainerLow = t.raised, surfaceContainer = t.raised,
        surfaceContainerHigh = t.raised, surfaceContainerHighest = t.raisedHigh,
        outline = t.line, outlineVariant = t.line,
        error = t.error,
    )
}

fun Tokens.of(state: DisplayState): Color = when (state) {
    DisplayState.BLOCKED -> blocked
    DisplayState.ERROR -> error
    DisplayState.WORKING -> working
    DisplayState.DONE, DisplayState.BACKGROUND -> done // D139: the answer is in, like done
    DisplayState.IDLE, DisplayState.UNKNOWN, DisplayState.NO_AGENT -> idle
}
