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
    }
}
