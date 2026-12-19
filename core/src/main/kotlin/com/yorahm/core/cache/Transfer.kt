package com.yorahm.core.cache

import java.util.Locale

/**
 * D237: a file being fetched from a machine, as its card in the conversation shows it — every kind of file, an APK as
 * much as a photo. The phone said nothing while an APK came in, and it could take a while.
 */
sealed interface Transfer {
    /** [total] = the file's size when the machine gave it; null shows the bytes so far without a share. */
    data class Running(val bytes: Long, val total: Long?) : Transfer {
        val percent: Int? get() = total?.takeIf { it > 0 }?.let { ((bytes.coerceIn(0, it) * 100) / it).toInt() }
    }

    /** Fetched; [saved] = also copied to the phone's Downloads, else ready to open. */
    data class Done(val bytes: Long, val saved: Boolean) : Transfer

    data class Failed(val why: String) : Transfer

    companion object {
        /** A size as a person reads it: 512 B, 820 KB, 12.4 MB, 1.2 GB. */
        fun size(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < MB -> "${bytes / 1024} KB"
            bytes < GB -> String.format(Locale.ROOT, "%.1f MB", bytes.toDouble() / MB)
            else -> String.format(Locale.ROOT, "%.1f GB", bytes.toDouble() / GB)
        }

        private const val MB = 1024L * 1024
        private const val GB = MB * 1024
    }
}

/**
 * Lets a transfer's progress through to the screen only when its whole percent moves or [everyMs] has passed: the
 * bytes come in many small writes, and a screen update for each would be most of the work.
 */
class ProgressGate(private val everyMs: Long = 150) {
    private var lastMs = Long.MIN_VALUE
    private var lastPercent = -1

    fun pass(now: Transfer.Running, nowMs: Long): Boolean {
        val percent = now.percent ?: -1
        val due = lastMs == Long.MIN_VALUE || nowMs - lastMs >= everyMs || (percent >= 0 && percent != lastPercent)
        if (due) { lastMs = nowMs; lastPercent = percent }
        return due
    }
}
