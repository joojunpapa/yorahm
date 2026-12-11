package com.yorahm.core.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** HORIZONTAL = the two children side by side (first on the left); VERTICAL = stacked (first on top). */
@Serializable
enum class Direction { HORIZONTAL, VERTICAL }

/** Where something new goes next to what is there. */
enum class Side(val direction: Direction, val before: Boolean) {
    LEFT(Direction.HORIZONTAL, true),
    RIGHT(Direction.HORIZONTAL, false),
    UP(Direction.VERTICAL, true),
    DOWN(Direction.VERTICAL, false),
}

/**
 * A binary split tree whose leaves are ids — tab groups in a layout, panes in a tab (D138, the two levels share it).
 * [Split.ratio] = the first child's share, kept within [MIN_RATIO]..[MAX_RATIO] so neither side can vanish.
 */
@Serializable
sealed interface Node {
    @Serializable
    @SerialName("leaf")
    data class Leaf(val id: Int) : Node

    @Serializable
    @SerialName("split")
    data class Split(val direction: Direction, val first: Node, val second: Node, val ratio: Float = 0.5f) : Node
}

const val MIN_RATIO = 0.15f
const val MAX_RATIO = 0.85f

/** A rectangle in shares of the whole (0..1), for the picker's miniature and moving between panes by direction. */
data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX: Float get() = (left + right) / 2
    val centerY: Float get() = (top + bottom) / 2

    /** The two parts a split at [ratio] makes. */
    fun cut(direction: Direction, ratio: Float): Pair<Bounds, Bounds> = when (direction) {
        Direction.HORIZONTAL -> (left + (right - left) * ratio).let { x -> copy(right = x) to copy(left = x) }
        Direction.VERTICAL -> (top + (bottom - top) * ratio).let { y -> copy(bottom = y) to copy(top = y) }
    }

    companion object {
        val FULL = Bounds(0f, 0f, 1f, 1f)
    }
}

/** The leaves first to last: left before right, top before bottom. */
fun Node.leaves(): List<Int> = when (this) {
    is Node.Leaf -> listOf(id)
    is Node.Split -> first.leaves() + second.leaves()
}

/** Every split's ratio, for checking a saved tree. */
fun Node.ratios(): List<Float> = when (this) {
    is Node.Leaf -> emptyList()
    is Node.Split -> listOf(ratio) + first.ratios() + second.ratios()
}

/** [target] split in two, half each: [id] goes on [side] of it. */
fun Node.split(target: Int, id: Int, side: Side): Node = when (this) {
    is Node.Leaf -> when {
        this.id != target -> this
        side.before -> Node.Split(side.direction, Node.Leaf(id), this)
        else -> Node.Split(side.direction, this, Node.Leaf(id))
    }
    is Node.Split -> copy(first = first.split(target, id, side), second = second.split(target, id, side))
}

/** Without [id]: its parent split gives way to the sibling. Null when [id] was the whole tree. */
fun Node.without(id: Int): Node? = when (this) {
    is Node.Leaf -> if (this.id == id) null else this
    is Node.Split -> {
        val a = first.without(id)
        val b = second.without(id)
        if (a == null) b else if (b == null) a else copy(first = a, second = b)
    }
}

/** What takes [id]'s place when it goes — the first leaf of its sibling; null when it has none. */
fun Node.heir(id: Int): Int? = when (this) {
    is Node.Leaf -> null
    is Node.Split -> when (Node.Leaf(id)) {
        first -> second.leaves().first()
        second -> first.leaves().first()
        else -> first.heir(id) ?: second.heir(id)
    }
}

/** Each leaf's rectangle inside [area]. */
fun Node.bounds(area: Bounds = Bounds.FULL): Map<Int, Bounds> = when (this) {
    is Node.Leaf -> mapOf(id to area)
    is Node.Split -> area.cut(direction, ratio).let { (a, b) -> first.bounds(a) + second.bounds(b) }
}

/** The split at [path] (from the root: 0 = into the first child, 1 = into the second) set to [ratio], within limits. */
fun Node.withRatio(path: List<Int>, ratio: Float): Node = when {
    this !is Node.Split -> this
    path.isEmpty() -> copy(ratio = ratio.coerceIn(MIN_RATIO, MAX_RATIO))
    path[0] == 0 -> copy(first = first.withRatio(path.drop(1), ratio))
    else -> copy(second = second.withRatio(path.drop(1), ratio))
}

/**
 * Every split set so what lies along its direction shares the room equally (D155): three side by side get a third
 * each, where halving every split would give 50·25·25.
 */
fun Node.evened(): Node = when (this) {
    is Node.Leaf -> this
    is Node.Split -> {
        val a = first.parts(direction)
        val b = second.parts(direction)
        copy(first = first.evened(), second = second.evened(), ratio = (a.toFloat() / (a + b)).coerceIn(MIN_RATIO, MAX_RATIO))
    }
}

/** How many parts this takes along [direction]: a split the same way adds up its two, anything else is one. */
private fun Node.parts(direction: Direction): Int =
    if (this is Node.Split && this.direction == direction) first.parts(direction) + second.parts(direction) else 1
