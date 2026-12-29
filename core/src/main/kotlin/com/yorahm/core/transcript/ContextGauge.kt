package com.yorahm.core.transcript

/**
 * How much room is left before Claude Code compacts the conversation on its own (D83). Measured 2026-12-01 with
 * /context on Claude Code 2.1.333: the transcript's last reply usage (input + cache creation + cache read + output)
 * was 57.4k against /context's 57.6k, and the auto-compact buffer was 33k. The window is not in the transcript and
 * differs per machine (D191): the helper reads what the machine sets, and where it sets nothing Claude Code picks one
 * itself — 400k for the three models known then on 2.1.337 (/context 2026-12-06: "auto (400k tokens)"; 2.1.333 gave 1m).
 * Token counts are per model — the same conversation was 955k on Opus 5.5 and 778k on Fable 5.2 — so the number
 * jumps on a model switch. Only measured models get a number — a guess is worse than none.
 */
object ContextGauge {
    /**
     * The most each model takes (status line context_window_size, 2026-12-06): a larger setting is capped to it. Opus 5.6 and Sonnet 5.6 by
     * /context on 2.1.357 (2026-12-25), which had the same buffer for them.
     */
    private val MODEL_MAX = listOf("claude-opus-5-6", "claude-sonnet-5-6", "claude-opus-5-5", "claude-haiku-5-5", "claude-fable-5-2").associateWith { 1_000_000L }
    private const val BUFFER = 33_000L

    /** The window when the machine sets none (D191). */
    const val AUTO_WINDOW = 400_000L

    /**
     * Percent of the window left before auto-compact; null for a model not measured, no usage yet, or a [window] not
     * known yet (before the machine was asked — a cached conversation shows no number rather than a wrong one).
     */
    fun remainingPercent(model: String?, contextTokens: Long?, window: CompactWindow?): Int? {
        val id = model?.substringBefore('[') ?: return null
        val max = MODEL_MAX[id] ?: return null
        val used = contextTokens ?: return null
        val w = minOf((window ?: return null).of(id), max)
        return Math.round((w - BUFFER - used).coerceAtLeast(0) * 100.0 / w).toInt() // rounds like /context
    }

    /** Whether a conversation on this model gets a number: a new one has to be measured first. */
    fun knows(model: String): Boolean = model.substringBefore('[') in MODEL_MAX

    /** At or below this, the open conversation warns (D83: in front only, for now). */
    const val WARN_AT = 5
}

/**
 * What the machine sets for the auto-compact window (D191, claude.py compact_window): for one model, else for
 * every model — the order Claude Code follows (measured 2026-12-06) — else nothing, and Claude Code picks it itself.
 */
data class CompactWindow(val all: Long? = null, val models: Map<String, Long> = emptyMap()) {
    fun of(model: String): Long = models[model] ?: all ?: ContextGauge.AUTO_WINDOW
}
