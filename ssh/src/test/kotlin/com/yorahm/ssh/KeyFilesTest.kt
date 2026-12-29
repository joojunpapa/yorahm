package com.yorahm.ssh

import org.junit.jupiter.api.io.TempDir
import java.io.File
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

class KeyFilesTest {
    @TempDir
    lateinit var dir: File
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val files by lazy { KeyFiles(dir, KeySeal { secret }) }
    private fun both() = files.publicLine() to files.privateKey()
    private fun left() = dir.list()!!.toList().sorted()

    @Test
    fun `the key comes back as it was written, and a second one takes its place`() {
        assertEquals(null to null, both())
        files.write("PRIVATE", "ssh-ed25519 AAAA one")
        assertEquals("ssh-ed25519 AAAA one" to "PRIVATE", both())
        files.write("OTHER", "ssh-ed25519 BBBB two")
        assertEquals("ssh-ed25519 BBBB two" to "OTHER", both())
        assertEquals(listOf("id.pub", "id.sealed"), left())
    }

    @Test
    fun `half of a key, or files that a phone left empty when it went off, are no key - the next one can be made`() {
        for (empty in listOf(listOf("id.pub"), listOf("id.sealed"), listOf("id.pub", "id.sealed"))) {
            files.write("PRIVATE", "ssh-ed25519 AAAA one")
            empty.forEach { File(dir, it).writeBytes(ByteArray(0)) }
            assertNull(files.publicLine(), "$empty")
            assertEquals(if ("id.sealed" in empty) null else "PRIVATE", files.privateKey(), "$empty")
        }
        files.write("NEXT", "ssh-ed25519 CCCC three")
        assertEquals("ssh-ed25519 CCCC three" to "NEXT", both())
    }

    @Test
    fun `one that is there and cannot be opened is no missing one`() {
        files.write("PRIVATE", "ssh-ed25519 AAAA one")
        assertFails { KeyFiles(dir, KeySeal { KeyGenerator.getInstance("AES").generateKey() }).privateKey() }
        assertEquals("ssh-ed25519 AAAA one" to "PRIVATE", both())
    }

    @Test
    fun `one put in by hand in plain text is sealed on first sight`() {
        File(dir, "id").writeText("BY HAND")
        assertEquals("BY HAND", files.privateKey())
        assertEquals(listOf("id.sealed"), left())
    }
}
