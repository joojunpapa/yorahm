# Claude Code: whether what is typed there goes into its input box. A dialog, a menu or another view of its has the keys else, in place of that box or
# under it (agent_box.py has the same for Codex and Antigravity). Behind claude_home.py and claude_screen.py.
import re

# The hints under a Claude Code menu or dialog waiting for keys — same as QuestionScreen.MENU_FOOTER in the app (a core
# test compares them). 2.1.337 writes 「Esc to cancel」, 2.1.352 「esc to cancel」. 「esc to interrupt」 is the working
# line, and a narrow terminal cuts it to 「esc to inter…」. Two are no menus but views that have the keys: in the list of
# agents (← on an empty box, 「enter to return」 or 「open」) words start another session, over the transcript (ctrl+o,
# 「Showing detailed transcript」) they are lost (measured).
MENU_FOOTER = re.compile(r"[Ee]sc to (?!i)[a-z]|[Ee]nter to (select|confirm|save|submit|return|open)"
                         r"|to use this session only|Showing detailed")


def menu_open(screen):
    """A Claude Code menu or dialog waits for keys, or a view that is no conversation has them. The hints are read as one
    line, a narrow terminal wraps them, and never out of the input box: a suggested prompt can say 「esc to close」. A menu
    taller than the terminal has no hints (/config at 45 columns), but the 「▔▔▔」 rule it hangs from."""
    lines = screen_lines(screen)
    box = input_box(lines)
    last = [i for i, line in enumerate(lines) if line.strip()][-4:]
    hints = " ".join(lines[i].strip() for i in last if not (box and box[0] <= i <= box[1]))
    return bool(MENU_FOOTER.search(hints)) or (not box and any(MENU_RULE.match(line) for line in lines))


def claude_waits(now):
    """Claude Code's own word: its file says waiting while any dialog or menu is open (measured 2026-12-23 on 2.1.337 to
    2.1.355). False when there is no such file (the folder-trust prompt), when it is another process's (pids are reused),
    or when it says anything else."""
    session = session_of((now.get("foreground") or {}).get("pid"), bool(now.get("status")))
    return bool(session) and session.get("status") == "waiting"
