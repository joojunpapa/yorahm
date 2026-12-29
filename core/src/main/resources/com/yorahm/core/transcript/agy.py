"""Read the transcript of Antigravity CLI (agy) sessions (D236). The models and the official quota are in agy_quota.py, which goes in front of
this file with what asks for them."""
import json
import os
import re
import sys
from pathlib import Path

UUID_RE = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
FD_DB_RE = re.compile(r"/conversations/(" + UUID_RE + r")\.db(?:-wal|-shm)?$")
FD_LOCK_RE = re.compile(r"/presence/(" + UUID_RE + r")\.lock$")
USER_REQUEST_RE = re.compile(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", re.S)
EFFORT_SUFFIX_RE = re.compile(r"-(none|low|medium|high|xhigh|max)$")


def app_data_dir(pid=None):
    env = process_env(pid) if pid else os.environ
    home = Path(env.get("HOME") or Path.home())
    return (home / ".gemini" / "antigravity-cli").resolve()


def locate(program, data_dir, known=""):
    """Map a live agy PID to its exact conversation UUID via its open DB or presence lock FDs. While it has two of them open, a helper's beside its
    own or the next one already, it is the one that the phone knows. Is that none of them, nobody can tell: NoAnswer."""
    pid = program["pid"]
    root_str = str(data_dir)
    ids = set()
    for fd in Path("/proc/%d/fd" % pid).iterdir():
        try:
            target = os.readlink(str(fd))
        except OSError:
            continue
        if not target.startswith(root_str + "/"):
            continue
        match = FD_DB_RE.search(target) or FD_LOCK_RE.search(target)
        if match:
            ids.add(match.group(1))
    if not ids:
        return None
    if len(ids) > 1 and known not in ids:
        raise NoAnswer("unknown", "which of its conversations stands there")
    cid = known if known in ids else next(iter(ids))
    transcript = (data_dir / "brain" / cid / ".system_generated" / "logs" / "transcript.jsonl").resolve()
    if data_dir not in transcript.parents or not transcript.is_file():
        return None
    return transcript, cid


def fields(data, *path):
    """The numbers of one message inside another, by their own numbers. agy keeps its records as protocol buffers, whose names are not in them."""
    found, at = {}, 0

    def number():
        nonlocal at
        value = shift = 0
        while True:
            value, shift, at = value | (data[at] & 127) << shift, shift + 7, at + 1
            if data[at - 1] < 128:
                return value

    while at < len(data):
        key = number()
        kind, key = key & 7, key >> 3
        if kind == 0:
            found[key] = number()
            continue
        size = number() if kind == 2 else {1: 8, 5: 4}[kind]
        if kind == 2 and path and key == path[0]:
            return fields(data[at:at + size], *path[1:])
        at += size
    return {} if path else found


def room(data_dir, cid):
    """How much of its context is left, in percent, as agy's own status line has it. Each answer says how much it took and where agy compacts by itself:
    in four conversations (1.6.4, 2026-12-26), and the same as on the screen in the three that showed it. The sizes of a page's rows do not say it: they
    count otherwise. None: it does not say, or no longer in this way."""
    try:
        import sqlite3
    except ImportError:  # a Python that was built without it
        return None
    try:
        db = sqlite3.connect((data_dir / "conversations" / (cid + ".db")).as_uri() + "?mode=ro", uri=True, timeout=0.3)
        for row in db.execute("SELECT data FROM gen_metadata ORDER BY idx DESC LIMIT 3"):
            said = fields(row[0], 1, 9, 10)
            if said.get(1, 0) > 0 and said.get(4, 0) >= 10000:
                return max(0, min(100, round(100 - said[1] * 100 / said[4])))
    except (LookupError, TypeError, ValueError, sqlite3.Error):
        pass
    return None


def unwrap_user(content):
    if not isinstance(content, str):
        return ""
    match = USER_REQUEST_RE.search(content)
    if match:
        return match.group(1).strip()
    cleaned = re.sub(r"<ADDITIONAL_METADATA>.*?</ADDITIONAL_METADATA>", "", content, flags=re.S)
    cleaned = re.sub(r"<USER_SETTINGS_CHANGE>.*?</USER_SETTINGS_CHANGE>", "", cleaned, flags=re.S)
    return cleaned.strip()


def effort_of(model):
    if not isinstance(model, str):
        return None
    match = EFFORT_SUFFIX_RE.search(model)
    return match.group(1) if match else None


def summarize_args(args, limit=1500):
    if isinstance(args, str):
        return args[:limit]
    if not isinstance(args, dict):
        return ""
    for key in ("CommandLine", "Path", "Query", "query", "Url", "Prompt", "toolSummary"):
        value = args.get(key)
        if isinstance(value, str) and value.strip():
            return value.strip().strip('"')[:limit]
    parts = []
    for k, v in args.items():
        if isinstance(v, (str, int, float, bool)):
            parts.append("%s=%s" % (k, str(v).strip('"')))
    return " ".join(parts)[:limit]


def records(entry):
    """Expand one transcript.jsonl entry into zero or more normalized UI rows."""
    typ = entry.get("type")
    step = entry.get("step_index")
    key = str(step) if step is not None else None
    at = entry.get("created_at") if isinstance(entry.get("created_at"), str) else None
    out = []
    if typ == "USER_INPUT":
        text = unwrap_user(entry.get("content"))
        # D233: pictures sent with it, as agy keeps them (its own uploaded copies).
        pictures = [m.get("uri") for m in (entry.get("media") or []) if isinstance(m, dict)
                    and isinstance(m.get("uri"), str) and str(m.get("mime_type") or "").startswith("image/")]
        if text or pictures:
            row = {"kind": "user", "id": key, "text": text[:20000], "at": at}
            if pictures:
                row["pictures"] = pictures[:20]
            out.append(row)
        return out
    if typ == "PLANNER_RESPONSE":
        model = entry.get("model") if isinstance(entry.get("model"), str) else None
        effort = effort_of(model)
        tokens = sum(entry.get(k) for k in ("input_tokens", "cache_read_tokens", "output_tokens")
                     if isinstance(entry.get(k), int))
        tokens = tokens if tokens > 0 else None
        thinking = entry.get("thinking")
        if isinstance(thinking, str) and thinking.strip():
            out.append({"kind": "thinking", "id": key, "text": thinking.strip()[:4000],
                        "model": model, "effort": effort, "tokens": tokens, "at": at})
        calls = entry.get("tool_calls")
        if isinstance(calls, list):
            for idx, call in enumerate(calls):
                if not isinstance(call, dict):
                    continue
                name = call.get("name") if isinstance(call.get("name"), str) else "tool"
                call_id = "%s:%d" % (key or "t", idx)
                out.append({"kind": "tool", "id": call_id, "name": name,
                            "text": summarize_args(call.get("args")),
                            "model": model, "effort": effort, "tokens": tokens, "at": at})
        content = entry.get("content")
        if isinstance(content, str) and content.strip():
            out.append({"kind": "assistant", "id": key, "text": content[:20000],
                        "model": model, "effort": effort, "tokens": tokens, "at": at})
        elif not out and (model or tokens):
            out.append({"kind": "settings", "id": key, "model": model, "effort": effort, "tokens": tokens, "at": at})
        return out
    if typ == "ERROR_MESSAGE":
        # The model has given no answer: no more of its limit, a request turned down, no network. That there are such lines, and with which
        # fields, is from agy's own reader of these records (1.6.4, 2026-12-24): there was no record with one to look at.
        said = [each.get("message") if isinstance(each, dict) else each for each in (entry.get("error"), entry.get("content"))]
        words = next((each for each in said if isinstance(each, str) and each.strip()), None)
        return [{"kind": "failed", "id": key, "text": words.strip()[:2000], "at": at}] if words else out
    if typ == "GENERIC":
        content = entry.get("content")
        exit_code = entry.get("exit_code")
        error = isinstance(exit_code, int) and exit_code != 0 or entry.get("status") == "ERROR"
        if isinstance(content, str) and content.strip():
            out.append({"kind": "result", "id": key, "text": content.strip()[:1500], "error": error, "at": at})
        return out
    return out


def page(terminal, known, start, end):
    there = agent_at(terminal, "agy")
    if there is None:
        return
    program = there[1]
    found = locate(program, app_data_dir(program["pid"]), known)
    if found is None:
        return say({"state": "empty"})
    path, identity = found
    left = room(app_data_dir(program["pid"]), identity) if end < 0 else None
    more = {} if left is None else {"left": left}
    say_page(path, identity, known, start, end, lambda entry: [dict(row, part=part) for part, row in enumerate(records(entry))], **more)


if __name__ == "__main__":
    if "COMMANDS" not in globals():
        # Alone, by its path, also where the file is stdin: what the app sends in front of it lies beside it. A pipe has no such place.
        here = os.path.dirname(os.path.realpath("/proc/self/fd/0" if sys.argv[0] == "-" else sys.argv[0]))
        for part in ("../hc/common.py", "../system/system.py", "../system/hc.py", "../hc/programs.py", "../system/hc_records.py", "pages.py", "agy_quota.py"):
            with open(os.path.join(here, part), encoding="utf-8") as f:
                exec(f.read())
    COMMANDS.update({"page": lambda args: page(args[1], args[2], int(args[3]), int(args[4]))})
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
