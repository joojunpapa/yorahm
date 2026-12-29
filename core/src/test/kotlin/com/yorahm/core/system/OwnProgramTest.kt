package com.yorahm.core.system

import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The program of a session of Yorahm's own system, as the app puts it together: what it does (own/cases.py in the test resources), and what its
 * screen makes of what the real agents and ordinary programs write (own/screens.py). Each thing that they look at is a test.
 *
 * SCT_LAB=1 ./gradlew :core:test --tests '*OwnProgramTest*' has the screen judged by the real hc and tmux too, in a sandbox of bubblewrap's.
 */
class OwnProgramTest {
    private val cases = File(javaClass.getResource("/own/cases.py")!!.toURI()).parentFile

    /** They wait more than they work, so they run at the same time, each lot on a machine of its own. */
    private val lots = listOf(
        "cases.py" to "begin refused older traces sandbox accounts", "cases.py" to "questions label read", "cases.py" to "type words asks", "cases.py" to "marks paste", "cases.py" to "front note", "cases.py" to "beside", "cases.py" to "end cut-off",
        "cases.py" to "windows waits", "cases.py" to "slow-windows", "cases.py" to "renew renew-fails", "cases.py" to "handed-over later", "cases.py" to "faults", "cases.py" to "rest",
        "screens.py" to "table sizes looks windows widths recorded picture", "screens.py" to "random random-drawn worst",
    )

    @TestFactory
    fun `what a session does`(): List<DynamicTest> {
        if (!FakeHome.available) return emptyList()
        val lab = if (System.getenv("SCT_LAB") == "1") listOf("judged.py" to "") else emptyList()
        val said = (lots + lab).parallelStream().map { (script, lot) -> Triple(script, lot, run(script, lot)) }.toList()
        return said.flatMap { (_, _, lines) -> lines.filter { "case" in it }.map(::looked) } +
            // A run that breaks off has no last line, and a case that is in no lot would never be missed.
            said.map { (script, lot, lines) -> DynamicTest.dynamicTest("$script $lot - it came to its end") { assertTrue("cases" in lines.lastOrNull().orEmpty(), "${lines.lastOrNull()}") } } +
            said.filter { it.first != "judged.py" }.groupBy { it.first }.map { (script, runs) ->
                val all = runs.flatMap { (_, _, lines) -> lines.lastOrNull()?.get("cases")?.jsonArray.orEmpty().map { it.jsonPrimitive.content } }.toSortedSet().toList()
                DynamicTest.dynamicTest("$script - every case is in a lot, once") { assertEquals(all, runs.flatMap { it.second.split(' ') }.sorted()) }
            }
    }

    private fun run(script: String, lot: String): List<JsonObject> {
        val home = FakeHome()
        val program = home.file(".yorahm/yorahm.py", OwnProgram.text)
        for (file in listOf(program, program.parentFile)) Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rwx------"))
        return home.run("python3 -SEB $cases/$script $program $lot", seconds = 900).map { Json.parseToJsonElement(it).jsonObject }
    }

    private fun looked(line: JsonObject) = DynamicTest.dynamicTest("${line.text("case")}: ${line.text("what")}") {
        assertTrue(line.text("ok") == "true", "what was there: ${line.text("there")}")
    }

    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.content

    /**
     * The app tells by the number whether the file on a machine is an older one (own/setup.py). So once a number has gone out it stands for that file
     * for good: own/released.txt has a line for each, the number and the SHA-256 of its text. Whoever changes anything of the file after that, and
     * be it in one of the phone's helpers that it has in it, gives it a new number (VERSION in own/session.py).
     */
    @Test
    fun `a number that has gone out stands for the file that it went out with`() {
        val released = javaClass.getResource("/own/released.txt")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { it.substringBefore(' ') to it.substringAfter(' ') }
        val now = java.security.MessageDigest.getInstance("SHA-256").digest(OwnProgram.text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(released[OwnProgram.version] ?: now, now, "the file has changed since ${OwnProgram.version} went out: raise VERSION")
    }

    @Test
    fun `it begins with what it is and how it is started, for whoever finds it on a machine`() {
        val lines = OwnProgram.text.lines()
        assertEquals("#!/usr/bin/env python3", lines.first())
        assertTrue(lines[1].startsWith("# This file is Yorahm's."), lines[1])
        assertEquals(2, Regex("(?m)^(class Screen|class Session)[:(]").findAll(OwnProgram.text).count())
    }
}
