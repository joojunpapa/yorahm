package com.yorahm.core.system

import com.yorahm.core.hc.RemotePython
import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What every session system has to do for the helpers, asked of each in the same words (contract/cases.py in the test resources): of hc, by
 * what stands in for it and has its ways, and of a small one that can do less, so that the cases are known not to be about hc. Each thing
 * that they look at is a test.
 *
 * What has to wait by its nature, and hc itself, in a sandbox: SCT_LAB=1 ./gradlew :core:test --tests '*ContractTest*'. That takes some
 * minutes, bubblewrap, and an hc on this machine, whose sessions it does not touch.
 */
class ContractTest {
    private val lab = System.getenv("SCT_LAB") == "1"
    private val helpers = File(RemotePython::class.java.getResource("common.py")!!.toURI()).parentFile.parentFile
    private val cases = File(javaClass.getResource("/contract/cases.py")!!.toURI())

    /** The cases of a system that run at the same time, each lot on a machine of its own: they wait more than they work. */
    private val lots = mapOf(
        "hc's stand-in" to listOf("typing", "quiet 28", "keys 1 label", "limits 29", "record 3", "elsewhere 5", "windows gone", "7 36 helpers", "18 read words answers 6"),
        // The last lot hc does not have, because it tells what happens by a stream of its own.
        "a small system" to listOf("1 3 4 5 6 7 36 helpers elsewhere", "18 keys quiet gone", "2 stream 32"),
    )

    @TestFactory
    fun `what every session system does`(): List<DynamicTest> {
        if (!FakeHome.available) return emptyList()
        val runs = buildList {
            for (lot in lots.getValue("hc's stand-in")) add("hc's stand-in" to "cases.py $helpers fake $lot")
            for (lot in lots.getValue("a small system")) add("a small system" to "cases.py $helpers small $lot")
            if (lab) add("hc's stand-in, in its own time" to "cases.py $helpers fake lab")
            if (lab) add("hc" to "box.py $helpers lab")
        }
        val said = runs.parallelStream().map { (system, line) -> system to FakeHome().run("python3 -SEB ${cases.parent}/$line", seconds = 900).map { Json.parseToJsonElement(it).jsonObject } }.toList()
        fun all(of: String) = said.filter { (system, _) -> system == of }.flatMap { (_, lines) -> lines.lastOrNull()?.get("cases")?.jsonArray.orEmpty().map { it.jsonPrimitive.content } }.toSortedSet().toList()
        return said.flatMap { (system, lines) -> lines.filter { "case" in it }.map { looked(system, it) } } +
            // A run that breaks off has no last line, and a case that is in no lot would never be missed.
            said.map { (system, lines) -> DynamicTest.dynamicTest("$system - it came to its end") { assertTrue("cases" in lines.lastOrNull().orEmpty(), "${lines.lastOrNull()}") } } +
            lots.map { (system, its) -> DynamicTest.dynamicTest("$system - every case is in a lot, once") { assertEquals(all(system), its.flatMap { it.split(' ') }.sorted()) } }
    }

    private fun looked(system: String, line: JsonObject) = DynamicTest.dynamicTest("$system - ${line.text("case")}: ${line.text("what")}") {
        assertTrue(line.text("ok") == "true", "what was there: ${line.text("there")}")
    }

    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.content
}
