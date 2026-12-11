package com.yorahm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.LruCache
import com.yorahm.core.transcript.PreviewStep
import com.yorahm.core.transcript.Previews
import com.yorahm.watch.SessionControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * D112·D113: pictures for the files a conversation names, made on the phone from the original (core [Previews]
 * decides what to read). Kept in memory for the app's life; a file that gives none is remembered as such.
 */
object Thumbs {
    private const val EDGE = 480 // px, the longer side of a thumbnail
    // Counted in bytes: a count of entries let a few large pictures fill the memory (review 2026-12-05).
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val none = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val gate = Semaphore(2) // a screenful of files does not open a dozen transfers at once

    /** [address] = the session (its machine reads the file); null when there is no picture to make. */
    suspend fun of(control: SessionControl, address: String, path: String): Bitmap? {
        val key = address.substringBefore('/') + ":" + path
        cache.get(key)?.let { return it }
        if (key in none) return null
        val made = gate.withPermit { withContext(Dispatchers.IO) { runCatching { make(control, address, path) }.getOrNull() } }
        if (made != null) cache.put(key, made) else none += key
        return made
    }

    private suspend fun make(control: SessionControl, address: String, path: String): Bitmap? {
        val size = control.size(address, path) ?: return null
        for (step in Previews.plan(path, size)) {
            when (step) {
                is PreviewStep.Exif -> exif(control.readRange(address, path, 0, step.bytes) ?: continue)?.let { return it }
                PreviewStep.Whole -> {
                    val out = ByteArrayOutputStream()
                    if (control.download(address, path, out, Previews.WHOLE_MAX) == null) continue
                    scaled(out.toByteArray())?.let { return it }
                }
                is PreviewStep.Frame -> frame(control, address, path, size, step.budget)?.let { return it }
            }
        }
        return null
    }

    /**
     * The picture's own small preview, sized down like any other: the file says how big that preview is, and a
     * 64 KB JPEG may claim 7000 × 7000 — decoded whole, a bitmap too large to draw (review 2026-12-05).
     */
    private fun exif(head: ByteArray): Bitmap? = runCatching {
        ExifInterface(ByteArrayInputStream(head)).thumbnailBytes?.let(::scaled)
    }.getOrNull()

    private fun scaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= EDGE) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** A frame near the start, the reader asking for parts over SFTP in 256 KB blocks, within [budget]. */
    private fun frame(control: SessionControl, address: String, path: String, size: Long, budget: Long): Bitmap? {
        val source = object : MediaDataSource() {
            private val block = 256 * 1024
            private val blocks = LinkedHashMap<Long, ByteArray>()
            private var spent = 0L

            override fun getSize() = size

            override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= size) return -1
                var done = 0
                while (done < length && position + done < size) {
                    val at = position + done
                    val start = at / block * block
                    val data = blocks[start] ?: run {
                        if (spent >= budget) throw IOException("frame budget used up")
                        val got = runBlocking { control.readRange(address, path, start, block) } ?: throw IOException("read failed")
                        spent += got.size
                        got.also { blocks[start] = it }
                    }
                    val from = (at - start).toInt()
                    if (from >= data.size) break
                    val n = minOf(length - done, data.size - from)
                    System.arraycopy(data, from, buffer, offset + done, n)
                    done += n
                }
                return if (done == 0) -1 else done
            }

            override fun close() = blocks.clear()
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(source)
            retriever.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
