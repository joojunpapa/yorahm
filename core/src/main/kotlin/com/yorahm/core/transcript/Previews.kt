package com.yorahm.core.transcript

/**
 * D112·D113: how a file named in the conversation gets a picture without a tool on the server. The phone makes it
 * from the original, reading only what it must: a camera JPEG carries a small thumbnail in its first bytes (EXIF), a
 * small image is fetched whole, a video gives a frame from the parts the player asks for. Anything bigger is a card
 * with its name and size until the person taps it.
 */
enum class FileKind { IMAGE, VIDEO, OTHER }

sealed interface PreviewStep {
    /** Read the first [bytes] and use the EXIF thumbnail inside. */
    data class Exif(val bytes: Int) : PreviewStep

    /** Fetch the whole file and scale it down. */
    data object Whole : PreviewStep

    /** Let a frame reader ask for parts of the file, at most [budget] bytes in all. */
    data class Frame(val budget: Long) : PreviewStep
}

object Previews {
    /** EXIF sits in the first segment of a JPEG; 64 KB holds it for camera photos (thumbnail ~10–20 KB). */
    const val EXIF_BYTES = 64 * 1024

    /** Fetched whole on sight only up to this — most phone photos and screenshots (an estimate). */
    const val WHOLE_MAX = 5L * 1024 * 1024

    /** A video frame may read this much of the file in all (the index, often at the end, and one key frame). */
    const val FRAME_BUDGET = 8L * 1024 * 1024

    private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val VIDEOS = setOf("mp4", "mov", "m4v", "webm", "mkv", "3gp")

    fun kindOf(path: String): FileKind = when (path.substringAfterLast('.', "").lowercase()) {
        in IMAGES -> FileKind.IMAGE
        in VIDEOS -> FileKind.VIDEO
        else -> FileKind.OTHER
    }

    /** What to try, in order, for a file of [size] bytes; empty = a card only. */
    fun plan(path: String, size: Long): List<PreviewStep> = when (kindOf(path)) {
        FileKind.IMAGE -> buildList {
            val ext = path.substringAfterLast('.').lowercase()
            if (ext == "jpg" || ext == "jpeg" || ext == "heic" || ext == "heif") add(PreviewStep.Exif(EXIF_BYTES))
            if (size <= WHOLE_MAX) add(PreviewStep.Whole)
        }
        FileKind.VIDEO -> listOf(PreviewStep.Frame(FRAME_BUDGET))
        FileKind.OTHER -> emptyList()
    }
}
