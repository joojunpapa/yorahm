package com.yorahm.core.cache

import java.security.MessageDigest

/** D147: where a fetched file sits in the phone's cache and whether that copy can be shown again without fetching. */
object MediaCacheRules {
    /** 500MB of fetched files; past it the least recently opened go ([CachePolicy]). */
    const val CAP_BYTES = 500L * 1024 * 1024

    /**
     * One folder per file on a machine, named from both: two "photo.jpg" from different folders or machines do not
     * meet, and the file keeps its own name inside (for the app it is handed to). No path characters reach the disk.
     */
    fun folderOf(host: String, path: String): String =
        MessageDigest.getInstance("SHA-256").digest("$host:$path".toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

    /** The file's own name, safe as one path segment. */
    fun nameOf(path: String): String =
        path.substringAfterLast('/').replace(Regex("[\\u0000/\\\\]"), "_").takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "file"

    /**
     * The copy is the file when it is there and as long as the machine's (a file changed in place changes size, the
     * common case); with the machine out of reach the copy is what there is.
     */
    fun reusable(localBytes: Long?, remoteBytes: Long?): Boolean =
        localBytes != null && (remoteBytes == null || localBytes == remoteBytes)
}
