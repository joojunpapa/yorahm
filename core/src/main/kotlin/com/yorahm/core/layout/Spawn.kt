package com.yorahm.core.layout

import com.yorahm.core.state.Session
import com.yorahm.core.system.Can

/**
 * D144: where a session asks the desk to put a session it starts — the value of its `yorahm.place` label
 * (`hc run --label yorahm.place=right …`; `sct.place` until 0.2.1, still read — D249). The agent learns the words from the yorahm-window skill ([SpawnSkill]).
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
        const val LABEL = "yorahm.place"

        /** D249: the label before 0.2.2. A machine whose skill was not updated yet still writes it. */
        const val OLD_LABEL = "sct.place"

        fun of(labels: Map<String, String>): SpawnPlace? =
            (labels[LABEL] ?: labels[OLD_LABEL])?.trim()?.lowercase()?.let { v -> entries.firstOrNull { it.word == v } }

        /** Null also where the session's system keeps no labels ([Can.LABEL]). */
        fun of(session: Session): SpawnPlace? = if (Can.LABEL in session.can) of(session.labels) else null
    }
}
