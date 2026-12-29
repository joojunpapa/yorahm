package com.yorahm.core.hc

/**
 * Whole screens of real Claude Code dialogs, menus and working screens (test resources hc/dialogs): one file per
 * version and width, each screen under a 「=== name」 line — at 70 columns those of a terminal a few rows high. The
 * layout and the hints of 2.1.337 are the old ones; 2.1.352 to 2.1.355 draw the new ones alike.
 */
object Dialogs {
    const val OLD = "2.1.337"
    val NEW = listOf("2.1.352", "2.1.355")
    private val sets = (listOf(OLD, "2.1.353") + NEW).flatMap { v -> listOf(120, 70, 45, 36, 28).map { "$v-$it" } }
        .mapNotNull { set -> javaClass.getResource("/hc/dialogs/$set.txt")?.readText()?.let { set to screens(it) } }.toMap()

    private fun screens(file: String): Map<String, String> =
        file.split(Regex("(?m)^=== ")).drop(1).associate { it.substringBefore('\n') to it.substringAfter('\n') }

    /** [set] = `<version>-<columns>`. */
    fun screen(set: String, name: String): String = checkNotNull(sets[set]?.get(name)) { "$set has no $name" }

    /** The screen of that name in every version and width that has it, called `<version>-<columns> <name>`. */
    fun each(name: String, versions: List<String> = listOf(OLD) + NEW): List<Pair<String, String>> =
        sets.filterKeys { it.substringBefore('-') in versions }.mapNotNull { (set, all) -> all[name]?.let { "$set $name" to it } }
            .also { check(it.isNotEmpty()) { "no $name" } }

    /** An answer in the talk shows the rule that menus hang from; the input box stands under it as ever. */
    val quoted: String get() = screen("2.1.355-120", "idle").let { it.replaceFirst("\n\n", "\n" + "▔".repeat(60) + "\n").also { q -> check(q != it) } }

    fun all(): List<Pair<String, String>> = sets.flatMap { (set, all) -> all.map { (name, screen) -> "$set $name" to screen } }
}
