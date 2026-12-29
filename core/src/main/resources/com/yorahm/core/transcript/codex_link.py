# Which conversation a Codex on the shared server is in: the person says so with one tap (D201), because that Codex has no record open. Its
# status page is opened, the id read off it and kept as a label on the session, for that very process (codex.py locate).
import re
import subprocess
import time

# Codex's /status page has this over it and stands in place of the input box. Its foot is no sign of it: the narrower the terminal, the
# less it says.
STATUS_HEAD = ">_ Session status"
# A row of the page that someone has picked: 「› Session:  01…」, or the second line of one.
PICKED = re.compile(r"›(?:  | [^:]+:(?:  |$))")


def status_page(shown):
    """What the status page says, its blanks left out: a narrow terminal wraps it wherever a line ends, an id too. Nothing while it is not
    open: where the talk has such a page in it, the input box or a later message is under that."""
    lines = [line.rstrip() for line in shown.splitlines()]
    head = max((i for i, line in enumerate(lines) if line.strip().startswith(STATUS_HEAD)), default=len(lines))
    if any(line[:1] in ("›", "»", "!") and not PICKED.match(line) for line in lines[head:]):
        return ""
    return "".join("".join(lines[head:]).split())


def status_view(terminal, owner):
    """(its screen, its record) while the same Codex rests there, else None."""
    seen = key_view(terminal, report=False)
    if seen and key_owner(seen[1]) == owner and (seen[1].get("status") or {}).get("state") in ("idle", "done"):
        return seen


def box_of(screen):
    boxes = [line[1:].strip() for line in STARS.sub(" ", screen).splitlines() if line[:1] in ("›", "»")]
    # A choice in from the edge is a question in the middle of the terminal (「Enable full access?」), and takes the keys.
    return boxes[-1] if boxes and not re.search(r" › \d+\. ", screen) else None


def comes(terminal, owner, there):
    """What stands there as soon as it is [there], None if that takes too long or it is another's by now. One look without an answer is
    followed by the next. But the time that is up once is up for all, as somebody waits for this."""
    for _ in range(20):
        try:
            seen = status_view(terminal, owner)
            if seen is None or there(seen[0]["text"]):
                return seen
        except NoAnswer as trouble:
            if trouble.args[0] == "timeout":
                raise
        time.sleep(0.1)


def tell_link(why=None):
    return say({"ok": False, "why": why} if why else {"ok": True})


def link(terminal):
    state = state_of(terminal)
    program = program_of(state, "codex")
    if not program or (state.get("status") or {}).get("state") not in ("idle", "done"):
        return tell_link("codex-link-busy")
    pid, owner = program["pid"], key_owner(state)
    stamp = process_stamp(pid)
    if not system.quiet(terminal)[1]:
        return tell_link("codex-link-failed")
    view = status_view(terminal, owner)
    if view is None:
        return tell_link("codex-link-failed")
    is_open = bool(status_page(view[0]["text"]))
    if not is_open and box_of(view[0]["text"]) not in EMPTY_BOX:
        return tell_link("codex-link-busy")
    linked, typed = False, is_open

    def pressed(names, seen, now):
        return press(terminal, names, seen, lambda fresh: key_stop(fresh[1]) == key_stop(seen[1]) and now(fresh[0]["text"]) == now(seen[0]["text"]), report=False) is not None
    try:
        if not is_open:
            typed = True
            written = comes(terminal, owner, lambda shown: box_of(shown) == "/status") if pressed(list("/status"), view, box_of) else None
            if not written or not pressed(["enter"], written, box_of):
                return tell_link("codex-link-failed")
        for _ in range(4):
            seen = comes(terminal, owner, status_page)
            if not seen:
                break
            page = status_page(seen[0]["text"])
            matches = re.findall("Session:(" + THREAD_ID + ")", page)
            if len(matches) == 1:
                identity = matches[0]
                found = exact_rollout(home_of(pid), identity)
                if not found or found[1] != identity or key_owner(state_of(terminal)) != owner:
                    break
                label = stamp + ":" + identity
                system.label(terminal, LINK_LABEL, label)
                linked = (state_of(terminal).get("labels") or {}).get(LINK_LABEL) == label
                break
            if not pressed(["right"], seen, status_page):
                break
            comes(terminal, owner, lambda shown: status_page(shown) != page)
    finally:
        # A key may have arrived without its answer, and the page come up all the same. If another view has taken the screen, Escape would
        # act on the person's own work.
        try:
            last = comes(terminal, owner, status_page) if typed else None
            if last:
                pressed(["esc"], last, status_page)
        except NoAnswer:
            pass
    return tell_link(None if linked else "codex-link-failed")


def linking(terminal):
    try:
        system.LOOK = system.TYPE = 5
        hand(terminal, link)
    except (OSError, LookupError, TypeError, ValueError, subprocess.SubprocessError, NoAnswer):
        say({"ok": False, "why": "codex-link-failed"})


COMMANDS.update({"link": lambda args: linking(args[1])})
