package com.yorahm.watch

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The app's notification words as one language folder of its strings holds them (D161) — so these tests read what
 * the phone shows, in Korean (values-ko) and in English (values).
 */
object AppStrings {
    fun notificationWords(folder: String): NotificationWords {
        val s = read(File("../app/src/main/res/$folder/strings_notifications.xml"))
        return NotificationWords(
            linkDown = s.getValue("notify_link_down"), keepingWhy = s.getValue("notify_keeping_why"),
            working = s.getValue("notify_working"), waiting = s.getValue("notify_waiting"),
            keeping = s.getValue("notify_keeping"), linked = s.getValue("notify_linked"),
            waitingTitle = s.getValue("notify_waiting_title"), needsLook = s.getValue("notify_needs_look"),
            done = s.getValue("notify_done"), backgroundLeft = s.getValue("notify_background_left"),
            permission = s.getValue("notify_permission"), question = s.getValue("notify_question"),
        )
    }

    private fun read(file: File): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) }.associate { n ->
            n.attributes.getNamedItem("name").nodeValue to n.textContent.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
        }
    }
}
