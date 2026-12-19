package com.yorahm.core.layout

/**
 * D144: where a session asks the desk to put a session it starts — the value of its `sct.place` label
 * (`hc run --label sct.place=right …`). The agent learns the words from the yorahm-window skill ([SpawnSkill]).
 */
enum class SpawnPlace(val word: String) {
    /** Its parent's pane split, the new one on the right (same tab). */
    RIGHT("right"),
    DOWN("down"),

    /** A new tab in the parent's group. */
    TAB("tab"),

    /** A new group beside / below the parent's group. */
    TAB_RIGHT("tab-right"),
    TAB_DOWN("tab-down"),
    ;

    companion object {
        const val LABEL = "sct.place"

        fun of(labels: Map<String, String>): SpawnPlace? =
            labels[LABEL]?.trim()?.lowercase()?.let { v -> entries.firstOrNull { it.word == v } }
    }
}
