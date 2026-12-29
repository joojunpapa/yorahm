package com.yorahm.ssh

import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class LinesTest {
    /** Hands out one byte per read, the worst split a socket can give. */
    private fun trickle(text: String) = object : InputStream() {
        private val bytes = text.toByteArray(Charsets.UTF_8)
        private var i = 0
        override fun read(): Int = if (i < bytes.size) bytes[i++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (i >= bytes.size) return -1
            b[off] = bytes[i++]
            return 1
        }
    }

    private fun lines(text: String) = mutableListOf<String>().also { out -> forEachLine(trickle(text)) { out += it } }

    @Test
    fun `a Korean title split byte by byte survives`() {
        assertEquals(listOf("한국어 제목", "둘째 줄"), lines("한국어 제목\n둘째 줄\n"))
    }

    @Test
    fun `empty lines are kept`() {
        assertEquals(listOf("a", "", "b"), lines("a\n\nb\n"))
        assertEquals(listOf("a", "", "b"), lines("a\r\n\r\nb\r\n"))
    }

    @Test
    fun `what was cut off in the middle is no line`() {
        assertEquals(listOf("whole"), lines("whole\n{\"session\":{\"addr"))
        assertEquals(emptyList(), lines("only a beginning"))
    }

    @Test
    fun `of a line that is too long the beginning goes on, and the next one is whole (D187)`() {
        fun some(n: Int) = "x".repeat(n)
        val got = mutableListOf<String>()
        forEachLine(trickle("${some(1_000)}\n${some(1_001)}\n${some(9_000)}\n한\n${some(1_001)}"), most = 1_000) { got += it }
        assertEquals(listOf(some(1_000), some(200), some(200), "한"), got)
    }

    @Test
    fun `one that never ends does not fill the memory (D187)`() {
        var left = 700_000_000L // more than a test may have
        val endless = object : InputStream() {
            override fun read(): Int = error("one by one it would take all day")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left == 0L) return -1
                val n = minOf(left, len.toLong()).toInt()
                b.fill('x'.code.toByte(), off, off + n)
                left -= n
                return n
            }
        }
        forEachLine(endless) { error("a line of ${it.length}") }
        assertEquals(0, left)
    }
}
