package com.yorahm.core.transcript

import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session

/**
 * What a waiting session asks, as far as the phone answers it with buttons (D18). Measured 2026-12-01 on Claude Code
 * 2.1.333: a tool permission dialog lists 「1. Yes … No」 — 1 allows, Esc refuses (D61: refusing = idle). The machine
 * reads the dialog again before it presses either (claude_dialogs.py permit). A question or a plan is read off the
 * terminal screen (core hc QuestionScreen · ApprovalScreen) — the transcript has it only once answered. [turn] goes
 * with every key so the machine presses it only while that dialog is open.
 */
sealed interface Prompt {
    val turn: Long
    val kind: String

    data class Permission(override val turn: Long, val what: String) : Prompt {
        override val kind = "permission"

        /** Shown with the card so a command longer than its first line can't pass for that line (D181). */
        val lines get() = what.trimEnd().lines().size

        /** hc's own line for it: Allow and Deny are for this one alone (a helper's request follows within the same turn). */
        val asked get() = APPROVE + what
    }

    /** A permission of which Claude Code says nothing, as of a command that is long (2.1.358): what it is for stands on the terminal alone. */
    data class Untold(override val turn: Long) : Prompt {
        override val kind = "permission"
        val asked get() = UNTOLD
    }

    /**
     * A plan to approve (D253). hc reports it like a tool, but its first choice is 「Yes, and use auto mode」 (measured
     * on 2.1.337 to 2.1.355): no Allow for it, its own choices are read off the screen.
     */
    data class Plan(override val turn: Long) : Prompt {
        override val kind = "permission"
        val what get() = PLAN
    }

    /**
     * What Codex or Antigravity asks to do, all of it, as the session's machine has it (agent_front.py Front) — of Codex from its own
     * record, so also what its terminal leaves out. [dialog] goes back with Allow and Deny: they answer this one alone (D257).
     * [rights] = more than the sandbox gives, [who] = the sub-agent that asks. [choices] = what the terminal offers, in its words and order
     * (D279); empty where it is not known just so, and there are Allow and Deny alone.
     */
    data class Request(
        override val turn: Long, val dialog: String, val act: Act, val what: String,
        val folder: String? = null, val reason: String? = null, val rights: String? = null, val who: String? = null,
        val choices: List<String> = emptyList(),
    ) : Prompt {
        override val kind = "permission"
        val lines get() = what.trimEnd().lines()

        /** [lines] in pieces that fit on a screen: one line can be a whole file, taller than a piece of text can be. */
        val rows get() = lines.flatMap { if (it.length > ROW) it.chunked(ROW) else listOf(it) }

        enum class Act { RUN, EDIT, TOOL, RIGHTS, INPUT, NETWORK }

        private companion object {
            const val ROW = 2_000
        }
    }

    /** [msg] = hc's line, the first question only — shown until the screen is read. */
    data class Question(override val turn: Long, val msg: String?) : Prompt {
        override val kind = "question"
    }

    /** Anything else (folder trust, …): the key pad only — a guessed key could exit. */
    data class Other(override val turn: Long, override val kind: String, val msg: String?) : Prompt
}

fun promptOf(session: Session): Prompt? {
    if (session.state != DisplayState.BLOCKED) return null
    val turn = session.turn ?: return null
    val status = session.status ?: return null
    val msg = status.msg
    return when (status.kind) {
        "permission" -> when {
            msg == UNTOLD -> Prompt.Untold(turn)
            msg == null || !msg.startsWith(APPROVE) -> Prompt.Other(turn, "permission", msg)
            msg.removePrefix(APPROVE) == PLAN -> Prompt.Plan(turn)
            else -> Prompt.Permission(turn, msg.removePrefix(APPROVE))
        }
        // hc puts 「answer: 」 before the question as it puts 「approve 」 before a tool (2026-12-02)
        "question" -> Prompt.Question(turn, msg?.removePrefix(ANSWER))
        else -> Prompt.Other(turn, status.kind ?: "-", msg) // as claude_dialogs.py calls a dialog hc has no kind for
    }
}

private const val APPROVE = "approve "
private const val PLAN = "plan"
private const val UNTOLD = "permission prompt"
private const val ANSWER = "answer: "
