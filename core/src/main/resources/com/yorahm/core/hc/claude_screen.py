# A terminal of Claude Code's as it stands: its input box, the dialog or menu that has the keys, and which one that is. The app
# reads it alike (DialogRows, QuestionScreen); a core test runs both over the same screens.
#
#   read <terminal> [lines]                   the screen (+ lines of history above it): question dialogs and the
#                                             /model·/effort pickers are only there (D18·D103). The screen alone comes
#                                             with "dialog", which dialog stands on it. It serves every agent: Antigravity's
#                                             pickers and the terminal view of all of them are read by it too
import re

# The rules Claude Code draws from edge to edge: over and under its input box, the upper one with a named session's name
# in it, and over a dialog; 「▔▔▔」 over a menu and over a plan, where a passing note can stand in it (「▔▔▔ ctrl+y to
# paste deleted text ▔」).
BOX_RULE = re.compile("\u2500{3}.*\u2500$")
MENU_RULE = re.compile("\u2594{3}.*\u2594$")
# The input box takes no more than a part of the terminal, 15 of 40 rows. Of a message with more lines it shows some, says in this rule how
# many there are above them, and has no ❯ then (measured 2026-12-24 on 2.1.337 and 2.1.355).
MORE_ABOVE = re.compile("\u2500 \u2191 [0-9]+ more \u2500")
# A dialog's numbered row: ❯ or, where a terminal too short for the list hides rows, an arrow before the number.
ROW = re.compile("([ \u00a0]*(?:[\u276f\u2191\u2193][ \u00a0]*)?)([0-9])\\.[ \u00a0]+(.*)$")
# Up to 2.1.337 a rule parts the last row of a question from the others. Without a number beside previews.
PARTED_ROW = re.compile("[ \u00a0\u276f]*([2-9]\\.[ \u00a0]|Chat about this)")


def stands(rows, words, indent=2, prefix=False):
    """The input as these rows show it: only a screen wrap can lose blanks. Prefix is for checking what remains after erasing a single logical line."""
    rows = [row.rstrip() if i == 0 else row[len(row[:indent]) - len(row[:indent].lstrip()):].rstrip() for i, row in enumerate(rows)]
    for line in map(str.rstrip, words.split("\n")):
        at = 0
        while rows:
            row = rows.pop(0)
            at += len(line[at:]) - len(line[at:].lstrip()) if at else 0
            if not line.startswith(row, at) or line and not row:
                return False
            at += len(row)
            if at == len(line):
                break
        if at < len(line):
            return prefix and at > 0 and "\n" not in words
    return not rows


def input_box(lines):
    """Claude Code's input box as (its upper rule, its lower rule): ❯, in shell mode !, right under a rule and another
    rule below. None where a dialog, a menu or another view has taken its place."""
    for i in range(len(lines) - 1, 0, -1):
        if BOX_RULE.match(lines[i - 1]) and (lines[i][:1] in ("\u276f", "!") or MORE_ABOVE.search(lines[i - 1])):
            for j in range(i + 1, len(lines)):
                if BOX_RULE.match(lines[j]):
                    return i - 1, j
    return None


def box_words(screen):
    """What stands in Claude Code's input box, typed or suggested in grey; shell mode keeps its 「!」."""
    lines = screen_lines(screen)
    box = input_box(lines)
    return " ".join(lines[box[0] + 1:box[1]]).lstrip("\u276f").strip() if box else ""


def dialog_part(screen):
    """(the first character of the rule it hangs from, its lines) for the dialog or menu that has the keys: what stands
    under the lowest rule, without the input box that unsent words keep under a dialog. Over that rule the person's own
    message can be a numbered list, drawn just like a dialog's rows. ("", every line) where the terminal is too short to
    show the rule, ("", []) where the input box is all there is."""
    lines = screen_lines(screen)
    box = input_box(lines)
    if box:
        lines = lines[:box[0]]
    for i in range(len(lines) - 1, -1, -1):
        if BOX_RULE.match(lines[i]) or MENU_RULE.match(lines[i]):
            under = next((line for line in lines[i + 1:] if line.strip()), None)
            # Nothing under it: a named session's rule at the foot. (A plan scrolled down can begin with 「2. …」.)
            if under and not (lines[i][0] == "\u2500" and PARTED_ROW.match(under)):
                return lines[i][0], lines[i + 1:]
    return "", [] if box else lines


def dialog_rows(lines):
    """The numbered rows among a dialog's lines: [(number, label, whether ❯ is on it, its line)]. Read as the app reads
    them (DialogRows; a core test runs both over the same screens): the list that stands lowest, numbered from 1 in one
    column."""
    lists = []  # [column, rows]
    for at, line in enumerate(lines):
        m = ROW.match(line)
        if not m:
            continue
        column, row = len(m.group(1)), (m.group(2), m.group(3).strip(), "\u276f" in m.group(1), at)
        if row[0] == "1":
            lists.append([column, [row]])
            continue
        for found in reversed(lists):
            if found[0] == column and int(found[1][-1][0]) + 1 == int(row[0]):
                found[1].append(row)
                break
    return max((rows for _, rows in lists if len(rows) > 1), key=lambda rows: rows[-1][3], default=[])


def rows_end(lines, rows):
    """The line after the rows and what is indented under the last of them."""
    if not rows:
        return len(lines)
    end = rows[-1][3] + 1
    column = len(ROW.match(lines[end - 1]).group(1))
    while end < len(lines) and len(lines[end]) - len(lines[end].lstrip()) > column:
        end += 1
    return end


# What changes while a dialog stays the same one: where the cursor is, the ticks of several answers and of the tabs.
MARKS = re.compile("[\\s\u276f\u2714\u2713\u2610\u2612]|\\[[ x\u2714\u2713\u25a0]\\]")


def dialog_id(screen):
    """Which dialog stands on the screen — its text and its rows — and, after the dot, exactly how, with the cursor and
    the ticks. The phone gets it with the screen it shows and gives it back with every key for that dialog: neither hc's
    turn nor the rows alone tell one 「Yes / No」 from the next (measured: a second question of the same call, another call
    right behind it, a plan edited in the meantime)."""
    lines = dialog_part(screen)[1]
    return ids(MARKS.sub("", "".join(lines[:rows_end(lines, dialog_rows(lines))])), "".join(lines))


def read(terminal, lines=0):
    reply, ok = system.read(terminal, lines)
    if not ok:
        return emit(False, why(reply))
    shown = reply["text"]
    emit(True, text=shown, **({} if lines else {"dialog": dialog_id(shown)}))


MODES.update({
    "read": lambda args: read(args[1], int(args[2]) if len(args) > 2 else 0),
})
