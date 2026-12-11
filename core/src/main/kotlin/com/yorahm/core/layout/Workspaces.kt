package com.yorahm.core.layout

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The saved workspaces (D33, Ctrl+1~9) and the one shown. */
@Serializable
data class Workspaces(val list: List<Layout> = listOf(Layout.empty()), val current: Int = 0) {
    val shown: Layout get() = list[current]

    fun update(change: (Layout) -> Layout) = copy(list = list.toMutableList().also { it[current] = change(it[current]) })

    /** Ctrl+N: workspace N (1-based); missing ones up to it start empty. */
    fun switchTo(n: Int): Workspaces {
        if (n !in 1..MAX) return this
        val grown = if (list.size >= n) list else list + List(n - list.size) { Layout.empty() }
        return Workspaces(grown, n - 1)
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val MAX = 9
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * A broken save, or one in the old one-level shape (D131, before D138), gives a fresh start rather than a
         * crash — the old shape lacks the fields the new one requires, and what does decode is checked whole.
         */
        fun decode(text: String?): Workspaces =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }?.takeIf { w ->
                w.list.size in 1..MAX && w.current in w.list.indices && w.list.all(::sound)
            } ?: Workspaces()

        /** Ids unique and below [Layout.next], each tree holding exactly its ids, ratios and limits kept, focus on something there. */
        private fun sound(l: Layout): Boolean {
            val tabs = l.groups.flatMap { it.tabs }
            val ids = l.groups.map { it.id } + tabs.map { it.id } + tabs.flatMap { t -> t.panes.map { it.id } }
            return ids.toSet().size == ids.size && ids.all { it in 1 until l.next } &&
                l.groups.size in 1..Layouts.MAX_GROUPS && fits(l.tree, l.groups.map { it.id }) && l.groups.any { it.id == l.focus } &&
                l.groups.all { g -> g.tabs.isNotEmpty() && g.tabs.any { it.id == g.active } } && tabs.all(::sound)
        }

        private fun sound(t: Tab): Boolean =
            t.panes.size in 1..Layouts.MAX_PANES && fits(t.tree, t.panes.map { it.id }) && t.panes.any { it.id == t.focus } && (t.zoom == null || t.zoom == t.focus)

        private fun fits(tree: Node, ids: List<Int>) = tree.leaves().sorted() == ids.sorted() && tree.ratios().all { it in MIN_RATIO..MAX_RATIO }
    }
}
