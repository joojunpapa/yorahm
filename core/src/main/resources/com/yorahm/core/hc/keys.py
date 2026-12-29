# Keys as they are: the pad under a terminal, and the app's own steps through a picker.
#
#   keys <terminal> <key>...
import re
import time


PICKER_HEADS = {"Select model", "Effort", "Switch Model", "Set Effort", "Switch model?"}
PICKER_FOOT = re.compile(r"Keyboard:.*enter Select|to use this session only|Enter to confirm.*Esc to cancel")


def picker_frame(shown):
    lines = [line.rstrip() for line in shown.split("\n")]
    start = max((i for i, line in enumerate(lines) if line.strip() in PICKER_HEADS), default=0)
    end = next((i + 1 for i in range(start + 1, len(lines)) if PICKER_FOOT.search(lines[i])), len(lines))
    return "\n".join(lines[start:end]).rstrip()


def picker_head(shown):
    """Which picker stands there, None where none does. Its words can go along with the cursor: Antigravity says what each effort is good for."""
    return next((line.strip() for line in reversed(shown.split("\n")) if line.strip() in PICKER_HEADS), None)


def keys(terminal, names):
    seen = settled(terminal, lambda: key_view(terminal))
    if seen is None:
        return
    before, now = seen
    expected = getattr(system, "key_target", {}).get("screen")
    if (now.get("state") != "live" or expected is not None
            and hashlib.sha256(picker_frame(before["text"]).encode("utf-8", "replace")).hexdigest() != expected):
        return emit(False, "changed")

    def same(fresh):
        shown, was = fresh[0]["text"], seen[0]["text"]
        # A key of the pad under the terminal itself, where the person sees what goes on, is meant for whatever that is.
        return key_stop(seen[1]) == key_stop(fresh[1]) and (picker_frame(shown) == picker_frame(was) if expected else picker_head(shown) == picker_head(was))
    if len(names) > 1 and names[-1] in ("enter", "s"):
        if not all(key in ("up", "down", "left", "right") for key in names[:-1]):
            return emit(False, "changed")
        if press(terminal, names[:-1], seen, same) is None:
            return
        # The last one picks what the others have come to: they have to be seen to arrive, which takes a small machine a moment.
        until = time.monotonic() + 3
        while True:
            moved = key_view(terminal)
            if moved is None:
                return
            if picker_frame(moved[0]["text"]) != picker_frame(before["text"]) or time.monotonic() >= until:
                break
            time.sleep(0.05)
        if (picker_frame(moved[0]["text"]) == picker_frame(before["text"]) or picker_head(moved[0]["text"]) != picker_head(before["text"])
                or key_owner(moved[1]) != key_owner(now) or key_stop(moved[1]) != key_stop(now) or key_talk(moved[1]) != key_talk(now)):
            return emit(False, "changed")
        seen, names = moved, names[-1:]
    reply = press(terminal, names, seen, same)
    if reply is not None:
        emit(True, hc=reply)


MODES.update({"keys": lambda args: hand(args[1], keys, args[2:])})
