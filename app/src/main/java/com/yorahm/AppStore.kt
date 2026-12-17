package com.yorahm

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.yorahm.ui.UsageDisplay
import com.yorahm.core.hc.LaunchSpec
import com.yorahm.ssh.HostKey
import com.yorahm.ssh.KeySeal
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshHost
import com.yorahm.ssh.SshKeys
import com.yorahm.watch.Toggles
import com.yorahm.watch.WatchConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Settings and connection setup, all inside the app's private storage (backups and device transfer are off — D87).
 * files/ssh/hosts.json machines · id.sealed the SSH private key sealed with an Android Keystore key · id.pub the
 * authorized_keys line · known_hosts host keys a person confirmed.
 */
class AppStore(context: Context) {
    private val prefs = context.getSharedPreferences("sct", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "ssh").apply { mkdirs() }
    private val seal = KeySeal(::sealKey)

    class Setup(val config: WatchConfig, val credentials: SshCredentials)
    data class Hosts(val list: List<SshHost>, val backgroundHost: String)

    fun setup(): Setup? {
        val hosts = hosts().takeIf { it.list.isNotEmpty() } ?: return null
        val key = privateKey() ?: return null
        val known = File(dir, "known_hosts")
        if (hosts.list.any { !knows(it) }) return null
        val config = WatchConfig(hosts.list, hosts.backgroundHost, keepAliveSec = 60, workingInBackground = toggles().showWorking)
        return Setup(config, SshCredentials(key, known))
    }

    /** D241: what the running watch is built from, to tell whether Apply must reconnect. */
    fun watchInputs(): com.yorahm.watch.WatchInputs? =
        setup()?.let { com.yorahm.watch.WatchInputs(it.config, it.credentials.privateKey, toggles()) }

    // ── machines ──────────────────────────────────────────────────────────────────────────────────────────────
    fun hosts(): Hosts {
        val f = File(dir, "hosts.json").takeIf { it.isFile } ?: return Hosts(emptyList(), "")
        val json = JSONObject(f.readText())
        val a = json.getJSONArray("hosts")
        val list = (0 until a.length()).map { i -> a.getJSONObject(i).run { SshHost(getString("name"), getString("address"), getString("user"), optInt("port", 22)) } }
        // D171: the machine picked for the background, or the first one when none is picked or the picked one is gone.
        val picked = json.optString("backgroundHost").takeIf { name -> list.any { it.name == name } }
        return Hosts(list, picked ?: list.firstOrNull()?.name.orEmpty())
    }

    fun setHosts(h: Hosts) {
        val a = JSONArray().apply { h.list.forEach { put(JSONObject().put("name", it.name).put("address", it.address).put("user", it.user)) } }
        File(dir, "hosts.json").writeText(JSONObject().put("hosts", a).put("backgroundHost", h.backgroundHost).toString())
    }

    // ── SSH key (D87) ─────────────────────────────────────────────────────────────────────────────────────────
    fun publicLine(): String? = File(dir, "id.pub").takeIf { it.isFile }?.readText()?.trim()

    /** Makes the phone's key. Only the public line ever leaves the app (shown for copying to authorized_keys). */
    fun generateKey(): String {
        val pair = SshKeys.generate("sct-${Build.MODEL.replace(' ', '_')}-${LocalDate.now()}")
        File(dir, "id.sealed").writeBytes(seal.seal(pair.privateOpenSsh.toByteArray()))
        File(dir, "id.pub").writeText(pair.publicLine + "\n")
        return pair.publicLine
    }

    private fun privateKey(): String? {
        migratePlainKey()
        val f = File(dir, "id.sealed").takeIf { it.isFile } ?: return null
        return String(seal.open(f.readBytes()))
    }

    /** A key put in by hand for testing (files/ssh/id, plain text) is sealed on first sight and the plain copy deleted. */
    private fun migratePlainKey() {
        val plain = File(dir, "id").takeIf { it.isFile } ?: return
        File(dir, "id.sealed").writeBytes(seal.seal(plain.readBytes()))
        plain.delete()
    }

    private fun sealKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(SEAL_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(SEAL_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    // ── host keys (D87: a person compares the fingerprint with the PC's known_hosts first) ───────────────────
    fun knows(host: SshHost): Boolean = File(dir, "known_hosts").takeIf { it.isFile }?.readLines()
        ?.any { it.startsWith(host.address + " ") || it.startsWith("[${host.address}]:${host.port} ") } == true

    fun trust(key: HostKey) {
        File(dir, "known_hosts").appendText(key.knownHostsLine() + "\n")
    }

    // ── switches (D55·D56) ────────────────────────────────────────────────────────────────────────────────────
    /** D95: the battery hint at most once a day; true (and remembered) when it may show now. */
    fun batteryHintDue(nowMs: Long): Boolean {
        if (nowMs - prefs.getLong("batteryHintAt", 0) < 24 * 3_600_000L) return false
        prefs.edit { putLong("batteryHintAt", nowMs) }
        return true
    }

    /** A named set of new-agent choices (D101), e.g. 「planner」. */
    data class Preset(val name: String, val spec: LaunchSpec)

    /**
     * The last new-agent choices, so the window opens where it was left (D101). The first time: plain claude — a
     * channel plugin is one the person has to have installed (D197).
     */
    fun lastLaunch(): LaunchSpec = prefs.getString("lastLaunch", null)?.let { runCatching { spec(JSONObject(it)) }.getOrNull() } ?: LaunchSpec()

    /** Command names used before (claude-sp …), most recent first; claude is always there. */
    fun commandNames(): List<String> = (listOf("claude") + jsonList("commandNames")).distinct()

    fun presets(): List<Preset> = prefs.getString("presets", null)?.let { raw ->
        val a = JSONArray(raw)
        (0 until a.length()).mapNotNull { i -> runCatching { a.getJSONObject(i).let { Preset(it.getString("name"), spec(it.getJSONObject("spec"))) } }.getOrNull() }
    }.orEmpty()

    fun rememberLaunch(spec: LaunchSpec) = prefs.edit {
        putString("lastLaunch", json(spec).toString())
        putString("commandNames", JSONArray((listOf(spec.command) + jsonList("commandNames")).distinct().take(10)).toString())
    }

    internal fun codexLaunch(address: String): CodexLaunch? = prefs.getString("codexLaunch/$address", null)?.let { raw ->
        runCatching {
            val entry = JSONObject(raw)
            CodexLaunch(entry.getString("command"), entry.getString("ticket"), entry.getLong("startedAt"))
        }.getOrNull()?.takeUnless { System.currentTimeMillis() - it.startedAt > CODEX_LAUNCH_TTL_MS }
    }

    internal fun saveCodexLaunch(address: String, launch: CodexLaunch?) = prefs.edit {
        val key = "codexLaunch/$address"
        if (launch == null) remove(key)
        else {
            for (entry in prefs.all.keys.filter { it.startsWith("codexLaunch/") }) {
                if (codexLaunch(entry.substringAfter('/')) == null) remove(entry)
            }
            putString(key, JSONObject().put("command", launch.command).put("ticket", launch.ticket)
                .put("startedAt", launch.startedAt).toString())
        }
    }

    internal fun agyLaunch(address: String): AgyLaunch? = prefs.getString("agyLaunch/$address", null)?.let { raw ->
        runCatching {
            val entry = JSONObject(raw)
            AgyLaunch(entry.getString("command"), entry.getString("ticket"), entry.getLong("startedAt"))
        }.getOrNull()?.takeUnless { System.currentTimeMillis() - it.startedAt > CODEX_LAUNCH_TTL_MS }
    }

    internal fun saveAgyLaunch(address: String, launch: AgyLaunch?) = prefs.edit {
        val key = "agyLaunch/$address"
        if (launch == null) remove(key)
        else {
            for (entry in prefs.all.keys.filter { it.startsWith("agyLaunch/") }) {
                if (agyLaunch(entry.substringAfter('/')) == null) remove(entry)
            }
            putString(key, JSONObject().put("command", launch.command).put("ticket", launch.ticket)
                .put("startedAt", launch.startedAt).toString())
        }
    }

    fun savePreset(preset: Preset) {
        val kept = presets().filter { it.name != preset.name } + preset
        prefs.edit { putString("presets", JSONArray(kept.map { JSONObject().put("name", it.name).put("spec", json(it.spec)) }).toString()) }
    }

    /** D12: the theme picked in the settings; cream until one is picked — the app's own colour (D165). */
    fun theme(): com.yorahm.ui.ThemeChoice =
        prefs.getString("theme", null)?.let { OLD_THEMES[it] ?: it }?.let { runCatching { com.yorahm.ui.ThemeChoice.valueOf(it) }.getOrNull() } ?: com.yorahm.ui.ThemeChoice.CREAM

    fun setTheme(choice: com.yorahm.ui.ThemeChoice) = prefs.edit { putString("theme", choice.name) }

    var usageDisplay by mutableStateOf(
        UsageDisplay.entries.firstOrNull { it.name == prefs.getString("usageDisplay", null) } ?: UsageDisplay.USED,
    )
        private set

    fun saveUsageDisplay(display: UsageDisplay) {
        usageDisplay = display
        prefs.edit { putString("usageDisplay", display.name) }
    }

    /** D239: single-line last-reply preview for done sessions in the list (default on). */
    var donePreview by mutableStateOf(prefs.getBoolean("donePreview", true))
        private set

    fun saveDonePreview(enabled: Boolean) {
        donePreview = enabled
        prefs.edit { putBoolean("donePreview", enabled) }
    }

    /** D131·D33: the wide screen's panes and tabs, per workspace — restored when the app opens again (D34). */
    fun workspaces(): com.yorahm.core.layout.Workspaces =
        com.yorahm.core.layout.Workspaces.decode(prefs.getString("workspaces", null))

    fun saveWorkspaces(w: com.yorahm.core.layout.Workspaces) = prefs.edit { putString("workspaces", w.encode()) }

    /** D126: the base folders new sessions on [host] are made under; empty = guessed there from its sessions. */
    fun baseFolders(host: String): List<String> = jsonList("bases.$host")

    fun setBaseFolders(host: String, folders: List<String>) =
        prefs.edit { putString("bases.$host", JSONArray(folders.filter { it.startsWith("/") }.distinct()).toString()) }

    /** D144: sessions already put beside their parent, so a reconnect or a restart does not move them again. */
    fun placedChildren(): Set<String> = jsonList("placedChildren").toSet()

    fun setPlacedChildren(addresses: Set<String>) = prefs.edit { putString("placedChildren", JSONArray(addresses.sorted()).toString()) }

    private fun jsonList(key: String): List<String> =
        prefs.getString(key, null)?.let { raw -> JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } }.orEmpty()

    private fun json(s: LaunchSpec) = JSONObject().put("command", s.command).put("model", s.model).put("effort", s.effort)
        .put("permissionMode", s.permissionMode).put("mcpConfigs", JSONArray(s.mcpConfigs)).put("telegram", s.telegram).put("agent", s.agent).put("extra", s.extra)

    private fun spec(o: JSONObject) = LaunchSpec(
        command = o.optString("command", "claude"), model = o.optString("model").ifEmpty { null }, effort = o.optString("effort").ifEmpty { null },
        permissionMode = o.optString("permissionMode").ifEmpty { null },
        mcpConfigs = o.optJSONArray("mcpConfigs")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        telegram = o.optBoolean("telegram", false), agent = o.optString("agent").ifEmpty { null }, extra = o.optString("extra"),
    )

    fun toggles(): Toggles {
        val d = Toggles()
        return Toggles(prefs.getBoolean("backgroundWatch", d.backgroundWatch), prefs.getBoolean("showWorking", d.showWorking))
    }

    fun setToggles(t: Toggles) {
        prefs.edit { putBoolean("backgroundWatch", t.backgroundWatch).putBoolean("showWorking", t.showWorking) }
    }

    private companion object {
        const val CODEX_LAUNCH_TTL_MS = 24 * 60 * 60 * 1_000L
        const val SEAL_ALIAS = "sct-ssh-seal"

        // A renamed theme keeps the person's pick: beige became cream (2026-12-04).
        val OLD_THEMES = mapOf("BEIGE" to "CREAM")
    }
}
