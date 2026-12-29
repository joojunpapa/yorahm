import time

TEXT_ROWS = ("Type something", "Type something.", "Type something else", "Tell Claude what to change")


CHECKBOX = re.compile(r"^\[[ x✓✔]\]\s*")


def field_rows(lines, rows, field, label, dialog):
    """What can stand in the selected row, which grows downward: each way to part it from what is under it that leaves the phone's dialog, with only that
    field's placeholder put back. Its words can have empty rows among them, and a line of the dialog's own can stand right under them."""
    at = field[3]
    start = ROW.match(lines[at]).start(3)
    checkbox = CHECKBOX.match(field[1]) if CHECKBOX.match(label) else None
    indent = start + (checkbox.end() if checkbox else 0)
    limit = next((row[3] for row in rows if row[3] > at), len(lines))
    restored = lines[:at] + [lines[at][:start] + label]
    value = field[1][indent - start:]
    matches = []
    for end in range(at + 1, limit + 1):
        rebuilt = restored + lines[end:]
        digest = ids(MARKS.sub("", "".join(rebuilt[:rows_end(rebuilt, dialog_rows(rebuilt))])), "").split(".")[0]
        if digest == dialog.split(".")[0]:
            matched = [value] + [line[indent:] for line in lines[at + 1:end]]
            while matched and not matched[-1].strip():  # the empty rows under it are the dialog's, those among its words are words
                matched.pop()
            matched = [] if field[1] == label and len(matched) == 1 else matched
            matches += [] if matched in matches else [matched]
        if lines[end:end + 1] and lines[end].strip() and not lines[end].startswith(" " * indent):
            break
    return matches


def shows(field, words, prefix=False):
    return any(value and stands(value, words, indent=0, prefix=prefix) for value in field["values"])


def answer_field(terminal, turn, kind, dialog, number, label=None, identity=None):
    shown, ok = system.read(terminal)
    if not ok:
        return shown, ok
    now, ok = system.get(terminal)
    if not ok:
        return now, ok
    status = now.get("status") or {}
    same = key_owner(now), key_talk(now), key_stop(now)
    if (not key_matches(now) or agent_of(now) != "claude" or status.get("state") != "blocked"
            or (status.get("kind") or "-") != kind or str(now.get("turn")) != turn
            or (identity is not None and same != identity)):
        return no("changed")
    screen = shown["text"]
    if input_box(screen_lines(screen)):
        return no("draft" if box_words(screen) else "changed")
    lines = dialog_part(screen)[1]
    rows = dialog_rows(lines)
    field = next((row for row in rows if row[0] == number), None)
    if not field:
        return no("changed")
    if label is None:
        if CHECKBOX.sub("", field[1]) not in TEXT_ROWS or dialog_id(screen).split(".")[0] != dialog.split(".")[0]:
            return no("changed")
        label, values = field[1], [[]]
    else:
        # While the cursor is on its way there, the row has nothing in it yet.
        untouched = not field[2] and field[1] == label and dialog_id(screen).split(".")[0] == dialog.split(".")[0]
        values = field_rows(lines, rows, field, label, dialog) if field[2] else [[]] if untouched else []
        if not values:
            return no("changed")
    tick = CHECKBOX.match(field[1])
    at = next((i for i, row in enumerate(rows) if row[2]), None)  # where the cursor stands
    body = "\n".join(lines[:rows_end(lines, rows)])  # what is under it, a clock among that, moves by itself
    return dict(shown, body=body, label=label, values=values, empty=[] in values, selected=field[2], away=rows.index(field) - at if at is not None else None, identity=same, ticked=bool(tick and tick[0][1] != " ")), True


def stays(args, before):
    fresh, ok = answer_field(*args)
    return ok and fresh.get("ours", True) and fresh["identity"] == before["identity"] and fresh["body"] == before["body"]


def clear_answer(args, words):
    """Erase only a proven prefix of what we pasted. A terminal may erase just the current displayed row."""
    field, ok = answer_field(*args)
    if not ok or not field.get("ours", True) or not shows(field, words):
        return False
    end = time.monotonic() + 2
    while time.monotonic() < end:
        reply, cleared = system.keys(args[0], ["ctrl+u"], field.get("mark"), None if field.get("mark") is not None else lambda: stays(args, field))
        if not cleared and why(reply) != "changed":
            return False
        # A slow terminal still draws the last erase as the next one is asked for, and that is refused: it is asked for again if all stands as it stood.
        # What has become shorter without a key of ours can be somebody else's, unless the terminal says that nobody has typed (mark and ours).
        erased_from = field["values"]
        while time.monotonic() < end:
            field, ok = answer_field(*args)
            if not ok or not field.get("ours", True):
                return False
            if field["empty"]:
                return True
            if field["values"] != erased_from:
                if not cleared and field.get("mark") is None or not shows(field, words, prefix=True):
                    return False
                break
            if not cleared:
                break
            time.sleep(0.03)
    return False


def answer_words(terminal, turn, kind, dialog, number, words):
    words = typable(words)
    if not words.strip():
        return no("input")
    alone = getattr(system, "alone", None)
    with (alone(terminal) if alone else held(terminal)) as mine:
        if not mine:
            return no("busy")
        reply, ok = quiet(terminal)
        if not ok:
            return reply, ok
        first = terminal, turn, kind, dialog, number
        field, ok = answer_field(*first)
        if not ok:
            return field, ok
        args = first + (field["label"], field["identity"])

        def checked(call, value, before, values):
            mark = before.get("mark")
            return call(terminal, value, mark, None if mark is not None else lambda: stays(values, before))

        def steadily(call, value, before, values):
            """Something else on that screen can move between the look and the key, and then nothing went in: so it is looked at and tried again."""
            end = time.monotonic() + 2
            while True:
                reply, ok = checked(call, value, before, values)
                if ok or why(reply) != "changed" or time.monotonic() >= end:
                    return reply, ok
                fresh, known = answer_field(*values)
                if not known or fresh["body"] != before["body"] or before.get("ours", True) and not fresh.get("ours", True):
                    return reply, ok
                before = fresh

        # Not by its number: where several can be picked that ticks the row and the cursor stays, and in a row that takes words it is typed (2.1.358).
        # One arrow at a time, each over the same question: what is sent in one piece goes on into the next one.
        end = time.monotonic() + 6
        while not field["selected"]:
            away = field["away"]
            if away is None or time.monotonic() >= end:
                return no("changed")
            try:
                reply, ok = steadily(system.keys, ["down" if away > 0 else "up"], field, args)
            except NoAnswer:
                return no("unconfirmed")
            if not ok:
                return reply, ok
            moved = time.monotonic() + 2
            while True:
                field, ok = answer_field(*args)
                if ok and (field["selected"] or field["away"] != away):
                    break
                if time.monotonic() >= moved:
                    return (no("changed") if ok else (field, ok))
                time.sleep(0.03)
        if not field["empty"]:
            return no("draft")
        try:
            reply, ok = steadily(system.paste, words, field, args)
            if not ok:
                return reply, ok
            end = time.monotonic() + 3
            while time.monotonic() < end:
                fresh, ok = answer_field(*args)
                if not ok or not fresh.get("ours", True):
                    break
                if shows(fresh, words):
                    if CHECKBOX.match(field["label"]):
                        if fresh["ticked"]:
                            return {"turn": turn}, True
                        time.sleep(0.03)
                        continue
                    reply, ok = steadily(system.keys, ["enter"], fresh, args)
                    if ok:
                        return {"turn": turn}, True
                    break
                time.sleep(0.03)
            return no("changed", left=not clear_answer(args, words))
        except NoAnswer:
            return no("unconfirmed", left=True)


def answer_text(terminal, turn, kind, dialog, number, encoded):
    reply, ok = tried(answer_words, terminal, turn, kind, dialog, number, text(encoded))
    left = bool((reply.get("error") or {}).get("left"))
    return emit(ok, None if ok else why(reply), hc=reply, **({"left": True} if left else {}))


MODES.update({
    "answer_text": lambda args: answer_text(args[1], args[2], args[3], args[4], args[5], args[6]),
})
