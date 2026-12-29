package com.yorahm.core.state

data class Alert(val address: String, val state: DisplayState, val turn: Long?)

private val ALERTING = setOf(DisplayState.BLOCKED, DisplayState.DONE, DisplayState.BACKGROUND)

/**
 * Sessions that newly need the user (D16): entered BLOCKED, DONE or BACKGROUND between two merged views. Working on
 * merged views is what keeps one blocked session from ringing once per stream that relays it.
 *
 * BACKGROUND rings like DONE (D139): the answer is there to read now, whatever its background work still takes. hc
 * sends no `turn` event for it (measured 2026-12-03) — the counter moves only at the done after Claude woke up, and
 * that done is another answer, ringing by the same rules. A done straight after BACKGROUND is the same one, whose work
 * somebody has ended by hand: no second ring ([Session.sameStop], D264).
 *
 * hc's turn counter goes up every time the agent stops for the user — on blocked as well as on done (D61, observed
 * 2026-11-28: blocked → turn 1, then done → turn 2). The `status` event comes first and the `turn` event right after
 * (seq 9252 → 9253, 9258 → 9259), so live, the bump is the same stop and must not ring again.
 * [acrossDrop] = [after] is the snapshot taken on reconnect and [before] the view from before the drop (D54). There a
 * counter that moved while the state looks the same means at least one stop happened unseen, so it alerts.
 *
 * All this is hc's. A session that is told in whole records has the number of its stop with every state, and rings by
 * that alone ([stopsAnew]); [before] is then what was known of it ([knownAfter]).
 *
 * A session with no earlier view does not alert, whoever tells of it: on first connect every finished session is DONE, and
 * ringing for all of them says nothing new. The list on screen already shows them. Unless it is on a machine that was [known]
 * before: then it has begun since. A phone that comes home after a day would else keep silent about its question; and live, a
 * whole record can be the first that is heard of a session which asks something already, its folder's trust for one. (In hc's
 * lines there is an earlier view then: it tells of a terminal as it is made.) What another session system has said under the
 * same address is no view of it.
 */
fun alertsBetween(
    before: Map<String, Session>, after: Map<String, Session>, acrossDrop: Boolean = false, known: Set<String> = emptySet(),
): List<Alert> =
    after.values.filter { now ->
        val prev = before[now.address]?.takeIf { it.system?.name == now.system?.name }
        when {
            now.state !in ALERTING -> false
            // One that has ended as well no longer waits for anybody, but its answer is still there to read.
            prev == null -> (acrossDrop || now.system != null) && ownerOf(now.address) in known && (now.alive || now.state.answered)
            now.system != null -> stopsAnew(prev, now)
            else -> prev.state != now.state && !(prev.state == DisplayState.BACKGROUND && now.sameStop) ||
                acrossDrop && turnAdvanced(prev.turn, now.turn)
        }
    }.map { Alert(it.address, it.state, it.turn) }

private fun turnAdvanced(before: Long?, after: Long?) = before != null && after != null && after > before

/**
 * Whether [now] is a stop that the phone has not told before. Its number says so, which is the same for as long as it lasts and higher for each
 * later one: whatever the state was in between, for an agent can call its answer idle once somebody has looked at it, and then done again.
 * Where a number is missing all there is to go by is that the state is another one, and an answer with work behind it is none.
 */
private fun stopsAnew(known: Session, now: Session): Boolean =
    if (known.turn != null && now.turn != null) now.turn > known.turn
    else known.state != now.state && !(known.state.answered && now.state.answered)

/**
 * What is known of a session once it is as [now], for the next view to be held against; [before] = what was known until then. In hc's lines
 * that is [now] itself. Of whole records it is the last state that was known at all, and in place of its own number the one of the last stop,
 * whether that has rung or was only seen: at work, or when it was stopped by hand, a number is none of a stop to tell. Null = nothing yet.
 */
fun knownAfter(before: Session?, now: Session): Session? {
    if (now.system == null) return now
    val known = before?.takeIf { it.system?.name == now.system.name }
    val last = known?.turn
    return when {
        now.state == DisplayState.UNKNOWN -> known
        now.state !in ALERTING -> now.copy(turn = last)
        now.turn != null -> now.copy(turn = maxOf(now.turn, last ?: now.turn))
        // A new stop that has no number leaves that of the one before without a meaning: the same stop may get its number yet.
        else -> now.copy(turn = last.takeUnless { known != null && stopsAnew(known, now) })
    }
}
