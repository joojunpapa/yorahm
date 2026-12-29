package com.yorahm.watch

/**
 * Where somebody reads in a conversation. A phone that is turned, or connected to a desk, makes its screens anew, with rows of other heights and often in
 * another layout: what was on top is to be there still. A conversation that is only opened again begins at its newest, so this goes with the screen otherwise.
 */
class ReadingPlace {
    /** The row on top, by its key, and which part of it is above the edge. Null: at the end, or nothing was shown yet. */
    var top: String? = null
        private set
    var above: Float = 0f
        private set

    /** The newest item that was there. Null: nothing was shown yet, so it is opened for the first time. */
    var newest: String? = null

    fun at(key: String, offset: Int, size: Int, end: Boolean) {
        top = key.takeUnless { end }
        above = if (size <= 0) 0f else (offset.toFloat() / size).coerceIn(0f, 1f)
    }

    /** Which of these [rows] that is. A row out of an opened group is where the group is, which is closed then. Null: the end. */
    fun find(rows: List<String>): Int? {
        val key = top ?: return null
        return (rows.indexOf(key).takeIf { it >= 0 } ?: rows.indexOfLast { key.startsWith("$it/") }).takeIf { it >= 0 }
    }
}
