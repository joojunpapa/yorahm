# Which conversation stands on a terminal of Claude Code's, and what its last answer begins with. Its record is read by transcript.py.
#
#   resolve <terminal>               {"sct":"resolved","pid":..,"sessionId":..,"cwd":..,"exists":..,"window":{"all","models"}}
#                                    | {"sct":"none","why":..} — window = the auto-compact window the machine sets (D191)
#   last <terminal>                  {"sct":"last","text":..}: the opening line of the session's last answer, for the done
#                                    alert (D124) — text null when there is none
import json
import os
import re
import sys

SESSION_ID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")


def locate(terminal):
    """(the process in front of the terminal, the file of the session that it shows), or (None, why there is none). NoAnswer where nobody
    knows: the phone clears what it shows of a conversation only where there is none."""
    state, ok = system.get(terminal)
    if not ok and state["error"]["kind"] == "gone":
        return None, "terminal"
    if not ok or not tells_who(state):
        raise NoAnswer("unknown", "who is in front of it")
    pid = (state.get("foreground") or {}).get("pid")
    if not isinstance(pid, int):
        return None, "no-program"
    data = session_of(pid, bool(state.get("status")))
    if data is None:
        return None, "no-claude"
    if not data.get("sessionId"):
        raise NoAnswer("unknown", "which of its sessions stands there")
    return (pid, data) if SESSION_ID.match(str(data["sessionId"])) else (None, "session-id")


def resolve(terminal):
    pid, data = locate(terminal)
    if pid is None:
        return say({"sct": "none", "why": data})
    session_id = str(data["sessionId"])
    say({"sct": "resolved", "pid": pid, "sessionId": session_id, "cwd": data.get("cwd"),
         "exists": transcript(session_id) is not None, "window": compact_window(data.get("pid") or pid, data.get("cwd"))})


WINDOW_ENV = "CLAUDE_CODE_AUTO_COMPACT_WINDOW"
WINDOW_VALUE = re.compile(r"^(\d+(?:\.\d+)?)([km]?)$")


def compact_window(pid, cwd):
    """The auto-compact window the machine sets for this Claude Code (D191) — it differs per machine, so the app cannot
    know it alone: {"all": tokens or None, "models": {model: tokens}}. Measured 2026-12-06 on 2.1.337: the variable in
    the environment beats modelSettings.<model>.autoCompactWindow, which beats autoCompactWindow. A settings file's env
    block counts as the variable; among files the nearest wins — local, project, user (not measured). Nothing set:
    Claude Code picks it itself (400k on 2.1.337, 1m on 2.1.333), and the app uses that default."""
    places = [os.path.join(cwd, ".claude", n) for n in ("settings.local.json", "settings.json")] if cwd else []
    files = [s for s in map(read_json, places + [os.path.join(HOME, ".claude/settings.json")]) if isinstance(s, dict)]
    envs = [s["env"] for s in files if isinstance(s.get("env"), dict)]
    told = first_tokens([environment(pid).get(WINDOW_ENV)] + [e.get(WINDOW_ENV) for e in envs])
    if told is not None:
        return {"all": told, "models": {}}
    models = {}
    for s in reversed(files):  # the user's first, so a nearer file overwrites it
        per_model = s.get("modelSettings")
        for model, own in per_model.items() if isinstance(per_model, dict) else ():
            n = tokens(own.get("autoCompactWindow")) if isinstance(own, dict) else None
            if n is not None:
                models[model] = n
    return {"all": first_tokens([s.get("autoCompactWindow") for s in files]), "models": models}


def first_tokens(values):
    return next((n for n in map(tokens, values) if n is not None), None)


def read_json(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def environment(pid):
    try:
        return process_env(pid)
    except OSError:
        return {}


def tokens(value):
    """1000000, "1m" or "400k" as a token count; None for anything else (a per-model table, a typo)."""
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value if value >= 1000 else None
    m = WINDOW_VALUE.match(value.strip().lower()) if isinstance(value, str) else None
    if not m:
        return None
    n = int(float(m.group(1)) * {"": 1, "k": 1000, "m": 1000000}[m.group(2)])
    return n if n >= 1000 else None


def last(terminal, tail=1048576, width=200):
    """The first non-empty line of the last answer's text, read from the file's end (one line can be 0.7 MB)."""
    pid, data = locate(terminal)
    path = transcript(str(data["sessionId"])) if pid is not None else None
    text = None
    if path is not None:
        with open(path, "rb") as f:
            size = os.path.getsize(path)
            f.seek(max(0, size - tail))
            lines = f.read().split(b"\n")
        for raw in reversed(lines):
            try:
                record = json.loads(raw)
            except ValueError:
                continue
            if not isinstance(record, dict) or record.get("type") != "assistant" or record.get("isSidechain"):
                continue
            content = (record.get("message") or {}).get("content")
            words = [b.get("text", "") for b in content if isinstance(b, dict) and b.get("type") == "text"] if isinstance(content, list) else []
            first = next((l.strip() for l in "\n".join(words).splitlines() if l.strip()), None)
            if first:
                text = first if len(first) <= width else first[:width] + "…"
                break
    say({"sct": "last", "text": text}, ensure_ascii=False)


if __name__ == "__main__":
    COMMANDS.update({
        "resolve": lambda args: resolve(args[1]),
        "last": lambda args: last(args[1]),
    })
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
