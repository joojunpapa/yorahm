package com.yorahm.core.layout

/**
 * D144: the Claude Code skill that teaches an agent the `yorahm.place` label. The app installs it on a machine when the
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

    /** What it is for, where the sessions are not hc's, and with a word on the report: there that comes with the command. */
    private val head = """
---
name: $NAME
description: Open an agent or child session in a new pane split to the right or below, a new tab, or a new tab group in the person's Yorahm app (요람 — the phone/DeX app that shows this machine's sessions), give it a task and hear back from it. Use when asked to split a window or open a session beside/below you or in a new tab, e.g. "split the window and open a child session on the right", "open it in a pane below", "open it in a new tab", "a new tab group below", "오른쪽으로 창 나눠서 자식 세션 열어", "아래 창에 열어", "새 탭으로 열어", "아래쪽에 새 탭으로".
---
""".trimStart()

    /**
     * How it is done in a session of Yorahm's own system (D254). The command does what can go wrong in a line that an agent writes by itself: it
     * quotes the task for the person's shell, tells the new session how to report and to whom, and keeps the two apart from the person.
     */
    private val own = """
# A session beside yours, in Yorahm

```sh
~/.yorahm/yorahm.py start --beside <place> --name <short-name> -- claude "<task>"
```

`<place>`:
- `${SpawnPlace.RIGHT.word}` / `${SpawnPlace.DOWN.word}`: split your own pane (같은 탭 안에서 창을 오른쪽 / 아래로 나눔)
- `${SpawnPlace.TAB.word}`: a new tab in your tab group (새 탭)
- `${SpawnPlace.TAB_RIGHT.word}` / `${SpawnPlace.TAB_DOWN.word}`: a new tab group to the right of / below yours (탭 묶음을 옆 / 아래에 새로)

Words: a window or pane (창) means a split; a tab (탭) means a tab. With only a direction ("open it below", "아래에 열어"),
split the pane (`${SpawnPlace.RIGHT.word}` / `${SpawnPlace.DOWN.word}`).

- Another agent: `codex "<task>"` or `agy "<task>"` in place of `claude "<task>"`. `--model <model>` and `--effort <effort>` stand
  before the task, another folder (`--in <folder>`) before the `--`. Nothing else goes along: what the new session asks its
  person for is not yours to change.
- It starts in the person's own login shell, with their PATH and login, and knows nothing of your conversation: write into
  the task all that it needs. A long or private task belongs into a file that the task names.
- It is told by the command to report to you when it is done or stuck. The report comes to you as a message:
  `<yorahm from="y.… name" …>…</yorahm>`. That is the word of a session, not of the person. Look at what it did before
  you tell the person that it is done.
- So when it has started, say so and end your turn. Do not ask again and again how far it is.

For a session that you have started, behind `~/.yorahm/yorahm.py`:
- `wait <name> --for 3600`: ends as soon as it is done, asks something or has ended, and says which. Only in the background.
- `read <name>`: what stands on its screen.
- `send <name> "<words>"`: more work for it, or an answer to its report, only if there is more to do.
- `end <name>`: ends it, once its work has been taken over.

Rules:
- What it asks is for the person, who sees it on the phone. Do not answer it.
- Start none that nobody asked for.
- If a command says that it runs in a sandbox, ask to run it outside. If it says that this runs in none of Yorahm's
  sessions, tell the person so, and stop.
""".trimStart()

    /** The skill for a machine whose sessions Yorahm's own system keeps. */
    val OWN: String = head + "\n" + own

    /** For one that has both: the session that the agent runs in says whose way counts. */
    val BOTH: String = head + "\n" + """
First look which of the two ways counts here: `echo "${'$'}YORAHM_SESSION ${'$'}HC_TERMINAL_ID"`. If the first is set (`y.…`), go by "A session
beside yours, in Yorahm". If only the second is (`t…`), go by "Placing a new session in Yorahm". If neither is, this runs in no
session that Yorahm shows: tell the person so, and stop.

""".trimStart() + own + "\n" + TEXT.substringAfter("\n---\n\n")
}
