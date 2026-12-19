package com.yorahm

import android.content.Context
import androidx.core.content.edit
import com.yorahm.core.input.Attachments
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What was typed in a conversation's input box and not sent yet, one per session, kept on the phone: a tab switch,
 * a moment in the background or a closed app lost it (2026-12-04). In the app's own preferences — no other app
 * reads them and they are not backed up (allowBackup=false). A draft untouched for [MAX_AGE_MS] goes: a terminal's
 * address can later name another session.
 */
class Drafts(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)

    /** D233: the phone's copies of picked files waiting to be sent, one folder per session. */
    val attachDir = File(context.filesDir, "attach")

    init {
        val old = clock() - MAX_AGE_MS
        val gone = prefs.all.filter { (_, v) -> (v as? String)?.let(::at)?.let { it < old } ?: true }.keys
        if (gone.isNotEmpty()) prefs.edit { gone.forEach(::remove) }
    }

    fun get(address: String): String = prefs.getString(address, null)?.let(::text).orEmpty()

    /** Empty removes it. */
    fun put(address: String, text: String) {
        if (text == get(address)) return
        prefs.edit {
            if (text.isEmpty()) remove(address) else putString(address, JSONObject().put("text", text).put("at", clock()).toString())
        }
    }

    /** D233: the files picked for [address]'s next message, in the order picked. */
    fun attachments(address: String): List<Attachments.Pending> =
        prefs.getString(ATTACH + address, null)?.let { raw ->
            runCatching {
                val a = JSONObject(raw).getJSONArray("files")
                (0 until a.length()).map { a.getJSONObject(it).let { o -> Attachments.Pending(o.getString("local"), o.getString("name")) } }
            }.getOrNull()
        }?.filter { File(it.local).isFile }.orEmpty()

    /** Empty removes them. The copies themselves are the caller's to delete. */
    fun putAttachments(address: String, files: List<Attachments.Pending>) {
        prefs.edit {
            if (files.isEmpty()) remove(ATTACH + address)
            else putString(ATTACH + address, JSONObject().put("at", clock()).put("files", JSONArray().apply {
                files.forEach { put(JSONObject().put("local", it.local).put("name", it.name)) }
            }).toString())
        }
    }

    /** Copies no waiting list names any more (sent, taken back, or a week old) go. */
    fun sweepAttachments() {
        val kept = prefs.all.keys.filter { it.startsWith(ATTACH) }.flatMap { attachments(it.removePrefix(ATTACH)) }.map { it.local }.toSet()
        attachDir.walkBottomUp().forEach { f -> if (f.isFile && f.path !in kept) f.delete() else if (f.isDirectory && f != attachDir && f.list().isNullOrEmpty()) f.delete() }
    }

    private fun text(raw: String) = runCatching { JSONObject(raw).getString("text") }.getOrNull()
    private fun at(raw: String) = runCatching { JSONObject(raw).getLong("at") }.getOrNull()

    private companion object {
        const val MAX_AGE_MS = 7 * 24 * 3600_000L
        const val ATTACH = "attach:"
    }
}
