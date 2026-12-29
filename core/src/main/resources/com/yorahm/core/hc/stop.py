# Stopping what an agent does. Claude Code puts the stopped prompt back in the input box, and the next message would be appended to it (measured):
# if that was empty it is emptied with <clear> × ctrl+u.
#
#   stop <terminal> <clear>
import time


def stop_box(view):
    """None where Esc would go to a menu, a question, shell mode or anything else than an agent's prompt."""
    screen, now = view
    shown, agent = screen["text"], agent_of(now)
    if agent == "claude":
        lines = screen_lines(shown)
        box = input_box(lines)
        if box and not menu_open(shown) and not claude_waits(now) and not lines[box[0] + 1].startswith("!"):
            # Faint borders vanish from solid too; locate the box on the actual screen.
            words = screen_lines(screen.get("solid", shown))[box[0] + 1:box[1]]
            return " ".join(words).lstrip("❯").strip()
    elif agent in ("codex", "agy"):
        front = Front(agent, shown, now)
        if front.takes and not front.shell and not front.asked:
            return (front.box or "").strip()


def empty_at_stop(terminal, view, words):
    if not words or "solid" in view[0]:
        return not words
    if agent_of(view[1]) != "claude":
        return False
    read_style = getattr(system, "read_with_style", None)
    if read_style is None:
        return False
    shown, ok = tried(read_style, terminal, 0.5)
    if not ok:
        return False
    plain = dict(shown)
    plain.pop("solid", None)
    return stop_box((plain, view[1])) == words and stop_box((shown, view[1])) == ""


def clear_returned(terminal, clear, after, returned):
    # A human key after Escape puts the terminal back inside the adapter's quiet period.
    previous = system.TYPE
    try:
        system.TYPE = min(previous, 0.5)
        if not quiet(terminal)[1]:
            return
    finally:
        system.TYPE = previous

    def same(fresh):
        return key_stop(after[1]) == key_stop(fresh[1]) and stop_box(fresh) == returned

    press(terminal, ["ctrl+u"] * clear, after, same, wait=False, report=False)


def works(now):
    return (now.get("status") or {}).get("state") == "working"


def stop(terminal, clear):
    with held(terminal) as free:
        if not free:
            return emit(False, "busy")
        before = settled(terminal, lambda: key_view(terminal))
        if before is None:
            return
        owner, talk = key_owner(before[1]), key_talk(before[1])
        words = stop_box(before)
        if words is None or not works(before[1]):
            return emit(False, "changed")
        empty = empty_at_stop(terminal, before, words)
        reply = press(terminal, ["esc"], before, lambda fresh: works(fresh[1]) and stop_box(fresh) == words)
        if reply is None:
            return
    # Whoever taps something else meanwhile does not wait for an agent that takes long to stop.
    deadline, stopped, rested = time.monotonic() + 10, "unknown", False
    while time.monotonic() < deadline:
        allowance, previous = max(0.001, (deadline - time.monotonic()) / 2), system.LOOK
        try:
            system.LOOK = min(previous, allowance)
            after = key_view(terminal, report=False)
        except NoAnswer:
            break
        finally:
            system.LOOK = previous
        if after is None:
            break
        now = after[1]
        if key_owner(now) != owner or key_talk(now) != talk:
            break
        if (now.get("status") or {}).get("state") in ("idle", "done"):
            stopped = True
            returned = stop_box(after)
            if not (empty and clear):
                break
            if returned:
                with held(terminal) as free:
                    if free:
                        clear_returned(terminal, clear, after, returned)
                break
            # The idle report can arrive just before the old prompt is drawn again.
            deadline = min(deadline, time.monotonic() + 0.5) if not rested else deadline
            rested = True
        if (now.get("status") or {}).get("state") == "blocked":
            break
        time.sleep(0.05)
    emit(True, hc=reply, stopped=stopped)


MODES.update({"stop": lambda args: stop(args[1], int(args[2]))})
