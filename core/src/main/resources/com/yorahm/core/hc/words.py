# Words for a session: into the input box of the agent there, and only while that has the keys and is empty; then a look whether these words
# stand in it and nothing else; then Enter. Shared by the phone's send helper (hc/talk.py) and Yorahm's own system (system/own/).
import json
import os
import re
import time

# How an input box shows what is too long for it: Claude Code, whose +N lines counts the line breaks, Antigravity, for which it is the lines, and Codex.
FOLDED = re.compile(r"\[Pasted text #\d+(?: \+(?P<lines>\d+) lines)?\]|\[Pasted (?:Content|text #\d+) (?P<letters>\d+) chars\]|(?P<odd>\[Pasted [^\[\]\n]*\])")
MODE_HINT = re.compile(r".*\(shift\+tab to cycle\)$")  # Antigravity shows its mode in the empty box


AGY_MEDIA = re.compile(r"\s*[\u25b8\u25be] \U0001f4ce (\d+) (?:media|Media\(s\)) attached")


def agy_media(lines):
    """How many files Antigravity will send with the next words. It says so right over its box, opened up with a line for each (1.6.4), and in a narrow
    terminal its row is folded. What stands over a message that was sent, or one that waits, is worded in another way."""
    lines, box = agy_box(lines)
    at = box[0] - 1 if box else -1
    while at >= 0 and lines[at].strip() and not AGY_RULE.fullmatch(lines[at]):
        if AGY_MEDIA.match(lines[at]):
            return int(AGY_MEDIA.match(lines[at]).group(1))
        at -= 1
    return 0


def key_target_issue(now):
    target = getattr(system, "key_target", {})
    if not target:
        return None
    front = now.get("foreground") or {}
    if any(target.get(name) not in (None, value) for name, value in
           (("name", front.get("name")), ("pid", front.get("pid")), ("start", globals()["key_owner"](now)[2]))):
        return "program"
    if target.get("conversation") is not None and target["conversation"] != globals()["key_talk"](now)[1]:
        return "talk"
    return None


class Look:
    """A session as it stands. [text], [mark] as the system reads it, and its record [now], read after that, so that it is never the older of the
    two: something is reported before it is drawn. [ours]: nobody has typed there since we did. [agent]: claude, codex, agy, "shell", None for a
    program that nobody here knows. [box]: the words in its input box, without what is only suggested; None while that is not to be seen, or
    something else has the keys."""

    def __init__(self, id):
        shown, self.now = done(system.read(id)), done(system.get(id))
        self.text = shown["text"]
        self.mark = shown.get("mark")
        self.ours = shown.get("ours", True)
        self.solid = shown.get("solid", self.text)
        solid = self.solid
        self.front = self.now.get("foreground") or {}
        self.state = (self.now.get("status") or {}).get("state", "unknown") if self.now.get("status", 0) is not None else None
        self.agent = agent_of(self.now) or ("shell" if self.front.get("name") in SHELLS else None)  # a script can have an agent elsewhere
        self.box, self.part, waits, self.runs = None, False, asks(self.now), False  # part: the box shows only some of what is in it; runs: as a command
        if self.agent == "claude":
            lines, box = screen_lines(solid), input_box(screen_lines(self.text))
            waits = waits or menu_open(self.text) or claude_waits(self.now)
            if not box and not waits:
                # In a short terminal the lower rule of the box can sit off screen.
                padded_solid, padded_text = solid + "\n" + "\u2500" * 4, self.text + "\n" + "\u2500" * 4
                lines, box = screen_lines(padded_solid), input_box(screen_lines(padded_text))
            if box:
                self.box, self.part = "\n".join(lines[box[0] + 1:box[1]]).lstrip("\u276f").strip(), bool(MORE_ABOVE.search(self.text))
                if self.box.startswith("!"):
                    self.runs = True
        elif self.agent in ("codex", "agy"):
            front = Front(self.agent, self.text, self.now)
            waits, self.runs = waits or not front.takes, front.shell
            self.box = codex_box(solid) if self.agent == "codex" else agy_front(screen_lines(solid))[0]
            if self.box is not None and (self.box in EMPTY_BOX or self.agent == "agy" and MODE_HINT.match(self.box)):
                self.box = ""
            if self.box is not None and self.agent == "agy":  # they stand over its box, and go with the next words as those in the others' boxes do
                self.box = "".join("[Image #%d]" % (i + 1) for i in range(agy_media(screen_lines(self.text)))) + self.box
        else:
            last_lines = [line for line in self.text.splitlines() if line.strip()][-4:]
            if any(CAPITAL_FOOTER.search(line.strip()) for line in last_lines):
                waits = True
        self.waits = waits

    def refuses(self, to, talk=None, allow_bang_box=False):
        """Why no words may go in there, None if they may. [to]: the program that they are meant for, by its number, and [talk] the conversation in it: whose,
        and its id. One can open another in the same program."""
        issue = key_target_issue(self.now)
        if issue:
            return {"kind": issue}
        if to and self.front.get("pid") != to:
            return {"kind": "program", "message": "another program is in front there by now"}
        if self.agent in ("shell", None):
            return {"kind": "cannot", "message": "no agent is in front there: a shell would run the words" if self.agent else "nobody here knows that program's screen"}
        if self.waits:
            blocked = asks(self.now)
            return {"kind": "dialog", "message": "it asks its person something" if blocked else "a menu is open there",
                    "blocked": blocked, "screen": self.text, "now": self.now}
        if self.runs and not allow_bang_box:
            return {"kind": "draft", "runs": True, "message": "its input box takes a command for the shell just now"}
        if self.state == "unknown":
            return {"kind": "unknown", "message": "nobody can tell whether it asks something"}
        if self.box is None:
            return {"kind": "changed", "message": "its input box is not to be seen"}
        agy_open = globals().get("agy_talks")
        if talk and self.agent == "agy" and agy_open and talk.split(" ")[1] in agy_open(self.front["pid"]):  # beside those of its helpers
            return None
        talk_fn = globals().get("talk_of")
        there = talk and talk_fn and talk_fn(self.now)
        if there and " ".join(there[:2]) != talk:
            return {"kind": "talk", "message": "another conversation is open there by now"}
        return {"kind": "unknown", "message": "nobody can tell which conversation is open there"} if talk and not there else None

    def holds(self, words):
        """These words stand in its box and nothing else does, as they are or folded into one mark that counts as many letters or lines. If
        somebody has typed there since they went in, they have to stand there to the letter: a mark could be of other words, and a blank be gone."""
        if self.box is None:
            return False
        folded, there = FOLDED.fullmatch(self.box.strip()), bare(self.box)
        if not self.ours:
            return not self.part and stands(self.box.split("\n"), words)
        if folded and folded.group("letters"):
            return len(words) <= int(folded.group("letters")) <= len(words.encode("utf-8"))
        if folded and folded.group("odd"):  # another version words it in its own way. The box was empty a moment ago, and nobody has typed since
            return len(words) > 80 or "\n" in words
        if folded:  # four short lines are folded too
            return int(folded.group("lines") or 0) == words.count("\n") + (self.agent == "agy") and (folded.group("lines") is not None or len(words) > 80)
        return there == bare(words) or self.part and len(there) > 40 and bare(words).endswith(there)


def codex_box(text):
    """All that stands in Codex's input box without its mark, None where that is not to be seen. It is between the two lowest rules; where the
    terminal has colours enough it is a shaded field without them, and under it, behind an empty row, the status line."""
    raw = [STARS.sub(" ", line).rstrip() for line in text.rstrip().split("\n")]
    parts = panes(raw) if raw else []
    lines = next((p for p in parts if last(p, CODEX_MARK.match) is not None and IN_THE_BOX.search("\n".join(p[-3:]))), None)
    if lines is None:
        lines = next((p for p in reversed(parts) if last(p, CODEX_MARK.match) is not None), parts[0] if parts else [])
    rules = [i for i, line in enumerate(lines) if re.fullmatch("\u2500{10,}", line)]
    if len(rules) > 1 and CODEX_MARK.match(lines[rules[-2] + 1]):
        first, end = rules[-2] + 1, rules[-1]
    else:
        first = last(lines, CODEX_MARK.match)
        if first is None:
            return None
        foot = last(lines, bool) + 1  # a list of agents beside it can reach further down
        blank = [i for i in range(first + 1, foot) if not lines[i]]
        # Words can have empty rows among them, so the box ends at the last one, over the status line. An empty box ends at the first.
        end = (blank[0] if lines[first].strip()[1:].strip() in EMPTY_BOX else blank[-1]) if blank else foot
    return "\n".join([lines[first].strip()[1:]] + lines[first + 1:end]).strip()


def _owner_of(now):
    fn = globals().get("key_owner")
    if fn:
        return fn(now)
    front = now.get("foreground") or {}
    return front.get("name"), front.get("pid")


def send_words(id, words, to=None, talk=None, limit=20, only_if=None, allow_bang=False, allow_other=False, check_arrived=True):
    """The words as one message to the agent in front of a session, or nothing at all ([to] and [talk]: Look.refuses). arrived is True only if the agent itself says that it has them,
    else unknown: that a box is empty again proves nothing. left: something of them stands there still."""
    whole = typable(words)
    words = whole.strip()
    alone = getattr(system, "alone", None)
    locker = alone(id) if alone else globals()["held"](id)
    with locker as mine:
        if not mine:
            return no("busy", "somebody else types there")
        began = time.monotonic()
        typed, end = False, began + limit

        def stops(look, bang=False):
            """Look.refuses, but that the phone sends as well to an agent of which its session system hears nothing: its input box says enough."""
            why = look.refuses(to, talk, allow_bang_box=bang)
            return None if why and why["kind"] == "unknown" and allow_other and look.box is not None and not talk else why
        try:
            if not alone:
                done(system.quiet(id))
            while not typed:
                look = Look(id)
                issue = key_target_issue(look.now)
                if issue:
                    return no(issue)
                if only_if and look.state in ("idle", "working", "background", "done", "error"):
                    current = "working" if look.state in ("working", "background") else "idle"
                    if current != only_if:
                        return no("status_mismatch")
                if allow_other and look.agent in ("shell", None):
                    matcher = globals().get("key_matches")
                    if look.waits:
                        raise No({"kind": "dialog", "blocked": look.state == "blocked", "screen": look.text, "now": look.now, "message": "a menu is open there"})
                    if not words:
                        raise No({"kind": "cannot", "message": "empty"})
                    owner = _owner_of(look.now)

                    def same_other():
                        now, ok = system.get(id)
                        return ok and now.get("state") == "live" and _owner_of(now) == owner and (not matcher or matcher(now))

                    check = None if look.mark is not None else same_other
                    # As they are: in a program that reads code the blanks in front count.
                    if not went(sure(system.paste, id, whole.rstrip("\n"), look.mark, check), end):
                        continue
                    # Whether the words stand there nobody can tell: one that asks for a password shows nothing. So they get a moment to.
                    before, shown = look.text, time.monotonic() + 0.3
                    while True:
                        look = Look(id)
                        if _owner_of(look.now) != owner or look.waits or matcher and not matcher(look.now):
                            raise No({"kind": "changed", "left": True, "message": "something else is in front there by now"})
                        if (look.text != before or time.monotonic() > shown) and went(sure(system.keys, id, ["enter"], look.mark, check), end):
                            return {"arrived": "unknown"}, True
                        time.sleep(0.02)
                # One that has just begun has no box yet, and says a moment later than that how it is. Codex's logo moves for some 14 s.
                if look.agent and not look.waits and not look.runs and time.monotonic() < end and (
                        look.box is None or allow_other and look.state == "unknown" and time.monotonic() - began < 2):
                    time.sleep(0.05)
                    continue
                why = stops(look) or look.box and {"kind": "draft", "message": "unsent words of somebody's stand there"}
                if not why and (not words or not allow_bang and words[:1] == "!"):
                    why = {"kind": "cannot", "message": "it would run this as a command"}
                if why:
                    raise No(why)
                owner = _owner_of(look.now)

                def same_empty():
                    try:
                        fresh = Look(id)
                    except No:
                        return False
                    return _owner_of(fresh.now) == owner and not stops(fresh) and not fresh.box

                typed = went(sure(system.paste, id, words, look.mark, None if look.mark is not None else same_empty), end)
            known, shown = record_of(look.front, look.agent) if check_arrived else None, time.monotonic() + 5
            bang_ok = allow_bang and words.startswith("!")
            while True:
                look = Look(id)
                why = stops(look, bang_ok)
                if why:
                    raise No(why)
                if look.holds(words):
                    def same_ready():
                        try:
                            fresh = Look(id)
                        except No:
                            return False
                        return _owner_of(fresh.now) == owner and not stops(fresh, bang_ok) and fresh.holds(words)

                    if went(sure(system.keys, id, ["enter"], look.mark, None if look.mark is not None else same_ready), end):
                        break
                if time.monotonic() > shown:
                    raise No({"kind": "changed", "message": "the words did not come to stand there as they are"})
                time.sleep(0.01)
            if not check_arrived and not taken(id, words, look, owner):
                return no("unconfirmed", "nothing tells that it has them")
            return {"arrived": (arrived(look, known, words) if check_arrived else False) or "unknown"}, True
        except No as trouble:
            error = dict(trouble.args[0])
            if typed and error["kind"] != "gone" and not taken_out(id, words, to, talk):
                error["left"] = True
            return {"error": error}, False


def sure(call, *args):
    """What comes of a paste or an Enter. Without an answer it can be in all the same, and whoever hears that it is not sends the words twice."""
    try:
        return call(*args)
    except NoAnswer as trouble:
        raise NoAnswer("unconfirmed", *trouble.args[1:])


def taken(id, words, sent, owner, holds=None):
    """The agent has taken the words that Enter was pressed for: they are gone out of its box, and one that rested begins a turn. Codex once took an Enter
    without one, while it searched. Of Claude Code and of one that was at work the box says enough, but only a box that is to be seen: a window can have
    come over it with the words still in there. A / command can end the program or open a window of its own."""
    command, resting = words.startswith("/"), ("idle", "done", "error")
    says = sent.agent in ("codex", "agy") and sent.state in resting and not command
    end = time.monotonic() + 5
    while time.monotonic() < end:
        try:
            look = Look(id)
        except No:
            return command
        if _owner_of(look.now) != owner:
            return command
        begun = look.now.get("turn") != sent.now.get("turn") or sent.state in resting and look.state in ("working", "background", "blocked")
        if look.box is None:
            if begun or command:
                return True
        elif not (holds(look) if holds else look.holds(words)) and (begun or not says):
            return True
        time.sleep(0.03)
    return False


def taken_out(id, words, to, talk):
    """Takes out again what went in, as long as nobody has typed among it. True once it was seen to go. An empty box says nothing before the words have
    stood in it: an agent that reads nothing just then has them still before it."""
    end, stood, tries, rest = time.monotonic() + 4, False, 0, bare(words)
    while time.monotonic() < end:
        try:
            look = Look(id)
        except No:
            return False
        why = look.refuses(to, talk)
        if why and why["kind"] == "talk":  # it is not theirs to clear
            return False
        if why and why["kind"] != "unknown" or not look.box and not stood:
            time.sleep(0.05)
        elif not look.box:
            return True
        elif not look.holds(words) and (not look.ours or bare(look.box) not in bare(words)):  # a folded one is ours only if it counts as much
            return False
        elif look.mark is None and not look.holds(words) and not (stood and rest.startswith(bare(look.box))):
            return False  # nobody says who typed there: only what our own keys have left of the words is ours, and that is their beginning
        else:
            stood = True
            if look.mark is None:
                rest = bare(look.box) if not FOLDED.fullmatch(look.box.strip()) else rest

            def same():
                fresh = Look(id)
                return fresh.box == look.box and _owner_of(fresh.now) == _owner_of(look.now)
            tries += system.keys(id, ["ctrl+u"] if tries < 3 + words.count("\n") else ["backspace"], look.mark, None if look.mark is not None else same)[1]
            time.sleep(0.03)
    return False


def record_of(front, agent):
    """(the file in which an agent writes its conversation, how long that is), None where that is not to be seen."""
    talk_fn = globals().get("talk_of")
    talk = talk_fn({"foreground": front, "status": {"app": AGENTS.get(agent)}}) if talk_fn else None
    try:
        return (talk[3], os.path.getsize(talk[3])) if talk and talk[3] else None
    except OSError:
        return None


def arrived(look, known, words, limit=5):
    """The agent has these very words: they are on its record since, as a message or among those that wait. Of Antigravity nobody knows."""
    if not globals().get("talk_of"):
        return False
    end = time.monotonic() + (limit if look.agent != "agy" else 0)
    while time.monotonic() < end:
        now = record_of(look.front, look.agent)
        if now and now != known:
            try:
                with open(now[0], "rb") as f:
                    f.seek(known[1] if known and known[0] == now[0] else 0)
                    if any(bare(said) == bare(words) for line in f.read().split(b"\n") for said in said_in(line)):
                        return True
            except OSError:  # it has just been taken away. The words are in all the same, and nobody may send them again for that
                pass
        time.sleep(0.03)
    return False


def said_in(line):
    """The words of a person's message in a line of an agent's record, if it is one: Claude Code's, one that waits there, Codex's."""
    if b'"user"' not in line and b'"enqueue"' not in line:
        return []
    try:
        row = json.loads(line.decode("utf-8", "replace"))
        said = row.get("content") if row.get("type") == "queue-operation" else (row.get("message") or row.get("payload") or {}).get("content")
        said = said if isinstance(said, str) else "".join(part.get("text") or "" for part in said if isinstance(part, dict))
        return [re.sub("</?pasted_content[^>]*>", "", said)]  # Codex says so what was folded in its box
    except (ValueError, TypeError, AttributeError):  # half a line, or another kind
        return []
