package com.yorahm.core.hc

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Every word of the session contract (sections 2 and 5) has a sentence of its own in both languages (D264 step 12). */
class ActionMessageTest {
    private val root: File by lazy {
        var dir = File(javaClass.getResource("replies.py")!!.toURI()).parentFile
        while (dir != null && !File(dir, "app/src/main/res/values/strings_conversation.xml").isFile) dir = dir.parentFile
        checkNotNull(dir) { "repo root not found" }
    }

    private fun strings(rel: String): Map<String, String> =
        Regex("""<string name="([^"]+)">([^<]+)</string>""").findAll(File(root, rel).readText())
            .associate { it.groupValues[1] to it.groupValues[2].trim() }

    @Test
    fun `every contract reason has a sentence in both languages and never falls through to Failed`() {
        val code = File(root, "app/src/main/java/com/yorahm/ui/ConversationInput.kt").readText()
        val body = code.substringAfter("fun actionMessage(context: android.content.Context, why: String?")
        val en = strings("app/src/main/res/values/strings_conversation.xml")
        val ko = strings("app/src/main/res/values-ko/strings_conversation.xml")

        val contractWords = listOf(
            "gone", "changed", "busy", "live", "exists", "no_folder", "not_here", "not_running", "cannot",
            "dialog", "draft", "program", "talk", "unknown", "input", "unconfirmed",
            "timeout", "output", "unavailable", "usage",
        )
        val mapped = Regex("""((?:"[^"]+"\s*,\s*)*"[^"]+")\s*->\s*context\.getString\(R\.string\.(\w+)""").findAll(body)
            .flatMap { m ->
                val res = m.groupValues[2]
                Regex(""""([^"]+)"""").findAll(m.groupValues[1]).map { it.groupValues[1] to res }
            }.toMap()

        for (word in contractWords) {
            val res = checkNotNull(mapped[word]) { "contract word '$word' is not mapped in actionMessage" }
            assertFalse(res == "why_failed_with", "'$word' must not fall back to why_failed_with")
            assertTrue(en[res]?.isNotBlank() == true, "missing English string $res for '$word'")
            assertTrue(ko[res]?.isNotBlank() == true, "missing Korean string $res for '$word'")
        }
        assertTrue("""why == "cannot" && !detail.isNullOrBlank() -> "${'$'}{context.getString(R.string.why_cannot)}\n${'$'}detail"""" in body, "cannot must show the adapter's message")
        assertTrue("""why?.startsWith("command-") == true -> context.getString(if (typed == false) R.string.why_no_command else R.string.why_command_unconfirmed)""" in body)
        assertTrue(en["why_command_unconfirmed"]?.isNotBlank() == true)
        assertTrue(ko["why_command_unconfirmed"]?.isNotBlank() == true)
        assertTrue("""if (left && why != "input-left")""" in body, "left must append why_input_left")
    }

    @Test
    fun `ActionResult parses message from top-level or nested error and left`() {
        val nested = ActionResult.parse("""{"sct":"done","ok":false,"why":"cannot","left":true,"hc":{"error":{"kind":"cannot","message":"several lines for a shell"}}}""")
        assertEquals(false, nested.ok)
        assertEquals("cannot", nested.why)
        assertEquals("several lines for a shell", nested.message)
        assertEquals(true, nested.left)

        val direct = ActionResult.parse("""{"sct":"done","ok":false,"why":"cannot","message":"in a sandbox"}""")
        assertEquals("in a sandbox", direct.message)
        assertEquals(false, direct.left)
    }
    @Test
    fun `launch commands distinguish not typed and not known from the same error`() {
        for ((wire, parsed) in listOf("true" to true, "false" to false, "\"unknown\"" to null)) {
            val result = ActionResult.parse("""{"ok":false,"why":"command-timeout","address":"t5","typed":$wire}""")
            assertEquals("t5", result.address)
            assertEquals(parsed, result.typed)
        }
    }

}
