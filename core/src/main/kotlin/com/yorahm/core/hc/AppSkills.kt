package com.yorahm.core.hc

import com.yorahm.core.layout.SpawnSkill
import com.yorahm.core.transcript.FilePaths

/**
 * D144 · D159: the Claude Code skills the app puts on a machine when the person presses (settings 5), together — one
 * button, one call. The names must equal machine.py SKILL_NAMES, the only folders it writes or removes (ActionsTest).
 * The texts name the app by its release name, Yorahm (D3 — its Korean name on a phone set to Korean): renamed, these change with it.
 * D244: the skills' own names took it too (they sit in the person's ~/.claude/skills) — sct-window and sct-files
 * until 2026-12-18; installing takes the old folders away, so the two never run side by side.
 */
object AppSkills {
    /** For a machine whose sessions hc keeps. */
    val ALL: Map<String, String> = linkedMapOf(SpawnSkill.NAME to SpawnSkill.TEXT, FilesSkill.NAME to FilesSkill.TEXT)

    /**
     * Those for a machine by what keeps its sessions: [hc], [own] = Yorahm's own system (D254). An agent opens another one beside itself in the
     * way of the system that it runs in, and where there are both it has to find out which that is.
     */
    fun of(hc: Boolean, own: Boolean): Map<String, String> = when {
        !own -> ALL
        hc -> ALL + (SpawnSkill.NAME to SpawnSkill.BOTH) + (FilesSkill.NAME to FilesSkill.ANYWHERE)
        else -> ALL + (SpawnSkill.NAME to SpawnSkill.OWN) + (FilesSkill.NAME to FilesSkill.ANYWHERE)
    }
}

/**
 * D159: show the person a picture or file by naming its path in the answer — the app draws it as a card (D14·D112)
 * and opens it inside (D147). Agents sent pictures over Telegram until told (2026-12-04): nothing told them the
 * conversation screen shows files.
 */
object FilesSkill {
    const val NAME = "yorahm-share"

    val TEXT: String = """
---
name: $NAME
description: Show the person a picture, screenshot or file in their Yorahm app (요람 — the phone/DeX app that shows hc terminals) by writing its absolute path in your answer. Use when asked in the terminal to send or show a photo, screenshot, image or file, e.g. "take a photo and send it", "show me a screenshot", "send me that file", "사진 찍어서 보내줘", "스크린샷 보여줘", "그 파일 보내줘".
---

# Showing a file in Yorahm

Yorahm shows the files an answer names. Write the file's absolute path (or `~/…`) in your reply and it appears under
the answer as a card: a picture shows a thumbnail and opens inside the app; another file can be fetched and opened.
Nothing to upload or attach.

- The file must be on this machine, the one this session runs on: Yorahm fetches it over SSH.
- A full path with the extension, e.g. `/home/me/shots/settings.png`. At most ${FilePaths.MAX_IN_TEXT} per answer — more are not shown.
- Put it where it stays a while (not a folder cleared on restart) if the person may open it later.
- Only for requests typed in the terminal. A request that came through another channel (e.g. Telegram) is answered
  there, as that channel's tools say.
""".trimStart()
    /** The same where the sessions are not hc's. */
    val ANYWHERE: String = TEXT.replace("app that shows hc terminals", "app that shows this machine's sessions")
}
