# Answers and keys for what waits on a terminal of Claude Code's, a dialog or a menu: only while it is the one the phone shows.
#
#   menu_key <terminal> <dialog|-> <key>      the key pad over a menu, only while one is open — enter and space only over
#                                             the one the phone shows
#   permit <terminal> <turn> <b64 asked> <yes|no>
#                                             1 or esc in a permission dialog, only while hc says it is for <asked>; 1
#                                             only on a plain 「Yes」 (D253)
#   choose <terminal> <turn> <kind> <dialog> <key> <words row|-> [<b64 json typed> [<b64 asked>]]
#                                             a numbered choice, only while the terminal still shows the dialog the phone
#                                             does: <dialog> = what `read` gave with its screen, <words row> = the number
#                                             of its row for words of one's own; <typed> = the phone's own words in this
#                                             dialog, taken out of the input box again where a cancel puts them there;
#                                             <asked> = as for permit, a permission's own choices are for that one (D279)
#   answer <terminal> <turn> <kind> <dialog> <key> [<b64 json typed>]
#                                             esc and the key pad for a dialog, same guard as choose; never a number
#   answer_text <terminal> <turn> <kind> <dialog> <words row> <b64 text>
#                                             a dialog answered in the person's words (D173): the number of its row for
#                                             them, then the words pasted with Enter — same guard as choose
import json
import re
import time


def cursor(rows):
    """Which of the rows ❯ is on; None where they are no choices, or while the dialog does not take keys."""
    return next((i for i, row in enumerate(rows) if row[2]), None)


def open_dialog(terminal, turn, kind, asked=None):
    """(the screen, hc's record) with the dialog the phone answers: hc's turn and kind are the same, and what it asks in
    hc's words where the phone shows only those ([asked]) — a request of a helper (subagent) takes the place of another
    one within the same turn (measured). None once it has said why nothing may be pressed. Claude Code reports a dialog
    before it draws it (measured), so the screen is read first: hc's record is then never the older of the two."""
    screen, ok = system.read(terminal)
    if not ok:
        return emit(False, why(screen))
    now, ok = tried(system.get, terminal)
    status = (now.get("status") or {}) if ok else {}
    if not key_matches(now) or status.get("state") != "blocked" or str(now.get("turn")) != turn or (status.get("kind") or "-") != kind \
            or asked not in (None, status.get("msg")):
        return emit(False, "changed", hc={"state": status.get("state"), "turn": now.get("turn")})
    shown = screen["text"]
    if input_box(screen_lines(shown)):
        # Since 2.1.352 words unsent in the input box keep a dialog waiting under them — the box is on the screen only
        # then, up to 2.1.337 never (some 4,800 screens) — and a key goes into the words, or picks in the list of
        # suggestions they have open (D253). Empty, the dialog is about to come up.
        return emit(False, "draft" if box_words(shown) else "changed")
    return shown, now, screen


def amending(lines, rows):
    """Someone at the terminal is writing in a row of a permission dialog (Tab: 「Yes, and tell Claude what to do next」),
    where a number is typed, not pressed. Only the first and the last row open for words, and only the hints tell: with
    the cursor on such a row they offer 「tab to amend」 until it is open. Dialogs without that offer 「enter to confirm」."""
    at = cursor(rows)
    hints = " ".join(" ".join(lines[rows_end(lines, rows):]).split()).lower()
    return at in (0, len(rows) - 1) and "," in rows[at][1] and "esc to cancel" in hints \
        and "to amend" not in hints and "enter to confirm" not in hints


def reaches(terminal, number):
    """The cursor comes to stand on the row of that number; the program redraws a moment after the key."""
    for _ in range(20):
        time.sleep(0.1)
        screen, ok = tried(system.read, terminal)
        rows = dialog_rows(dialog_part(screen["text"])[1]) if ok else []
        at = cursor(rows)
        if at is not None and rows[at][0] == number:
            return True
    return False


def claude_key_shape(shown):
    rule, lines = dialog_part(shown)
    rows = dialog_rows(lines)
    if not rows:
        return rule, dialog_id(shown)
    body = lines[:rows_end(lines, rows)]
    # The cursor and ticks are significant here; the status line below a numbered window is not.
    return rule, ids(MARKS.sub("", "\n".join(body)), "\n".join(body)), amending(lines, rows)


def press_claude(terminal, names, seen):
    screen, now = seen
    shape = claude_key_shape(screen["text"])

    def same(fresh):
        drawn, record = fresh
        return key_stop(now) == key_stop(record) and claude_key_shape(drawn["text"]) == shape

    return press(terminal, names, seen, same)


def press_number(terminal, look, number, words=None):
    """Presses a row's number where it counts as one: hc's reply, None once it has said why it did not. A row that takes
    words has it typed instead: the one for words of one's own ([words]), and between the first and the last of a
    permission 「Yes, and don't ask again for: npm run *」 (measured). From any row but the first, or a permission's last,
    the cursor goes up to the first."""
    owner = None
    for climbed in (False, True):
        found = settled(terminal, look)
        if found is None:
            return
        rows = found[0]
        now = found[2][1]
        belongs = key_owner(now), key_talk(now), key_stop(now)
        if owner is not None and belongs != owner:
            break
        owner = belongs
        at = cursor(rows)
        if at == 0 or (words is None and at == len(rows) - 1):
            return press_claude(terminal, [number], found[2])
        if climbed or at is None:
            break
        if press_claude(terminal, ["up"] * at, found[2]) is None:
            return
        if not reaches(terminal, "1"):
            break
    return emit(False, "changed")


def permit(terminal, turn, asked64, answer):
    """The phone's Allow and Deny, pressed over hc's line about the request alone. A plan's first choice turns auto mode
    on, a workflow's is 「Yes, run it」: only a plain 「Yes」 is what Allow says (D253)."""
    def look():
        found = open_dialog(terminal, turn, "permission", text(asked64))
        if found is None:
            return None
        shown, now, screen = found
        rule, lines = dialog_part(shown)
        # A menu or the transcript, opened at the terminal before the request came, stands over it: esc would only
        # close that. A permission hangs from the other rule, and has a cursor.
        if rule == "\u2594" or not any(line.lstrip().startswith("\u276f") for line in lines):
            return emit(False, "menu", text=shown, dialog=dialog_id(shown))
        rows = dialog_rows(lines)
        if amending(lines, rows):
            return emit(False, "draft")
        if answer == "yes" and (cursor(rows) is None or rows[0][1] != "Yes"):
            return emit(False, "not-yes", text=shown, dialog=dialog_id(shown))
        return rows, lines, (screen, now)
    if answer == "yes":
        reply = press_number(terminal, look, "1")
    else:
        found = settled(terminal, look)
        reply = press_claude(terminal, ["esc"], found[2]) if found is not None else None
    if reply is not None:
        emit(True, hc=reply)


def same_dialog(terminal, turn, kind, dialog, exactly=False, asked=None):
    """(its rows, its lines, hc's record) while the terminal shows the dialog the phone does — [exactly]: with the cursor
    and the ticks where the phone has them; None once it has said why nothing may be pressed."""
    found = open_dialog(terminal, turn, kind, asked)
    if found is None:
        return None
    shown, now, screen = found
    if dialog_id(shown).split(".")[exactly] != dialog.split(".")[exactly]:
        return emit(False, "changed")
    lines = dialog_part(shown)[1]
    return dialog_rows(lines), lines, (screen, now)


def take_out(terminal, dialog, typed, owner, talk):
    """Since 2.1.352 Claude Code puts the typed answers of a dialog that is cancelled into its input box, one under another,
    and the next message would follow on them (measured), as on a stopped prompt, which [stop] clears away (D23). [typed] =
    what the phone typed in this one: the box is emptied only while it holds nothing else, never over someone's own words."""
    if not typed:
        return
    for _ in range(20):  # they are there some hundredths of a second after the key, all at once
        time.sleep(0.1)
        shown = tried(system.read, terminal)[0].get("text") or ""
        if input_box(screen_lines(shown)):
            break
        if dialog_rows(dialog_part(shown)[1]) and dialog_id(shown).split(".")[0] != dialog.split(".")[0]:
            return  # answered: the next question is up, or the last page
    if not quiet(terminal)[1]:
        return
    seen = key_view(terminal)
    if seen is None or key_owner(seen[1]) != owner or key_talk(seen[1]) != talk:
        return
    shown = seen[0]["text"]
    box, left = input_box(screen_lines(shown)), "".join(box_words(shown).split())
    if not box or not left:
        return
    for words in sorted(("".join(words.split()) for words in typed), key=len, reverse=True):
        left = left.replace(words, "", 1)
    if not left:
        # A press takes one row away, and one more what is left of a row it has emptied (measured).
        press(terminal, ["ctrl+u"] * (box[1] - box[0] - 1 + len(typed)), seen,
              lambda fresh: key_stop(fresh[1]) == key_stop(seen[1]) and box_words(fresh[0]["text"]) == box_words(shown), wait=False, report=False)


def choose(terminal, turn, kind, dialog, number, words, typed, asked=None):
    words = None if words == "-" else words

    def look():
        found = same_dialog(terminal, turn, kind, dialog, asked=asked)
        if found and kind == "permission" and words is None and amending(found[1], found[0]):
            return emit(False, "draft")
        return found
    typed_at = []
    def ready():
        found = look()
        if found is not None:
            typed_at[:] = [key_owner(found[2][1]), key_talk(found[2][1])]
        return found
    reply = press_number(terminal, ready, number, words)
    if reply is not None:
        take_out(terminal, dialog, typed, *typed_at)  # the last page of several questions offers 「Cancel」 by number
        emit(True, hc=reply)


def answer(terminal, turn, kind, dialog, key, typed):
    found = settled(terminal, lambda: same_dialog(terminal, turn, kind, dialog, exactly=key in PICKS))
    if found is not None:
        reply = press_claude(terminal, [key], found[2])
        if reply is not None:
            if key == "esc":
                take_out(terminal, dialog, typed, key_owner(found[2][1]), key_talk(found[2][1]))
            emit(True, hc=reply)


def menu_key(terminal, dialog, key):
    """A key of the pad over a menu, which hc knows nothing of. Not once the menu is closed, or a dialog has come: OK would
    send what someone has typed there, or allow what the phone has not shown yet. Nor may OK meant for /help pick in a
    /model opened at the terminal since."""
    def look():
        found = key_view(terminal)
        if found is None:
            return None
        shown, now = found[0]["text"], found[1]
        if (now.get("status") or {}).get("state") == "blocked" or \
                not (menu_open(shown) or claude_waits(now)) or \
                (key in PICKS and dialog_id(shown) != dialog):
            return emit(False, "changed")
        return found
    found = settled(terminal, look)
    if found is not None:
        reply = press_claude(terminal, [key], found)
        if reply is not None:
            emit(True, hc=reply)


MODES.update({
    "menu_key": lambda args: hand(args[1], menu_key, args[2], args[3]),
    "permit": lambda args: hand(args[1], permit, args[2], args[3], args[4]),
    "choose": lambda args: hand(args[1], choose, args[2], args[3], args[4], args[5], args[6],
                                  json.loads(text(args[7])) if len(args) > 7 else [], text(args[8]) if len(args) > 8 else None),
    "answer": lambda args: hand(args[1], answer, args[2], args[3], args[4], args[5],
                                  json.loads(text(args[6])) if len(args) > 6 else []),
})
