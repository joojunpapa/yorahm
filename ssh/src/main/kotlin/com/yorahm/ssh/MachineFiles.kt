package com.yorahm.ssh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

/**
 * [Machines] as files in [dir]: hosts.json, and known_hosts beside it. Up to 0.2.x a machine had one address in hosts.json, and its key was a
 * line of known_hosts under that address. Those files are read as they are, so nobody has to pair again, and what is written now can still be
 * read by such a version: the first address in the old fields, and its lines in known_hosts.
 */
class MachineFiles(private val dir: File) {
    private val hosts get() = File(dir, HOSTS)
    private val known get() = File(dir, KNOWN)

    /** Nothing is written here, so an older version put back finds its files as it left them. Files that cannot be read are no machines. */
    fun read(): Machines {
        val json = parse(hosts.takeIf { it.isFile }?.readText() ?: return Machines()) ?: return Machines()
        val lines by lazy { known.takeIf { it.isFile }?.readText().orEmpty() }
        val list = json.getValue("hosts").jsonArray.mapNotNull { machine(it) { address -> keysAt(address, lines) } }
        return Machines.of(list, (json["backgroundHost"] as? JsonPrimitive)?.contentOrNull)
    }

    fun write(machines: Machines) {
        // The app can be killed while it writes, so each file is replaced whole. hosts.json first: it is all that this version reads.
        if (hosts.isFile && parse(hosts.readText()) == null) hosts.renameTo(File(dir, "$HOSTS.bad"))
        replaceWhole(hosts, json(machines).toString().toByteArray())
        replaceWhole(known, knownHosts(machines).toByteArray())
    }

    companion object {
        private const val HOSTS = "hosts.json"
        private const val KNOWN = "known_hosts"

        private fun parse(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text).jsonObject.also { it.getValue("hosts").jsonArray } }.getOrNull()

        private fun json(machines: Machines) = buildJsonObject {
            putJsonArray("hosts") {
                for (m in machines.list) addJsonObject {
                    val first = m.addresses.first()
                    put("name", m.name)
                    put("user", m.user)
                    put("address", first.host)
                    put("port", first.port)
                    // Always, also when there is none: only an entry without the field is an old one and gets its key from known_hosts.
                    putJsonArray("hostKeys") { m.hostKeys.forEach { add(it.toString()) } }
                    putJsonArray("addresses") { m.addresses.forEach { add(it.toString()) } }
                }
            }
            put("backgroundHost", machines.backgroundHost)
        }

        /** One entry, or null when it is not even a machine. [oldKeys] = the keys that 0.2.x trusted at an address. */
        private fun machine(e: JsonElement, oldKeys: (Address) -> List<HostKey>): SshHost? {
            val o = e as? JsonObject ?: return null
            fun text(field: String) = runCatching { o[field]?.jsonPrimitive?.contentOrNull }.getOrNull()
            val name = text("name") ?: return null
            val port = runCatching { o["port"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: Address.SSH_PORT
            val listed = runCatching { o["addresses"]?.jsonArray?.map { it.jsonPrimitive.content } }.getOrNull()
            // 0.2.x saved whatever was typed. What is no address stays as it is, for the person to see and put right; nothing is dialled for it.
            val addresses = listed?.flatMap { orAsTyped(it, Address.SSH_PORT) }?.ifEmpty { null } ?: orAsTyped(text("address") ?: return null, port)
            val keys = runCatching { o["hostKeys"]?.jsonArray?.mapNotNull { HostKey.of(it.jsonPrimitive.content) } }.getOrNull()
            return SshHost(name, addresses, text("user").orEmpty(), keys ?: oldKeys(addresses.first()))
        }

        private fun orAsTyped(text: String, port: Int): List<Address> =
            runCatching { Addresses.read(text).map { if (it.port == Address.SSH_PORT) it.copy(port = port) else it } }.getOrElse { listOf(Address(text, port)) }

        /**
         * The keys that known_hosts has for exactly this address and port. A machine may have keys of several types. Two of one type were never
         * written by the app, and one of them belongs to something else: then none counts, and the fingerprint has to be checked.
         */
        internal fun keysAt(address: Address, knownHosts: String): List<HostKey> {
            val label = label(address)
            val keys = knownHosts.lineSequence().map { it.trim().split(Regex("\\s+")) }
                .filter { it.size >= 3 && it[0].equals(label, ignoreCase = true) }
                .mapNotNull { HostKey.of("${it[1]} ${it[2]}") }.distinct().toList()
            return keys.takeIf { all -> all.distinctBy { it.type }.size == all.size }.orEmpty()
        }

        private fun label(a: Address) = if (a.port == Address.SSH_PORT) a.host else "[${a.host}]:${a.port}"

        /** For 0.2.x: a line for each key of each machine, under its first address. One that two machines with different keys share speaks for neither. */
        private fun knownHosts(machines: Machines): String =
            machines.list.filter { it.hostKeys.isNotEmpty() && it.addresses.first().kind != Address.Kind.NEVER }
                .groupBy({ label(it.addresses.first()) }, { it.hostKeys.toSet() })
                .filterValues { it.distinct().size == 1 }
                .flatMap { (label, keys) -> keys.first().map { "$label $it\n" } }.joinToString("")

        /** Machines whose keys are only in a known_hosts file, by their first address: a pairing config read on the PC (the live tests). */
        fun withKeys(list: List<SshHost>, knownHosts: String): List<SshHost> = list.map { it.copy(hostKeys = keysAt(it.addresses.first(), knownHosts)) }
    }
}
