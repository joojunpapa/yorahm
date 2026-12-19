package com.yorahm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.yorahm.ssh.TooLarge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.yorahm.core.cache.CacheEntry
import com.yorahm.core.cache.CachePolicy
import com.yorahm.core.cache.MediaCacheRules
import java.io.File
import java.io.OutputStream

/** The phone side of file transfer (D14·D24): names of picked files, and opening fetched ones. */
object Files {
    const val MAX_BYTES = 100L * 1024 * 1024

    /** A picked file's display name and size (null when the provider does not say). */
    fun describe(context: Context, uri: Uri): Pair<String, Long?> =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null
            else (c.getString(0) ?: "file") to (if (c.isNull(1)) null else c.getLong(1))
        } ?: ("file" to null)

    /**
     * D147: a copy of [path] (on [host]) in the app's cache, fetched only when there is none of its size already —
     * written beside and renamed when complete, so a broken transfer never passes for the file. [progress] gets the
     * bytes so far. The cache then keeps to 500MB, least recently opened going first.
     */
    suspend fun cached(
        context: Context, host: String, path: String, remoteBytes: Long?,
        download: suspend (OutputStream) -> Long?, progress: (Long) -> Unit = {},
    ): Fetched = withContext(Dispatchers.IO) {
        val root = File(context.cacheDir, "received")
        val file = File(File(root, MediaCacheRules.folderOf(host, path)), MediaCacheRules.nameOf(path))
        if (MediaCacheRules.reusable(file.takeIf { it.isFile }?.length(), remoteBytes)) {
            file.setLastModified(System.currentTimeMillis())
            return@withContext Fetched.Ready(file)
        }
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        val got = try {
            part.outputStream().use { out -> download(Counting(out, progress)) }
        } catch (e: TooLarge) {
            part.delete()
            return@withContext Fetched.Failed(context.getString(R.string.file_too_large, (e.size / 1024 / 1024).toInt()))
        }
        if (got == null) { part.delete(); return@withContext Fetched.Failed(context.getString(R.string.file_fetch_failed)) }
        file.delete()
        part.renameTo(file)
        trim(root)
        Fetched.Ready(file)
    }

    sealed interface Fetched {
        data class Ready(val file: File) : Fetched
        data class Failed(val why: String) : Fetched
    }

    /** Least recently opened first, until the fetched files fit in 500MB (D147). */
    private fun trim(root: File) {
        val files = root.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.toList()
        val gone = CachePolicy.evict(files.map { CacheEntry(it.path, it.length(), it.lastModified()) }, MediaCacheRules.CAP_BYTES, null, System.currentTimeMillis()).toSet()
        files.filter { it.path in gone }.forEach { f -> f.delete(); f.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete() }
    }

    /** What a copy into Downloads came to: [message] says it in words, [ok] colours it (D237). */
    data class Saved(val ok: Boolean, val message: String)

    /** D147: the cached copy into the phone's Downloads, as it is (no second transfer). */
    suspend fun copyToDownloads(context: Context, file: File): Saved = withContext(Dispatchers.IO) {
        val name = file.name
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, type)
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
            put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext Saved(false, context.getString(R.string.file_save_failed))
        val ok = runCatching { resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null }.getOrDefault(false)
        if (!ok) { resolver.delete(uri, null, null); return@withContext Saved(false, context.getString(R.string.file_save_failed)) }
        resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        Saved(true, context.getString(R.string.file_saved, name))
    }

    /** Another app for the cached copy — to view it there or to share it (D14's share sheet). Null, or why not. */
    fun openWith(context: Context, file: File): String? {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(view, file.name).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(send)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(chooser) }.exceptionOrNull()?.let { context.getString(R.string.file_no_app) }
    }

    /** Counts what passes, for a transfer's progress. */
    private class Counting(private val out: OutputStream, private val progress: (Long) -> Unit) : OutputStream() {
        private var n = 0L
        override fun write(b: Int) { out.write(b); n++; progress(n) }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); n += len; progress(n) }
        override fun flush() = out.flush()
        override fun close() = out.close()
    }
}
