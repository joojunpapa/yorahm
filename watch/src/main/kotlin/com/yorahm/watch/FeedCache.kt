package com.yorahm.watch

import com.yorahm.core.cache.CacheEntry
import com.yorahm.core.cache.CachePolicy
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.transcript.TranscriptCommands
import com.yorahm.ssh.SshConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

/** D148: what is kept of one conversation — its session, the helper's own lines, and from where older ones are asked for. */
data class FeedSnapshot(val sessionId: String, val cwd: String?, val oldestFrom: Long, val lines: List<String>)

/**
 * D148: conversations kept on the phone between app starts, in the app's own cache folder (no other app reads it,
 * not backed up). One file a conversation, its newest lines up to [perFeedBytes]; past [totalBytes] or unopened for
 * [maxAgeMs] a file goes, least recently opened first ([CachePolicy]).
 */
class FeedDisk(
    private val dir: File,
    val perFeedBytes: Int = 1 shl 20,
    private val totalBytes: Long = 50L shl 20,
    private val maxAgeMs: Long = 7 * 24 * 3600_000L,
    helper: String = TranscriptCommands.script,
) {
    // The lines kept are the helper's output, so they are only good for the helper that made them: a newer one may drop
    // a kind (api-request-route, 2026-12-05) that the cache would otherwise keep counting as unreadable for a week.
    private val header = "$FORMAT.${sha256(helper).take(12)}"

    fun load(key: String, nowMs: Long): FeedSnapshot? {
        val file = fileOf(key).takeIf { it.isFile } ?: return null
        val lines = runCatching { file.readLines() }.getOrNull() ?: return null
        val head = lines.firstOrNull()?.split('\t') ?: return null
        if (head.size < 4 || head[0] != header) { file.delete(); return null }
        file.setLastModified(nowMs) // opened: the last one to go
        return FeedSnapshot(head[1], head.drop(3).joinToString("\t").ifEmpty { null }, head[2].toLongOrNull() ?: 0L, lines.drop(1).filter { it.isNotBlank() })
    }

    fun save(key: String, s: FeedSnapshot, nowMs: Long) {
        dir.mkdirs()
        val tmp = File(dir, fileOf(key).name + ".tmp")
        tmp.bufferedWriter().use { w ->
            w.write(listOf(header, s.sessionId, s.oldestFrom.toString(), s.cwd.orEmpty()).joinToString("\t"))
            w.newLine()
            s.lines.forEach { w.write(it); w.newLine() }
        }
        tmp.renameTo(fileOf(key))
        fileOf(key).setLastModified(nowMs)
        trim(nowMs)
    }

    fun trim(nowMs: Long) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".feed") }.orEmpty()
        val gone = CachePolicy.evict(files.map { CacheEntry(it.name, it.length(), it.lastModified()) }, totalBytes, maxAgeMs, nowMs).toSet()
        files.filter { it.name in gone }.forEach { it.delete() }
    }

    /** One file name a conversation, from its address and subagent; no path characters reach the disk. */
    private fun fileOf(key: String): File {
        return File(dir, sha256(key).take(32) + ".feed")
    }

    private companion object {
        // 2: unreadable lines are kept too. A file from 1 lacks them, so it goes and the machine sends them again.
        const val FORMAT = "sct-feed-2"

        fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/**
 * D148: the conversations' readers, kept for the app's life so a conversation comes back as it was — the [keep]
 * most recently opened in memory, and all that are on the screen; one pushed out, or one closed, is written to [disk] for after a restart.
 */
class FeedStore(
    private val scope: CoroutineScope,
    private val disk: FeedDisk?,
    private val keep: Int = 10,
    private val clock: () -> Long = System::currentTimeMillis,
    systems: SessionSystems = SessionSystems.KNOWN,
) {
    private val commands = TranscriptCommands(systems)
    private val feeds = LinkedHashMap<String, ConversationFeed>(16, 0.75f, true)

    /**
     * In how many places on the screen each one is read. On a desk that can be more than one: two workspaces show the same session, and of
     * the pane that goes and the one that comes neither knows of the other.
     */
    private val readers = mutableMapOf<ConversationFeed, Int>()

    @Synchronized
    fun get(address: String, agentId: String?, connection: suspend (host: String) -> SshConnection?): ConversationFeed {
        val key = keyOf(address, agentId)
        feeds[key]?.let { return it }
        val feed = ConversationFeed(address, connection, scope, agentId = agentId, preload = disk?.let { d -> { d.load(key, clock()) } }, commands = commands)
        feeds[key] = feed
        while (feeds.size > keep) {
            val (k, out) = feeds.entries.firstOrNull { it.value !in readers && it.value !== feed } ?: break
            feeds.remove(k)
            out.stop()
            write(k, out)
        }
        return feed
    }

    /** [feed] is on the screen in one place more, and the app in front: it is read until each of them has let it go ([release]). */
    fun follow(feed: ConversationFeed, connection: suspend (host: String) -> SshConnection?) {
        synchronized(this) { readers[feed] = (readers[feed] ?: 0) + 1 }
        feed.start(connection)
    }

    /** It left the screen there, or the app went to the background: with the last one it is no longer read, and kept on disk too. */
    fun release(feed: ConversationFeed, address: String, agentId: String?) {
        synchronized(this) {
            val left = (readers[feed] ?: 0) - 1
            if (left > 0) { readers[feed] = left; return }
            readers.remove(feed)
            feed.stop()
        }
        write(keyOf(address, agentId), feed)
    }

    private fun write(key: String, feed: ConversationFeed) {
        val d = disk ?: return
        scope.launch { feed.snapshot(d.perFeedBytes)?.let { d.save(key, it, clock()) } }
    }

    private fun keyOf(address: String, agentId: String?) = address + "#" + agentId.orEmpty()
}
