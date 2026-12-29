package com.yorahm.core.transcript

import kotlinx.serialization.Serializable

/** What codex.py and agy.py answer to `page`, both in the form of pages.py: the rows of a conversation's record between two of its bytes. */
@Serializable
data class TranscriptPage<R>(
    /**
     * ready, or why there are no rows. empty: the machine knows that this agent has no conversation there. unlinked: Codex behind a
     * shared server, and the person has to say which one it is (D201). unavailable: nobody knows just now (D261).
     */
    val state: String,
    /** The conversation, by the agent's own name for it. */
    val id: String? = null,
    val from: Long = 0,
    val to: Long = 0,
    /** The rows take the place of all before them: another conversation, or a record that is shorter than it was. */
    val reset: Boolean = false,
    /** The person has said which one it is. */
    val linked: Boolean = false,
    /** How much of the context is left, in percent, where the agent keeps that beside its record (Antigravity). Null: it does not say, or this is an older page. */
    val left: Int? = null,
    val rows: List<R> = emptyList(),
)
