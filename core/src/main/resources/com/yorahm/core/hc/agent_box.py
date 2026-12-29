# Codex and Antigravity: whether what is typed there goes into their input box. A dialog, a menu or a page of theirs stands in place of
# that box, or in the middle over it; agent_front.py makes out what it is. Measured on Codex 0.179.0 and Antigravity 1.6.2 (2026-12-23).
import itertools
import re
import unicodedata

# What stands in Codex's input box, behind its mark, while nobody has typed there, and the stars, drawn as braille dots, in the blanks of
# that box in a new Astra conversation (its sparkle.rs).
EMPTY_BOX = ("", "Ask Codex to do anything")
STARS = re.compile("[\u2800-\u28ff]")
# What stops a send whatever runs in the terminal: Codex and Antigravity have checks of their own on top.
CAPITAL_FOOTER = re.compile(r"Esc to [a-z]|Enter to (select|confirm|save|submit)|to use this session only")
# Codex's input box begins at the left edge with ›, » at effort Ultra, ! in shell mode. A choice and a sent message do too.
CODEX_MARK = re.compile(" ?[›»!](?: |$)")
# Codex writes this under its box only while the keys go there (its passive_hints.rs).
IN_THE_BOX = re.compile(r"\S for (?:agents|shortcuts)\b|\S to queue\b")
# A menu or a dialog names one of these at its foot: 「enter select · esc back」, 「↑/↓/j/k  c all  esc」, 「q close」.
KEYS = {"enter", "esc", "q"}
# The box of a side chat, where that stands in place of the talk.
ASIDE = re.compile(r"\bSide from main thread\b")
# The talk does too, and words go into its box all the same: read back, Esc pressed once, text chosen with the mouse, the
# shortcuts, earlier messages.
TALKS = re.compile(r"\besc latest\b|\besc (?:again|esc)\b|\bcopy & follow\b|^\s*(?:\? / esc|Browsing)\b")
# A search gets what is typed: one in the talk, in earlier messages, in the box (Vim).
SEARCH = re.compile(r"\s*(?:Find\b|reverse-i-search|/[^/·]*$)")
# Antigravity's hints: 「esc Close」, 「enter Select」. A label never begins with 「to」: 「esc to cancel」 stops its work.
AGY_HINT = re.compile(r"(?:^|·|  |Keyboard: )\s*(?:\S+/)?(?:esc|enter)(?:/\S+)? (?!to\b)[A-Za-z]")
AGY_RULE = re.compile("─{10,}")
AGY_ASKS = re.compile(r"\s*(?:Requesting permission for:|Expanded Tool Permission Editor)$")
# Its status bar is the last thing on the terminal, under a panel too. How much is used, and until when, goes on by itself.
AGY_BAR = re.compile(r"(?:\? for shortcuts|esc to cancel)\b")


def asks(now):
    """The agent waits for an answer to something in the talk. What Codex wants to know before it begins one, as whether to trust the folder,
    a piece of its work reports: that is a page like any other, all of it stands on the terminal and nothing on Codex's record."""
    status = now.get("status") or {}
    return status.get("state") == "blocked" and "id" not in status


def cells(line):
    """(its column in the terminal, the letter): Korean and Chinese ones take two columns."""
    at = 0
    for c in line:
        yield at, c
        at += 0 if unicodedata.category(c) in ("Mn", "Me", "Cf") else 1 + (unicodedata.east_asian_width(c) in "WF")


def between(lines, left, right):
    """What stands in some columns of the terminal."""
    return ["".join(c for at, c in cells(line) if left <= at < right).rstrip() for line in lines]


def last(lines, wanted):
    """The number of the lowest line that is [wanted], None without one."""
    return next((i for i in range(len(lines) - 1, -1, -1) if wanted(lines[i])), None)


def blocks(lines):
    """The lines that stand together, block by block from the foot up."""
    return [list(block) for full, block in itertools.groupby(lines, lambda line: bool(line.strip())) if full][::-1]


def panes(lines):
    """Beside the talk Codex can show another one, a document or its agents, parted by a │ in the same column of every row."""
    edges = sorted(set.intersection(*({at for at, c in cells(line) if c == "│"} for line in lines))) if lines else []
    return [between(lines, left, right) for left, right in zip([0] + [at + 1 for at in edges], edges + [10 ** 6])]


def codex_front(lines, now):
    """(the input box of the talk as its mark and its words, None where what is typed goes elsewhere; the lines of what has the
    keys then). A side chat is elsewhere too: what is written there and answered the phone never shows."""
    asked, rows = asks(now), now.get("rows") or len(lines)
    # The status line ends with the talk's name, which can read like a hint (「Fix the enter key」). The terminal's title
    # begins with it.
    name = STARS.sub("", (now.get("title") or "").split(" | ")[0]).replace("...", "").split()
    name = re.compile(r"(· |^\s*)" + r"\s+".join(map(re.escape, name)), re.M)
    parts, boxes = panes([STARS.sub(" ", line) for line in lines]), []
    waits = None if asked else codex_float(lines, now.get("cols") or 80)
    for part in parts:
        foot, at = name.sub(r"\1", "\n".join((blocks(part) or [[]])[0])).split("\n"), last(part, CODEX_MARK.match)
        box = None if at is None else (part[at].strip()[0], part[at].strip()[1:].strip())
        watched, has_keys = box and box[1].startswith("Viewing sub-agent"), box and bool(IN_THE_BOX.search(foot[-1]))
        aside = box and (has_keys and part is not parts[0] or box[1] == "Ask a follow-up question" or any(map(ASIDE.search, foot)))
        if has_keys and not watched and not aside:
            return box, lines
        # A list without hints (「1. Retry with a faster model」) looks like words in the box that are a numbered list. Under the
        # list is nothing or a sentence, under words the status line, unless they fill two thirds of the terminal.
        listed = box and re.match(r"›\d+\. ", "".join(box)) and len(part) - at + 2 < rows * 2 // 3 and (
            len(blocks(part[at:])) == 1 or foot[-1].endswith("."))
        named = any(KEYS.intersection(word.split("/")) for word in " ".join(foot).lower().split() if word[0] not in "/~")
        if aside or listed or any(map(SEARCH.match, foot)) or named and not any(map(TALKS.search, foot)):
            waits = waits or part
        # Over an answer it is the mark of a message that was sent. Without even its grey words the box has not got the keys:
        # another pane has.
        elif box and not any(line.startswith(("•", "■", "⚠")) for line in part[at:]):
            boxes.append(box if box[0] == "!" or box[1] and not watched else None)
    if waits or asked:
        return None, waits or parts[0]
    # A Codex that writes otherwise than known, or has drawn nothing yet, gets the words: whether they began anything hc tells
    # ([sent]).
    return next(filter(None, boxes), None if boxes else ("", "")), parts[-1]


def codex_float(lines, cols):
    """A question in the middle of the terminal (「Enable full access?」), over the talk and an input box that takes nothing:
    its lines, None without one. It has 72 columns at most (view_stack.rs), its text two columns in and › before a choice;
    where that ends begins the talk."""
    width = min(max(cols - 4, min(cols, 8)), 72)
    inside = between(lines, (cols - width) // 2, (cols - width) // 2 + width)
    choice = last(inside, re.compile(r"› \d+\. ").match)
    if choice is None:
        return None
    over = last(inside[:choice], lambda line: line[:2].strip())
    under = next((i for i in range(choice + 1, len(inside)) if inside[i][:2].strip()), None)
    return inside[0 if over is None else over + 1:under]


def agy_box(lines):
    """(the lines without the status bar, the two rules of Antigravity's input box or None)."""
    lines = lines[:next((i for i in [i for i, line in enumerate(lines) if line.strip()][-2:] if AGY_BAR.match(lines[i])), None)]
    rules = [i for i, line in enumerate(lines) if AGY_RULE.fullmatch(line)]
    # From the second message of a talk on a rule stands over each of them too (1.6.4), of 60 columns: the box has those of the whole terminal,
    # and a request takes its place, never one under it. Taken for the box, a message hid the request from the phone (2026-12-28).
    wide, asked_at = max((len(lines[i]) for i in rules), default=0), last(lines, AGY_ASKS.match)
    return lines, next(((a, b) for a, b in list(zip(rules, rules[1:]))[::-1] if lines[a + 1].lstrip()[:1] in (">", "!") and len(lines[a]) == len(lines[b]) == wide
                        and not (asked_at is not None and asked_at > b)), None)


def agy_front(lines, asked=False):
    """(the words in Antigravity's input box, > between two rules, None where it is not seen; whether something waits for
    keys, in place of the box or, a panel, under it; the lines of that, without the status bar; whether the box takes
    commands)."""
    lines, box = agy_box(lines)
    words = " ".join(lines[box[0] + 1:box[1]]).strip()[1:].strip() if box else None
    under = [line for line in (lines[box[1] + 1:] if box else lines) if line.strip()][-5:]
    waits = asked and not box or any(AGY_HINT.search(line) or not box and CAPITAL_FOOTER.search(line.strip()) for line in under)
    return words, waits, lines, not waits and any("activated bash mode" in line for line in under)
