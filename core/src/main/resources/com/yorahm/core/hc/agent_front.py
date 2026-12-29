# What stands in front in Codex and Antigravity (D257). [Front] reads that once, for the phone to show (`look`) and for every
# message and key to be held against: the two cannot differ. THAT Codex asks something its report says; WHAT it asks is on Codex's own
# record ([open_calls]), and its terminal only has to show that it is this very request ([asked_for]). Measured on Codex 0.179.0
# and Antigravity 1.6.2 (2026-12-23).
#
#   look <terminal>                           what stands in front of a Codex or Antigravity session: text and "dialog" for a
#                                             menu or a dialog that waits for keys, what it asks to do — of Codex from its own
#                                             record —, Codex's list of models or efforts ([Front]): the phone has no reading
#                                             of its own for these
import glob
import hashlib
import json
import os
import re

# The first choice of a request, and one that is for this once.
FIRST = re.compile(r"[>› ]*1\.\s")
ONCE = re.compile(r"[>› ]*1\.\s+(?:Yes, (?!and\b)|Allow(?:  |$))")
# What Codex leaves out of a request too long for the terminal: 「[… 34 lines] ^a view all」, all its lines counted.
CUT = re.compile(r"\s*\[… \d+ lines?\]")
# What goes on by itself in a dialog that stays the same one.
CLOCKS = re.compile(r"auto-resolves in [\dhms ]+|\b\d+[smhd] ago\b")
AGY_DB = re.compile(r"^\d+ (.*/\.gemini/antigravity-cli/(?:conversations|presence)/[0-9a-f-]{36})\.(?:db(?:-wal|-shm)?|lock)$", re.M)


# What follows on the choices of a request.
FOOT = re.compile(r"\s*(?:Press enter|enter to|esc to|↑/↓) ")


def squeeze(text):
    """Without its blanks: a terminal wraps lines wherever they end."""
    return "".join(text.split())


def reads(lines, whole, cut):
    """Whether these lines of a terminal read [whole] or, [cut] short, its beginning. Where a line ends a blank can be gone, or
    none was there; everywhere else 「a b」 is not 「ab」."""
    whole, at = " ".join(whole.split()), 0
    for line in filter(None, (" ".join(line.split()) for line in lines)):
        at += whole[at:at + 1] == " "
        if not whole.startswith(line, at):
            return False
        at += len(line)
    return cut or at == len(whole)


# How far back in a record a call without an end is looked for; the longest one seen had 375 KB.
TAIL = 1 << 22
# In the scripts by which newer models call their tools: a comment, a text, a tool being called, a name in what it is given,
# a comma too many.
SCRIPT = re.compile(r"""//[^\n]*|/\*.*?\*/|(["'`])((?:\\.|(?!\1)[^\\])*)\1|\btools\.(\w+)\s*\(|([A-Za-z_$][\w$]*)(?=\s*:)"""
                    r"""|,(?=\s*[}\]])""", re.S)
ESCAPED = {"n": "\n", "t": "\t", "r": "\r", "b": "\b", "f": "\f", "v": "\v", "0": "\0", "\n": ""}


def script_calls(script):
    """The tools a script calls and what it gives them: [(name, argument)]. None for what it works out only as it runs, or
    says in a way not known here."""
    def letter(m):
        return chr(int(m[1].strip("ux{}"), 16)) if len(m[1]) > 1 else ESCAPED.get(m[1], m[1])

    def plain(m):
        """The same as JSON has it, a tool marked with a letter that stands in no JSON."""
        quote, words, name, key = m.groups()
        if quote == "`" and re.match(r"(?:[^\\]|\\.)*?\$\{", words, re.S):
            return " tools " if "tools" in words else " $ "
        if quote:
            return json.dumps(re.sub(r"\\(u\{[0-9a-fA-F]+\}|u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|.)", letter, words, flags=re.S))
        return "\0%s\0" % name if name else '"%s"' % key if key else ""
    text, calls = SCRIPT.sub(plain, script), []
    for m in re.finditer("\0(\\w+)\0\\s*", text):
        try:
            args, end = json.JSONDecoder().raw_decode(text, m.end())
        except ValueError:
            args, end = None, m.end()
        calls.append((m[1], args if re.compile(r"\s*\)").match(text, end) else None))
    # A tool called in another way: by another name, or out of a text.
    other = re.search(r"\b(?:tools|globalThis|this|eval|Function)\b", re.sub(r'"(?:[^"\\]|\\.)*"', "", text))
    return calls + ([(None, None)] if other else [])


def codex_records(pid):
    """The files in which Codex's process [pid] records its talk, and those of its sub-agents and side chats. It has them open.
    Where it hides that, the lock that it holds on each talk still says which they are (codex_home.py)."""
    files = files_of(pid)
    if files is not None:
        return set(re.findall(r"^\d+ (.*/rollout-[^/]*\.jsonl)$", files, re.M))
    try:
        home = home_of(pid)
        return [path for talk in written(pid, home) for path in glob.glob("%s/sessions/*/*/*/rollout-*-%s.jsonl" % (home, talk))]
    except (OSError, ValueError):
        return []


def open_calls(pid):
    """The calls of Codex's process [pid] that have no end on record, the latest first: [{id, tool, args, folder, who}], out of
    all it writes ([codex_records]). A call that only runs is among them."""
    calls = []
    for path in sorted(codex_records(pid)):
        try:
            with open(path, "rb") as f:
                meta = json.loads(f.readline().decode("utf-8"))["payload"]
                f.seek(max(0, os.path.getsize(path) - TAIL))
                calls += turn_calls(f.read().split(b"\n"), meta)
        except (OSError, ValueError, KeyError, TypeError):
            pass
    return calls


def turn_calls(lines, meta):
    """[open_calls] of one record, from its last [lines]: those of the turn that goes on, not one that a Codex killed in the
    middle has left before it."""
    ends, found, folder = {}, [], meta.get("cwd")
    for line in reversed(lines):
        if b'"type":"task_started"' in line:
            break
        if not re.search(br'"type":"(?:turn_context|(?:custom_tool|function)_call(?:_output)?)"', line):
            continue
        try:
            entry = json.loads(line.decode("utf-8"))
            call = entry["payload"]
        except (ValueError, KeyError, TypeError):  # the first line may be cut
            continue
        kind, name, ident = str(call.get("type")), call.get("name"), call.get("call_id")
        if entry["type"] == "turn_context":
            folder = call.get("cwd") or folder
        elif kind.endswith("_output"):
            said = call.get("output")
            said = said if isinstance(said, str) else "".join(str(part.get("text")) for part in said or [])
            ends.setdefault(ident, []).append(said)
        elif kind == "custom_tool_call" and name == "exec":
            # A script can say something before its end, and be put aside while it runs on (「Script running with cell ID 7」).
            if not any(re.match("Script (?!running)|aborted by user", said) for said in ends.get(ident, [])):
                found += [(ident, tool, args) for tool, args in script_calls(call.get("input") or "")]
        elif ident not in ends:
            args = call.get("input") if kind == "custom_tool_call" else json.loads(call.get("arguments") or "null")
            found.append((ident, "__".join(filter(None, (call.get("namespace"), name))), args))
    who = (meta.get("agent_path") or meta.get("agent_nickname")) if isinstance(meta.get("source"), dict) else None
    return [{"id": ident, "tool": tool, "args": args, "folder": folder, "who": who} for ident, tool, args in found]


def rights(permissions):
    """The rights a call names, as Codex writes them: 「network; read `/a`, `/b`; write `/c`」."""
    files = permissions.get("file_system") or {}
    return "; ".join((["network"] if (permissions.get("network") or {}).get("enabled") else []) +
                     ["%s %s" % (way, ", ".join("`%s`" % path for path in files[way])) for way in ("read", "write") if files.get(way)])


def fits(call, lines, first, cut):
    """[call] as the phone shows it, its kind and all of what it asks, if the terminal's [lines] over the [first] choice are
    what Codex writes for it: all of that or, where it is [cut] short, the beginning. None if not."""
    tool, args, over = call["tool"] or "", call["args"], lines[:first]

    def told(whole):
        """The line from which on they read [whole]."""
        start = whole.split(" ")[0]
        return next((i for i in range(len(over)) if over[i].strip().startswith(start) and reads(over[i:], whole, cut)), None)

    def under(start):
        """What they read from the lowest one that begins so."""
        at = last(over, lambda line: line.strip().startswith(start))
        return "" if at is None else squeeze("".join(over[at:]))
    if tool == "exec_command":
        why, rule, command = args.get("justification") or "", rights(args.get("additional_permissions") or {}), args["cmd"]
        folder = os.path.normpath(os.path.join(call["folder"], args.get("workdir") or "."))
        what = {"kind": "run", "what": command, "folder": folder, "reason": why, "rights": rule}
        if args.get("shell"):  # the terminal says nothing of it
            what["what"] += "\n\n→ shell " + args["shell"]
        whole = ("Permission rule: " + rule if rule else "") + "$ " + command
        if why and told("Reason: " + why + whole) is not None:
            return what
        at = told(whole)
        if at is not None:  # with a reason of Codex's own: a rule of the person's asks, or it failed in the sandbox
            said = " ".join(map(str.strip, (blocks(over[:at]) or [[]])[0]))
            if said.startswith("Permission rule: "):  # one that the record does not have
                return None
            return dict(what, reason=said[8:] if said.startswith("Reason: ") else "")
        host = re.match('Doyouwanttoapprovenetworkaccessto"([^"]+)"', under("Do you want to approve network"))
        return dict(what, kind="network", what="%s\n\n$ %s" % (host[1], command)) if host and host[1] in squeeze(command) else None
    if tool == "apply_patch":
        paths = {os.path.join(call["folder"], path.strip())
                 for path in re.findall(r"(?m)^\*\*\* (?:(?:Add|Update|Delete) File|Move to): (.+)", args)}
        at = told("".join("Destination: " + path for path in sorted(paths))) if paths else None
        said = " ".join(map(str.strip, over[last(over[:at], re.compile(r"\s*Description: ").match) or 0:at])).split("Description: ")[-1]
        what = {"kind": "edit", "what": args, "folder": call["folder"], "reason": "" if said == "Apply proposed file edits" else said}
        return None if at is None else what
    if tool == "write_stdin":
        typed = re.sub(r"\\u0*([0-9a-f]+)", r"\\u{\1}", json.dumps(args["chars"], ensure_ascii=False))
        what = {"kind": "input", "what": "%s\n\n→ terminal %s" % (typed, args["session_id"])}
        there = squeeze("to terminal %s?" % args["session_id"]) in under("Would you like to send input")
        return what if there and told("Input: " + typed) is not None else None
    if tool.endswith("request_permissions"):
        why, rule = args.get("reason") or "", rights(args["permissions"])
        whole = ("Reason: " + why if why else "") + "Permission rule: " + rule
        return {"kind": "rights", "what": rule, "reason": why} if rule and told(whole) is not None else None
    if tool.startswith("mcp__"):
        # Codex shows three of the parameters, 60 letters of each, and asks in words of its own for the tools it knows
        # (mcp_tool_approval_templates.rs).
        texts = {key: value if isinstance(value, str) else json.dumps(value, ensure_ascii=False) for key, value in args.items()}
        short = [" ".join(value.split()) for value in texts.values()]
        seen = under("Allow ")
        shown = sum(":" + squeeze(value if len(value) <= 60 else value[:57] + "...") in seen for value in short)
        named = re.search('toruntool"([^"]+)"', seen)
        right = tool.endswith("__" + re.sub(r"\W", "_", named[1])) if named else seen and args
        what = "\n".join([tool[5:].replace("__", ".", 1)] + ["%s: %s" % text for text in texts.items()])
        return {"kind": "tool", "what": what} if right and shown >= min(3, len(args)) else None
    if tool.endswith("request_user_input"):
        page = last(over, re.compile(r"\s*Question \d+/\d+ ").match)
        if page is None:
            return {"kind": "question"} if under("Submit with unanswered") else None
        asked = args["questions"][int(re.search(r"\d+", over[page])[0]) - 1]
        parts = [asked["question"]] + ["%s  %s" % (choice["label"], choice["description"]) for choice in asked["options"]]
        seen, shown = squeeze("".join(over[page + 1:])), squeeze("".join(lines[page:]))
        whole = all(squeeze(part) in shown for part in parts)
        return {"kind": "question", "what": "" if whole else "\n".join(parts)} if seen and seen in squeeze(parts[0]) else None


def asked_for(lines, calls):
    """(the id of the call, the request as [fits] has it, the key that says yes to it) for the one of Codex's open [calls] that
    its terminal asks about; three times None when none fits, or more than one do. Two requests at once come up in any order:
    only what they say tells them apart. Two that say the same are one to a person, with the ids of both."""
    first, nothing = last(lines, FIRST.match), (None, None, None)
    foot = last(lines[:first], str.strip)
    cut, fit = foot is not None and bool(CUT.match(lines[foot])), {}
    if any(re.match(r"\s*Environment: (?!local$)", line) for line in lines[:first]):
        return nothing  # to be done on another machine: the phone has no word for that
    for call in calls:
        try:
            what = fits(call, lines, foot if cut else first, cut)
        except (AttributeError, IndexError, KeyError, TypeError):  # not of the shape known
            what = None
        if what:
            what = {name: value for name, value in dict(what, who=call["who"]).items() if value}
            fit.setdefault(json.dumps(what, sort_keys=True), (what, call["tool"], set()))[2].add(str(call["id"]))
    # One that a script works out only as it runs could be the one that asks: the terminal does not say everything.
    if len(fit) != 1 or any(c["args"] is None and c["tool"] in (None, next(iter(fit.values()))[1]) for c in calls):
        return nothing
    what, _, ids = next(iter(fit.values()))
    if what["kind"] == "question":
        return " ".join(sorted(ids)), what, None
    # The letter that the choice names, 「(y)」, can be set otherwise, and a number can then stand for another choice.
    own = first is not None and ONCE.match(lines[first]) and (re.search(r"\((\S)\)$", lines[first]) or [None, "1"])[1]
    if not own or own == "1" and any(line.endswith("(1)") for line in lines[first + 1:]):
        return nothing
    return " ".join(sorted(ids)), what, own


def proto_bytes(data, *path):
    """Bytes of a length-delimited protobuf field along [path], None if absent."""
    at, end = 0, len(data)

    def num():
        nonlocal at
        v = s = 0
        while True:
            v, s, at = v | (data[at] & 127) << s, s + 7, at + 1
            if data[at - 1] < 128:
                return v
    try:
        while at < end:
            k = num()
            w, k = k & 7, k >> 3
            if w == 0:
                num()
                continue
            n = num() if w == 2 else {1: 8, 5: 4}[w]
            c, at = data[at:at + n], at + n
            if w == 2 and k == path[0]:
                return proto_bytes(c, *path[1:]) if len(path) > 1 else c
    except (IndexError, KeyError):
        pass


def agy_from_record(body, pid):
    """(which call, all of its command) out of the record that Antigravity has open: a call that waits there has the status 9, with its command
    whole (1.6.4). Only where what stands on the terminal, [body], is the beginning of a single one, and no record is left unread: the window
    could be about a call in that."""
    rows, hidden_n = list(body), None
    while rows and not rows[-1].strip():
        rows.pop()
    m = rows and re.match(r"^\s*⋯ \((\d+) lines? hidden\)\s*$", rows[-1])
    if m:
        hidden_n = int(m[1])
        rows.pop()
    elif rows and rows[-1].endswith("..."):
        rows[-1] = rows[-1][:-3]
    files = pid and any(r.strip() for r in rows) and files_of(pid)
    if not files:
        return None, None
    try:
        import sqlite3
    except ImportError:
        return None, None
    fit = {}
    for p in sorted({u.replace("/presence/", "/conversations/") + ".db" for u in AGY_DB.findall(files)}):
        try:
            db = sqlite3.connect("file:%s?mode=ro" % p.replace("%", "%25").replace("?", "%3F").replace("#", "%23"), uri=True, timeout=0.3)
            try:
                for (meta,) in db.execute("SELECT metadata FROM steps WHERE status = 9 AND metadata IS NOT NULL"):
                    t = proto_bytes(bytes(meta), 4)
                    raw = t and proto_bytes(t, 2) == b"run_command" and proto_bytes(t, 3)
                    cmd = (json.loads(raw.decode("utf-8")) if raw else {}).get("CommandLine")
                    if isinstance(cmd, str) and cmd:
                        lines_of = cmd.splitlines()
                        ok = len(lines_of) > hidden_n and reads(rows, "\n".join(lines_of[:-hidden_n]), cut=False) if hidden_n is not None else reads(rows, cmd, cut=True)
                        if ok:
                            if not proto_bytes(t, 1):
                                return None, None  # which call it is cannot be told
                            fit.setdefault(cmd, set()).add(proto_bytes(t, 1).decode("utf-8", "replace"))
            finally:
                db.close()
        except (OSError, ValueError, TypeError, AttributeError, sqlite3.Error):
            return None, None
    if len(fit) != 1:
        return None, None
    cmd, calls = next(iter(fit.items()))
    # The name of the dialog leaves blanks out: of two commands that differ only by those the phone would answer the wrong one.
    return " ".join(sorted(calls)) + " " + hashlib.sha256(cmd.encode("utf-8", "replace")).hexdigest(), cmd


def agy_asked(lines, now):
    """(call_id, the command Antigravity asks to run, whether a part of what it asks is left out or may be). When the terminal
    hides lines, the full command is taken from Antigravity's own open DB only if the visible prefix matches one pending call."""
    # From the first line that reads like the beginning to the last that reads like the choice: a command can hold both.
    head = next((i for i, line in enumerate(lines) if AGY_ASKS.match(line)), None)
    first = last(lines, re.compile(r"[>› ]*1\.\s+Yes, run command$").match)
    if head is None:
        # The terminal is too low even for the question: it is full, and nothing in it has the rule that a request hangs from. The bar has two rows.
        full = len(lines) + 2 >= (now.get("rows") or 0) and last(lines, AGY_RULE.fullmatch) is None
        return None, None, first is not None or full and (now.get("status") or {}).get("kind") == "permission"
    editor, rule = lines[head].endswith("Editor"), last(lines[:head], AGY_RULE.fullmatch)  # 1 is a letter in the editor
    top, end = 0 if rule is None else rule + 1, None if editor else first
    hidden = agy_cut("\n".join(lines[top:end]).strip().split("\n"), now)
    if first is None or editor or (now.get("status") or {}).get("kind") != "permission":
        return None, None, hidden
    # Its reason stands over the question, under a rule; the command three columns in, but where the terminal has wrapped it.
    why, command = " ".join(map(str.strip, lines[top:head])).strip(), "\n".join(re.sub("^   ", "", line) for line in lines[head + 1:end])
    command = re.sub(r"\s*\nRun this command\?\s*$", "", command).strip("\n")
    call = None
    if hidden:
        call, full = agy_from_record(command.split("\n"), (now.get("foreground") or {}).get("pid"))
        if full is None:
            return None, None, True
        command, hidden = full, False
    what = {"kind": "run", "what": command, "reason": re.sub("^Reason: ", "", why)}
    return call, {name: value for name, value in what.items() if value}, hidden


def agy_cut(rows, now):
    """Antigravity leaves something out of a request: of a command all but four lines (「⋯ (4 lines hidden)」), and what is over a
    third of the terminal's rows, over five where that is less, with 「...」 behind the rest (its ToolConfirmationModel, 1.6.2).
    A command can end like that by itself (「go test ./...」). Two rows less count as cut too: how many it goes by is not seen.
    Its editor for the whole command, on ctrl+g, says which lines it shows when they are not all (「(1–12 of 53 lines)」)."""
    most, seen = max((now.get("rows") or 0) // 3 - 2, 5), 0
    for i, row in enumerate(rows):
        seen += len(row.encode("utf-8"))
        if re.search(r"⋯ \(\d+ lines? hidden\)|^\s*\(\d+–\d+ of \d+ lines\)$", row) or \
                row.endswith("...") and (i + 1 >= most or seen >= most * ((now.get("cols") or 80) - 6)):
            return True
    return False


class Front:
    """What stands in front on a Codex or Antigravity terminal. [takes] = what is typed goes into its input box, for a message
    or, in [shell] mode, for a command; [box] = the words in it. If not, something else has the keys: [lines] = its own, with
    what stands over them, [hints] = its foot. Of a request that hc reports: [asks] = all of what it asks, [call] = the call on
    Codex's record it comes from, [yes] = the key of its first choice; [hidden] = that is not known, or not all of it, and
    nothing says yes to it from the phone."""

    def __init__(self, agent, screen, now):
        lines, state = screen_lines(screen.rstrip("\n")), (now.get("status") or {}).get("state")
        self.agent, self.turn, self.works, self.asked = agent, now.get("turn"), state in ("working", "background"), asks(now)
        self.call, self.asks, self.yes, self.hidden = None, None, "1", False
        if agent == "codex":
            box, self.lines = codex_front(lines, now)
            self.takes, self.box, self.shell = box is not None, box and box[1], bool(box) and box[0] == "!"
            if self.asked and not self.takes:
                self.call, self.asks, self.yes = asked_for(self.lines, open_calls((now.get("foreground") or {}).get("pid")))
                self.hidden = self.asks is None
        else:
            self.box, waits, self.lines, self.shell = agy_front(lines, self.asked)
            self.takes = not waits  # its box may look otherwise than known
            if self.asked and waits:
                self.call, self.asks, self.hidden = agy_asked(self.lines, now)
        # A question is answered with the pad, everything else that is known with Allow and Deny.
        self.card = self.asks if self.asks and self.asks["kind"] != "question" else None
        self.hints = " ".join(line.strip() for line in (blocks(self.lines) or [[]])[0])

    def core(self):
        """What says which dialog it is, without the talk over it. Antigravity's hang from a rule, unless they fill the terminal.
        Codex has none: every block from the foot up to one that begins at the left edge, as the talk does (「• Running the
        tests (12s)」), and three at most while it works, when the answer over them can still grow."""
        if self.agent == "agy":
            rule = last(self.lines, AGY_RULE.fullmatch)
            return self.lines[0 if rule is None else rule + 1:]
        kept = []
        for block in blocks(self.lines):
            if kept and block[0][0] not in " ›↑▌" or len(kept) >= 3 and self.works:
                break
            kept.insert(0, block)
        return [line for block in kept for line in block]

    def dialog(self):
        """Which dialog it is and exactly how, with hc's turn and the call on record: a key for one request can never answer
        the next."""
        exact = CLOCKS.sub("", "\n".join(self.core()))
        which = json.dumps([self.turn, self.call, self.asks if self.call else re.sub(r"[›>]|\[[ x]\]", "", exact)])
        return ids(which, which + exact)

    def choices(self):
        """What its terminal offers for the request on the card, each with the key for it: [(the words as they stand there, the key)]. A long one goes on in
        the next line, further in than the rows and the foot. The key is the letter that a row names, 「(p)」, else its number, unless a number is some
        row's letter. Empty for anything that is not known just so, a row that may be cut above all: Allow and Deny are there then as before."""
        first, rows = last(self.lines, FIRST.match), []
        for line in self.lines[first:] if self.card and first is not None else []:
            row = re.match(r"\s*[›>]?\s*(\d)\. +(\S.*)$", line)
            if row and int(row[1]) == len(rows) + 1:
                rows.append([row[2].strip(), row.start(1)])
            elif rows and line.strip() and len(line) - len(line.lstrip()) > rows[0][1]:
                rows[-1][0] += " " + line.strip()
            elif not rows or line.strip() and not FOOT.match(line):
                return []
            else:
                break
        named = [re.search(r"\((\S|esc)\)$", words) for words, _ in rows]
        if len(rows) < 2 or any(key and key[1].isdigit() for key in named):
            return []
        return [(words, key[1] if key else str(i + 1)) for i, ((words, _), key) in enumerate(zip(rows, named))]

    def text(self):
        """What the phone shows of it: the last lines, and those from a little over the cursor on, without empty ones in a row;
        over them all of a question that the terminal has no room for."""
        lines = [line for i, line in enumerate(self.lines) if line.strip() or i and self.lines[i - 1].strip()]
        cursor = last(lines, re.compile(r"\s*[›>] ").match)
        shown = "\n".join(lines[max(0, min(len(lines) - 40, len(lines) if cursor is None else cursor - 5)):]).strip("\n")
        question = None if self.card else (self.asks or {}).get("what")
        return (question + "\n\n" if question else "") + re.sub(r"enter \w+ · s session", "OK · session", shown)

    def picker(self):
        """Codex's lists of models and efforts, for buttons: the rows as they stand, on which one the cursor is, and whether there
        are more over and under them than the eight it shows. None for anything else."""
        lines = self.core()
        head = last(lines, re.compile(r"  (?:Select Model and Effort|Select Reasoning Level .*|Advanced Reasoning)$").match)
        if self.agent != "codex" or self.takes or head is None:
            return None
        # From the tenth on a row has no number.
        rows = [row for row in (re.match(r"([› ])(?: \d+\. +| {5})(\S.*)$", line) for line in lines[head + 1:]) if row]
        at = next((i for i, row in enumerate(rows) if row[1] != " "), None)
        marks = [line.strip() for line in lines[head + 1:]]
        return None if at is None else {"heading": lines[head].strip(), "rows": [row[2] for row in rows], "at": at,
                                        "above": "↑" in marks, "below": "↓" in marks}

    def fields(self):
        """As the phone gets it."""
        out = {"text": self.text(), "dialog": self.dialog(), "menu": not self.takes and not self.card, "turn": self.turn,
               "asks": self.card and dict(self.card, choices=[words for words, _ in self.choices()]), "hidden": self.hidden or None, "picker": self.picker()}
        return {name: value for name, value in out.items() if value is not None}


def front(terminal, agent=None):
    """A [Front] of the terminal as it stands, None once it has said why there is none."""
    found = screen_and_record(terminal)
    if found is None:
        return None
    shown, now = found
    runs = agent_of(now)
    if runs not in ("codex", "agy") or agent not in (None, runs):
        return emit(False, "changed")
    return Front(runs, shown, now)


def look(terminal):
    seen = front(terminal)
    if seen is not None:
        emit(True, **seen.fields())


MODES.update({
    "look": lambda args: look(args[1]),
})
