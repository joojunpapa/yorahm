package com.yorahm.core.layout

/**
 * D144: the Claude Code skill that teaches an agent the `sct.place` label. The app installs it on a machine when the
 * person asks (~/.claude/skills/yorahm-window/SKILL.md; sct-window until 2026-12-18, D244) and can take it off again. Tried on a dummy session before it was
 * built (2026-12-03): Haiku and Opus both loaded it for "split the window to the right and open a child session …"
 * and "in a new tab below the current one …" (asked in Korean) and labelled the child right / tab-down; a template in
 * hc's folder was never looked at. Through a shell because hc starts programs without the login shell's setup: a bare
 * `claude` came up "Not logged in" (2026-11-25, again 2026-12-03), one through `bash -ic` logged in on the
 * subscription (week N%).
 * The person's own shell, login and interactive, as herdr-app launches agents (its remote_shell.rs: `$SHELL -lic`):
 * not only for a token in .bashrc — a browser login keeps its credentials in a file any shell finds.
 */
object SpawnSkill {
    const val NAME = "yorahm-window"

    val TEXT: String = """
---
name: $NAME
description: Open an agent or child session in a new pane split to the right or below, a new tab, or a new tab group in the person's Yorahm app (요람 — the phone/DeX app that shows hc terminals). Use when asked to split a window or open a session beside/below you or in a new tab, e.g. "split the window and open a child session on the right", "open it in a pane below", "open it in a new tab", "a new tab group below", "오른쪽으로 창 나눠서 자식 세션 열어", "아래 창에 열어", "새 탭으로 열어", "아래쪽에 새 탭으로".
---

# Placing a new session in Yorahm

Yorahm draws hc terminals in panes, tabs and tab groups. It cannot be driven by a command; it reads a
label. Start the session with hc as usual and add one placement label. Yorahm puts the new session next
to the session that started it (its parent).

First note your own address: `echo "${'$'}(hostname)/${'$'}HC_TERMINAL_ID"`. Then start the agent through the
person's own shell as a login, interactive shell — the way Herdr starts agents — so it gets their PATH and login
setup (hc itself may start programs with a bare environment: an agent can come up "Not logged in", hooks without
node):

```sh
hc run --bg --name <short-name> --label ${SpawnPlace.LABEL}=<place> "${'$'}SHELL" -lic '<agent> "<task>. Report with hc send <your address> when done or stuck."'
```

Write your address into the task as it is (for example `desk/t11`), not as a variable: inside the child the
variable is the child's own address.

`<place>`:
- `${SpawnPlace.RIGHT.word}` / `${SpawnPlace.DOWN.word}`: split your own pane (같은 탭 안에서 창을 오른쪽 / 아래로 나눔)
- `${SpawnPlace.TAB.word}`: a new tab in your tab group (새 탭)
- `${SpawnPlace.TAB_RIGHT.word}` / `${SpawnPlace.TAB_DOWN.word}`: a new tab group to the right of / below yours (탭 묶음을 옆 / 아래에 새로)

Words: a window or pane (창) means a split; a tab (탭) means a tab. With only a direction ("open it below", "아래에 열어"),
split the pane (`${SpawnPlace.RIGHT.word}` / `${SpawnPlace.DOWN.word}`).

Rules:
- Keep the parent: never pass `--no-parent`. Yorahm finds the place from the parent.
- Start it on this machine (no `--on`).
- Put the task in the run line (a send to a booting agent can be dropped), as `hc --skill` says.
- The label only places it; everything else about running agents is in `hc --skill`.
""".trimStart()
}
