package com.yorahm.core.state

/**
 * The session list in drawing order. Starts from hcl's rules (D20): ported from `~/.local/bin/hcl` `classify` as of
 * 2026-11-27 and locked with the sample from `~/.local/share/hcl/test-hcl.sh`. The two may diverge later; whether the
 * app follows a change in hcl is decided then.
 *
 *  - [Section.NEED] = blocked, [Section.TOP] = everything not working, [Section.WORK] = working.
 *  - Away from hcl since D139: a session whose answer is finished while its background work still runs (hc: working)
 *    is not working — it sits in TOP with the done ones, under the word `background`.
 *  - In NEED/TOP a family (a session and its children in the same section) sorts by its most urgent member, then
 *    newest change, then address — a blocked child is not buried under a done parent. WORK sorts by address.
 *  - A child whose parent sits in another section stays in its own section and names the parent ([BoardRow.parentElsewhere]).
 *  - Background work ([Subtask]) follows its session one level deeper, by id.
 *  - Sections in this order (D145): what waits for the person, then what is working (the ones being watched), then
 *    the rest. 2026-12-03 for the app; hcl was moved to the same order 2026-12-04, so the two agree again.
 */
enum class Section { NEED, WORK, TOP }

data class BoardRow(
    val section: Section,
    val subtask: Boolean,
    val depth: Int,
    val address: String,
    /** How a person knows it ([Session.shown]). */
    val shown: String,
    /** Session name, or the subtask title. */
    val label: String,
    /** Agent state (`background` for [DisplayState.BACKGROUND]), or the foreground program for a session without agent status. */
    val word: String,
    val changedAtMs: Long?,
    val msg: String,
    /** As a person knows that one. */
    val parentElsewhere: String?,
)

fun boardRows(sessions: Collection<Session>): List<BoardRow> {
    val live = sessions.filter { it.alive }
    return Section.entries.flatMap { section ->
        val members = live.filter { sectionOf(it) == section }
        val here = members.map { it.address }.toSet()
        val roots = members.filter { it.parent == null || it.parent !in here }
        order(section, roots, members).flatMap { root ->
            emit(section, members, root, depth = 0, note = root.parent?.let { parent -> sessions.find { it.address == parent }?.shown ?: parent })
        }
    }
}

private fun sectionOf(s: Session) = when (s.state) {
    DisplayState.BLOCKED -> Section.NEED
    DisplayState.WORKING -> Section.WORK
    DisplayState.DONE, DisplayState.BACKGROUND, DisplayState.IDLE, DisplayState.ERROR, DisplayState.UNKNOWN, DisplayState.NO_AGENT -> Section.TOP
}

/** 0 = needs you (blocked, error), 1 = other agent state, 2 = no agent. */
private fun rank(s: Session) = when (s.state) {
    DisplayState.BLOCKED, DisplayState.ERROR -> 0
    DisplayState.NO_AGENT -> 2
    else -> 1
}

private fun family(s: Session, members: List<Session>): List<Session> =
    listOf(s) + members.filter { it.parent == s.address }.flatMap { family(it, members) }

private fun order(section: Section, list: List<Session>, members: List<Session>): List<Session> =
    if (section == Section.WORK) list.sortedBy { it.address }
    else list.sortedWith(
        compareBy<Session>(
            { family(it, members).minOf(::rank) },
            { -(family(it, members).maxOf { m -> m.changedAtMs ?: 0 }) },
            { it.address },
        ),
    )

private fun emit(section: Section, members: List<Session>, s: Session, depth: Int, note: String?): List<BoardRow> {
    val self = BoardRow(
        section, subtask = false, depth, s.address, s.shown, s.name ?: "-", word(s), s.changedAtMs, clean(s.status?.msg.orEmpty()), note,
    )
    val subtasks = s.subtasks.map { BoardRow(section, subtask = true, depth + 1, s.address, s.shown, clean(it.title), it.state, null, "", null) }
    val children = order(section, members.filter { it.parent == s.address }, members)
        .flatMap { emit(section, members, it, depth + 1, note = null) }
    return listOf(self) + subtasks + children
}

/** hc's own word for the state — except where hc says working for an answer that is finished (D139). */
private fun word(s: Session) = if (s.state == DisplayState.BACKGROUND) "background" else s.status?.state ?: s.foreground ?: "?"

/** One row per line: control characters a message may carry become spaces. */
private fun clean(text: String) = text.replace(Regex("[\n\r\t\u001f]"), " ")

/**
 * Strips common Markdown punctuation for a single-line done preview in the session list (D239).
 */
fun cleanPreview(text: String): String = text
    .replace(Regex("""\[([^\]\n]+)]\([^)\n]+\)"""), "$1")
    .replace(Regex("""^#{1,6}\s+"""), "")
    .replace("`", "")
    .replace("**", "")
    .replace("__", "")
    .replace(Regex("""\s+"""), " ")
    .trim()
