"""SCT transcript helper. Runs on the machine that hosts a Claude Code session; the app sends it over SSH on every call,
so nothing is installed there (D96·D97). Python 3.6+ standard library only (one of the machines had 3.10).

  resolve <terminal>               {"sct":"resolved","pid":..,"sessionId":..,"cwd":..,"exists":..,"window":{"all","models"}}
                                   | {"sct":"none","why":..} — window = the auto-compact window the machine sets (D191)
  page <sessionId> <end> <bytes>   {"sct":"page","from":F,"to":T,"size":S}, then the records that start in [F, T)
  follow <pid> <sessionId> <from>  records as Claude Code writes them; {"sct":"switch"} or {"sct":"gone"}, then exit
  subagents <sessionId>            {"sct":"subagents","list":[{agentId, description, agentType, finished}]} (D22)
  last <terminal>                  {"sct":"last","text":..}: the opening line of the session's last answer, for the done
                                   alert (D124) — text null when there is none
  survey <days>                    {"sct":"survey",...}: record and block kinds nobody knows, in transcripts touched
                                   within <days> days — the daily format watch (D62 ②, the developer's daily check, outside this repo)

One JSON object per output line. A record goes out as its own JSON object plus "sctOffset" (where its line starts),
after dropping record types the app never draws and cutting long tool input and output — the phone reads over a phone
network, and one transcript line can be 0.7 MB (measured 2026-12-01).
"""
import glob
import json
import os
import re
import subprocess
import sys
import time

HOME = os.path.expanduser("~")
HC = os.path.join(HOME, ".local/bin/hc")
SESSION_ID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
AGENT_ID = re.compile(r"^a[0-9a-f]{6,40}$")
# Record types the app never draws — every top-level type in the 218 transcripts on three machines (Claude Code
# 2.1.287–2.1.333, 2026-12-01) is either here or read by the app. Anything else still reaches the phone, which counts
# what it cannot read (D62) — a new type costs bandwidth, never silence. Added since: api-request-route (2.1.337,
# 2026-12-05 — which provider and credential a request went through; no words).
NOISE = {
    "api-request", "api-request-blob", "api-request-shape", "data-flow-records", "data-flow-incomplete", "atis-latch",
    "isolation-latch", "mode", "permission-mode", "last-prompt", "file-history-snapshot", "file-history-delta",
    "tools-used", "derived-from", "queue-operation", "cost-state", "agent-setting", "continued-in",
    "fork-context-ref", "api-request-route",
}
# What the app reads (TranscriptParser — a core test keeps these two lists and the parser in step).
SHOWN = {"user", "assistant", "system", "attachment", "ai-title", "custom-title", "summary", "agent-name", "pr-link"}
BLOCKS = {
    "assistant": {"text", "thinking", "redacted_thinking", "tool_use", "server_tool_use"},
    "user": {"tool_result", "text", "image", "document"},
}
# Of the attachments, only messages that arrived while Claude was working (typed, from a channel, task notices).
KEEP_ATTACHMENTS = {"queued_command"}
TOOL_TEXT = 1500
ANY_TEXT = 20000
CHUNK = 65536
POLL_SEC = 0.4
CHECK_SEC = 1.0


def emit(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n")
    sys.stdout.flush()


def cut(s, n):
    return s if len(s) <= n else s[:n] + "…[+%d]" % (len(s) - n)


def limit(v, n):
    if isinstance(v, str):
        return cut(v, n)
    if isinstance(v, list):
        return [limit(x, n) for x in v]
    if isinstance(v, dict):
        if "data" in v and "media_type" in v:  # an inline image or file: the phone fetches files another way (D14)
            return {k: x for k, x in v.items() if k != "data"}
        return {k: limit(x, n) for k, x in v.items()}
    return v


# Copies and server-side details, measured as the bulk of a page (2026-12-01: of 158 KB, thinking signatures
# 66 KB, wireToolInputs 15 KB). The app counts thinking blocks and never shows their text.
DROP_KEYS = ("toolUseResult", "wireToolInputs", "serverClassifierContext", "serverClassifierRequest")
USAGE_KEYS = ("input_tokens", "output_tokens", "cache_creation_input_tokens", "cache_read_input_tokens")


def slim(obj):
    for key in DROP_KEYS:
        obj.pop(key, None)
    msg = obj.get("message")
    if isinstance(msg, dict):
        if isinstance(msg.get("usage"), dict):  # kept for the context gauge (D83)
            msg["usage"] = {k: v for k, v in msg["usage"].items() if k in USAGE_KEYS}
        content = msg.get("content")
        if isinstance(content, list):
            for i, block in enumerate(content):
                kind = block.get("type") if isinstance(block, dict) else None
                if kind in ("thinking", "redacted_thinking"):
                    content[i] = {"type": kind}
                elif kind == "tool_result":
                    block["content"] = limit(block.get("content"), TOOL_TEXT)
                elif kind == "tool_use":
                    block["input"] = limit(block.get("input"), TOOL_TEXT)
    return limit(obj, ANY_TEXT)


def send(raw, offset):
    # A record nested past Python's recursion limit used to end the helper on that line, every time (review
    # 2026-12-05): the conversation stopped there. It is reported as unreadable like any other bad line.
    try:
        obj = json.loads(raw.decode("utf-8"))
        if not isinstance(obj, dict):
            raise ValueError
        kind = obj.get("type")
        if kind in NOISE:
            return
        if kind == "attachment" and (obj.get("attachment") or {}).get("type") not in KEEP_ATTACHMENTS:
            return
        obj = slim(obj)
    except (ValueError, RecursionError):
        emit({"sct": "bad", "sctOffset": offset})
        return
    obj["sctOffset"] = offset
    emit(obj)


def session_file(pid):
    """~/.claude/sessions/<pid>.json when that pid is still the process that wrote it (pids are reused)."""
    try:
        with open(os.path.join(HOME, ".claude/sessions/%d.json" % pid)) as f:
            data = json.load(f)
        with open("/proc/%d/stat" % pid) as f:
            started = f.read().rsplit(")", 1)[1].split()[19]
    except (OSError, ValueError, IndexError):
        return None
    return data if isinstance(data, dict) and str(data.get("procStart")) == started else None


def transcript(target):
    """<sessionId> = the conversation; <sessionId>/<agentId> = one of its subagents (D22)."""
    session_id, _, agent = target.partition("/")
    if agent:
        if not AGENT_ID.match(agent):
            return None
        pattern = ".claude/projects/*/%s/subagents/agent-%s.jsonl" % (session_id, agent)
    else:
        pattern = ".claude/projects/*/%s.jsonl" % session_id
    found = glob.glob(os.path.join(HOME, pattern))
    return found[0] if len(found) == 1 else None


def subagents(session_id):
    out = []
    for meta in sorted(glob.glob(os.path.join(HOME, ".claude/projects/*/%s/subagents/agent-*.meta.json" % session_id)), key=os.path.getmtime):
        agent = os.path.basename(meta)[len("agent-"):-len(".meta.json")]
        try:
            with open(meta) as f:
                data = json.load(f)
        except (OSError, ValueError):
            data = {}
        out.append({"agentId": agent, "description": data.get("description"), "agentType": data.get("agentType"),
                    "finished": bool(data.get("finished"))})
    emit({"sct": "subagents", "list": out})


def locate(terminal):
    """(pid, session file) of the Claude Code in front of the terminal, or (None, why)."""
    out = subprocess.run([HC, "get", terminal, "--json"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                         universal_newlines=True).stdout
    try:
        pid = (json.loads(out).get("foreground") or {}).get("pid")
    except (ValueError, AttributeError):
        return None, "terminal"
    if not isinstance(pid, int):
        return None, "no-program"
    data = session_file(pid)
    if data is None:
        return None, "no-claude"
    if not SESSION_ID.match(str(data.get("sessionId", ""))):
        return None, "session-id"
    return pid, data


def resolve(terminal):
    pid, data = locate(terminal)
    if pid is None:
        return emit({"sct": "none", "why": data})
    session_id = str(data["sessionId"])
    emit({"sct": "resolved", "pid": pid, "sessionId": session_id, "cwd": data.get("cwd"),
          "exists": transcript(session_id) is not None, "window": compact_window(pid, data.get("cwd"))})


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
    told = first_tokens([process_env(pid).get(WINDOW_ENV)] + [e.get(WINDOW_ENV) for e in envs])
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
        with open(path) as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def process_env(pid):
    try:
        with open("/proc/%d/environ" % pid, "rb") as f:
            raw = f.read()
    except OSError:
        return {}
    return dict(v.decode("utf-8", "replace").split("=", 1) for v in raw.split(b"\0") if b"=" in v)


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
    emit({"sct": "last", "text": text})


def line_start(f, pos):
    """Offset just past the last newline before pos — the start of the line that holds byte pos."""
    p = pos
    while p > 0:
        n = min(CHUNK, p)
        f.seek(p - n)
        i = f.read(n).rfind(b"\n")
        if i >= 0:
            return p - n + i + 1
        p -= n
    return 0


def page(session_id, end, max_bytes):
    path = transcript(session_id)
    if path is None:
        return emit({"sct": "page", "from": 0, "to": 0, "size": 0})
    size = os.path.getsize(path)
    with open(path, "rb") as f:
        # Only whole lines: a line still being written belongs to the follower. The line that crosses the window's
        # start is taken whole, so a page always makes progress even past a line longer than the window.
        to = line_start(f, size if end < 0 else min(end, size))
        start = 0 if to <= max_bytes else line_start(f, to - max_bytes)
        emit({"sct": "page", "from": start, "to": to, "size": size})
        f.seek(start)
        offset = start
        for raw in f.read(to - start).split(b"\n")[:-1]:
            send(raw, offset)
            offset += len(raw) + 1


def follow(pid, session_id, offset):
    path, pos, rest, checked = None, offset, b"", 0.0
    while True:
        path = path or transcript(session_id)
        if path is not None:
            size = os.path.getsize(path)
            if size < pos:
                return emit({"sct": "switch", "why": "shrank"})
            if size > pos:
                with open(path, "rb") as f:
                    f.seek(pos)
                    data = rest + f.read(size - pos)
                base = pos - len(rest)
                lines = data.split(b"\n")
                rest = lines.pop()
                for raw in lines:
                    send(raw, base)
                    base += len(raw) + 1
                pos = size
        now = time.time()
        if now - checked >= CHECK_SEC:
            checked = now
            data = session_file(pid)
            if data is None:
                return emit({"sct": "gone"})
            if data.get("sessionId") != session_id.partition("/")[0]:
                return emit({"sct": "switch", "why": "session"})
        time.sleep(POLL_SEC)


def survey(days):
    """Kinds outside NOISE·SHOWN·BLOCKS in recently written transcripts (subagent transcripts too), and the versions."""
    since = time.time() - days * 86400
    files = glob.glob(os.path.join(HOME, ".claude/projects/*/*.jsonl")) + \
        glob.glob(os.path.join(HOME, ".claude/projects/*/*/subagents/*.jsonl"))
    unknown, versions, records, scanned = {}, set(), 0, 0
    for path in files:
        try:
            if os.path.getmtime(path) < since:
                continue
            scanned += 1
            with open(path, "rb") as f:
                for raw in f:
                    records += 1
                    for kind in kinds_unknown(raw, versions):
                        unknown[kind] = unknown.get(kind, 0) + 1
        except OSError:
            continue
    emit({"sct": "survey", "files": scanned, "records": records, "unknown": unknown, "versions": sorted(versions)})


def kinds_unknown(raw, versions):
    try:
        obj = json.loads(raw.decode("utf-8"))
    except ValueError:
        return ["bad-json"]
    if not isinstance(obj, dict):
        return ["bad-json"]
    if obj.get("version"):
        versions.add(str(obj["version"]))
    kind = obj.get("type")
    if kind in NOISE:
        return []
    if kind not in SHOWN:
        return ["type:%s" % kind]
    content = (obj.get("message") or {}).get("content") if isinstance(obj.get("message"), dict) else None
    if kind in BLOCKS and isinstance(content, list):
        return ["block:%s/%s" % (kind, b.get("type") if isinstance(b, dict) else "?") for b in content
                if not isinstance(b, dict) or b.get("type") not in BLOCKS[kind]]
    return []


def main(args):
    try:
        if args[0] == "resolve":
            resolve(args[1])
        elif args[0] == "page":
            page(args[1], int(args[2]), int(args[3]))
        elif args[0] == "follow":
            follow(int(args[1]), args[2], int(args[3]))
        elif args[0] == "subagents":
            subagents(args[1])
        elif args[0] == "last":
            last(args[1])
        elif args[0] == "survey":
            survey(float(args[1]))
        else:
            emit({"sct": "none", "why": "usage"})
    except BrokenPipeError:
        pass


if __name__ == "__main__":
    # Sent as `python3 -c '…exec(…)' <script> <mode> …` by the app, run as a file by the tests.
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
