package com.yorahm.core.input

/**
 * D150: several photos or files at once, kept in the order the picker gave them — for photos the order picked, so
 * Claude Code's [Image #n] follow it. D233: they wait on the phone and go up to the session's machine with the message.
 */
object Attachments {
    /** One message's worth; the photo picker enforces it, the file picker has no limit so the rest are left out. */
    const val MAX_PICKS = 10

    /**
     * D233: a file picked for the next message — a copy kept on the phone ([local]) until the message goes, so a
     * picked file taken back (×) never reaches the machine. [name] = the name it goes up under.
     */
    data class Pending(val local: String, val name: String)

    /** D233: how many more may be picked while [held] wait — one message's worth in all. */
    fun room(held: Int): Int = (MAX_PICKS - held).coerceAtLeast(0)

    /** D233: names for new picks, apart from each other and from the ones already waiting. */
    fun namesFor(held: List<Pending>, picked: List<String>): List<String> =
        uniqueNames(held.map { it.name } + picked).drop(held.size)

    /** D233: where a waiting file is on its way — the card shows it (a turning circle, then a tick). */
    enum class Stage { COPYING, UPLOADING, SENT, FAILED }

    /**
     * Files from different folders can share a name and go up in the same second (the remote name is time + name):
     * later ones get -2, -3 before the extension so none overwrites another.
     */
    fun uniqueNames(names: List<String>): List<String> {
        val used = mutableSetOf<String>()
        return names.map { name ->
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            generateSequence(1) { it + 1 }
                .map { n -> if (n == 1) name else name.substring(0, dot) + "-$n" + name.substring(dot) }
                .first { used.add(it) }
        }
    }

    /** What to tell the person when not every pick made it; null when all did. The app words it (D161). */
    fun report(picked: Int, uploaded: Int, tooLarge: Int, overLimit: Int = 0): UploadReport? {
        val failed = picked - uploaded - tooLarge - overLimit
        if (picked == 1) return when {
            tooLarge == 1 -> UploadReport.OneTooLarge
            failed == 1 -> UploadReport.OneFailed
            else -> null
        }
        if (overLimit == 0 && tooLarge == 0 && failed == 0) return null
        return UploadReport.Some(overLimit, tooLarge, failed, uploaded)
    }
}

/** A single pick is told plainly; several are counted by why they were left out, with how many went in. */
sealed interface UploadReport {
    data object OneTooLarge : UploadReport
    data object OneFailed : UploadReport
    data class Some(val overLimit: Int, val tooLarge: Int, val failed: Int, val uploaded: Int) : UploadReport
}
