package com.yorahm.core.transcript

import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session

/**
 * What a waiting session asks, as far as the phone answers it with buttons (D18). Keys measured 2026-12-01 on Claude
 * Code 2.1.333: a tool permission dialog lists 「1. Yes … No」 — 1 allows, Esc refuses (D61: refusing = idle).
 * A question dialog is read off the terminal screen (core hc QuestionScreen) — the transcript has it only once
 * answered. [turn] goes with every key so the machine presses it only while that dialog is open (actions.py answer).
 */
sealed interface Prompt {
    val turn: Int
    val kind: String

    data class Permission(override val turn: Int, val what: String) : Prompt {
        override val kind = "permission"
        val allow get() = listOf("1")
        val refuse get() = listOf("esc")

        /** Shown with the card so a command longer than its first line can't pass for that line (D181). */
        val lines get() = what.trimEnd().lines().size
    }

    /** [msg] = hc's line, the first question only — shown until the screen is read. */
    data class Question(override val turn: Int, val msg: String?) : Prompt {
        override val kind = "question"
    }

    /** Anything else (folder trust, …): the key pad only — a guessed key could exit. */
    data class Other(override val turn: Int, override val kind: String, val msg: String?) : Prompt
}

fun promptOf(session: Session): Prompt? {
    if (session.state != DisplayState.BLOCKED) return null
    val turn = session.turn ?: return null
    val status = session.status ?: return null
    val msg = status.msg
    return when (status.kind) {
        "permission" -> if (msg != null && msg.startsWith(APPROVE)) Prompt.Permission(turn, msg.removePrefix(APPROVE)) else Prompt.Other(turn, "permission", msg)
        // hc puts 「answer: 」 before the question as it puts 「approve 」 before a tool (2026-12-02)
        "question" -> Prompt.Question(turn, msg?.removePrefix(ANSWER))
        else -> Prompt.Other(turn, status.kind ?: "?", msg)
    }
}

private const val APPROVE = "approve "
private const val ANSWER = "answer: "
