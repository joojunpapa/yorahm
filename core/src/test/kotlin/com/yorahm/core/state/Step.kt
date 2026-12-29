package com.yorahm.core.state

/**
 * One thing that somebody did with an agent, and all that was heard of it meanwhile. [rings] = how often a phone is to ring for that. A file has
 * them one after the other, each with a line of its own in front: `== 1 | an answer`.
 */
data class Step(val what: String, val rings: Int, val lines: List<String>) {
    companion object {
        fun of(file: String): List<Step> = Step::class.java.getResource(file)!!.readText().split(Regex("^== ", RegexOption.MULTILINE)).drop(1).map {
            val lines = it.trim().lines()
            val (rings, what) = lines.first().split(" | ")
            Step(what, rings.toInt(), lines.drop(1))
        }

        /** The same steps with what [rings] counts in each of them, to hold against what was wanted. */
        fun List<Step>.heard(rings: (line: String) -> Int): List<Step> = map { it.copy(rings = it.lines.sumOf(rings)) }
    }
}
