package com.yorahm.core.state

data class Alert(val address: String, val state: DisplayState, val turn: Int?)

private val ALERTING = setOf(DisplayState.BLOCKED, DisplayState.DONE, DisplayState.BACKGROUND)

/**
 * Sessions that newly need the user (D16): entered BLOCKED, DONE or BACKGROUND between two merged views. Working on
 * merged views is what keeps one blocked session from ringing once per stream that relays it.
 *
 * BACKGROUND rings like DONE (D139): the answer is there to read now, whatever its background work still takes. hc
 * sends no `turn` event for it (measured 2026-12-03) — the counter moves only at the done after Claude woke up, and
 * that done is another answer, ringing by the same rules.
 *
 * hc's turn counter goes up every time the agent stops for the user — on blocked as well as on done (D61, observed
 * 2026-11-28: blocked → turn 1, then done → turn 2). The `status` event comes first and the `turn` event right after
 * (seq 9252 → 9253, 9258 → 9259), so live, the bump is the same stop and must not ring again.
 * [acrossDrop] = [after] is the snapshot taken on reconnect and [before] the view from before the drop (D54). There a
 * counter that moved while the state looks the same means at least one stop happened unseen, so it alerts.
 *
 * A session with no earlier view never alerts: on first connect every finished session is DONE, and ringing for all
 * of them says nothing new. The list on screen already shows them.
 */
fun alertsBetween(before: Map<String, Session>, after: Map<String, Session>, acrossDrop: Boolean = false): List<Alert> =
    after.values.filter { now ->
        val prev = before[now.address]
        now.state in ALERTING && prev != null &&
            (prev.state != now.state || (acrossDrop && turnAdvanced(prev.turn, now.turn)))
    }.map { Alert(it.address, it.state, it.turn) }

private fun turnAdvanced(before: Int?, after: Int?) = before != null && after != null && after > before
