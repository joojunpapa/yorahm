package com.yorahm.ssh

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The phone's SSH key as files in [dir]: id.sealed, the private half ([KeySeal]), and id.pub, its line for authorized_keys. A phone that loses its power
 * while they are written can leave them empty. Then there is no key, and the next one can be made; taken for one, its empty line was sent to every
 * machine and refused there, for good.
 */
class KeyFiles(private val dir: File, private val seal: KeySeal) {
    private val sealed get() = File(dir, "id.sealed")
    private val public get() = File(dir, "id.pub")

    /** The line that goes to a machine, null while there is no whole key. */
    fun publicLine(): String? = public.takeIf { it.isFile && sealed.length() > 0 }?.readText()?.trim()?.ifEmpty { null }

    /** Null while there is none. One that is there and cannot be opened throws: it may be so for a moment only, and must not be written over. */
    fun privateKey(): String? {
        // One put in by hand for testing, in plain text, is sealed on first sight.
        File(dir, "id").takeIf { it.length() > 0 }?.let { plain -> replaceWhole(sealed, seal.seal(plain.readBytes())); plain.delete() }
        return sealed.takeIf { it.length() > 0 }?.let { String(seal.open(it.readBytes())) }
    }

    fun write(privateOpenSsh: String, publicLine: String) {
        replaceWhole(sealed, seal.seal(privateOpenSsh.toByteArray()))
        replaceWhole(public, "$publicLine\n".toByteArray())
    }
}

/** The old text or the new one, whenever the app is killed or the phone goes off. */
internal fun replaceWhole(file: File, bytes: ByteArray) {
    val new = File(file.path + ".new")
    FileOutputStream(new).use { it.write(bytes); it.fd.sync() }
    Files.move(new.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}
