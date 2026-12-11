package com.yorahm

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

/**
 * What was typed in a conversation's input box and not sent yet, one per session, kept on the phone: a tab switch,
 * a moment in the background or a closed app lost it (2026-12-04). In the app's own preferences — no other app
 * reads them and they are not backed up (allowBackup=false). A draft untouched for [MAX_AGE_MS] goes: a terminal's
 * address can later name another session.
 */
class Drafts(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)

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

    private fun text(raw: String) = runCatching { JSONObject(raw).getString("text") }.getOrNull()
    private fun at(raw: String) = runCatching { JSONObject(raw).getLong("at") }.getOrNull()

    private companion object {
        const val MAX_AGE_MS = 7 * 24 * 3600_000L
    }
}
