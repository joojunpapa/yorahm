package com.yorahm.watch

import kotlin.test.Test
import kotlin.test.assertEquals

/** Where somebody reads stays when the phone is turned (2026-12-26). */
class ReadingPlaceTest {
    private val rows = listOf("u1", "a1", "t1", "a2", "t10")
    private fun place(key: String, offset: Int = 0, size: Int = 100, end: Boolean = false) = ReadingPlace().apply { at(key, offset, size, end) }

    @Test
    fun `the row on top is found again by its key, and at the end it is the end`() {
        assertEquals(mapOf("u1" to 0, "a2" to 3, "gone" to null), listOf("u1", "a2", "gone").associateWith { place(it).find(rows) })
        assertEquals(null, place("a2", end = true).find(rows), "new ones that came meanwhile are to be seen")
        assertEquals(null, ReadingPlace().find(rows))
    }

    @Test
    fun `a step of an opened group is where the group is, and no other group with a like name`() {
        assertEquals(2, place("t1/3").find(rows))
        assertEquals(4, place("t10/summary/0").find(rows))
        assertEquals(null, place("t1x/3").find(rows))
    }

    @Test
    fun `how far into the row goes by its height, which is another one then`() {
        assertEquals(listOf(0.25f, 0f, 1f), listOf(place("a1", 300, 1200), place("a1", 5, 0), place("a1", 130, 120)).map { it.above })
    }
}
