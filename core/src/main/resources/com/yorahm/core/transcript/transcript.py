"""What Claude Code has written of a conversation, as the phone gets it. Runs on the machine that hosts the session; the app
sends it over SSH on every call, so nothing is installed there (D96·D97). Python 3.6+ standard library only.

  page <sessionId> <end> <bytes>   {"sct":"page","from":F,"to":T,"size":S}, then the records that start in [F, T)
  follow <pid> <sessionId> <from>  records as Claude Code writes them; {"sct":"switch"} or {"sct":"gone"}, then exit
  subagents <sessionId>            {"sct":"subagents","list":[{agentId, description, agentType, finished}]} (D22)
  survey <days>                    {"sct":"survey",...}: record and block kinds nobody knows, in transcripts touched
                                   within <days> days — the daily format watch (D62 ②, the developer's daily check, outside this repo)

One JSON object per output line. A record goes out as its own JSON object plus "sctOffset" (where its line starts),
after dropping record types the app never draws and cutting long tool input and output — the phone reads over a phone
network, and one transcript line can be 0.7 MB (measured 2026-12-01).

It goes behind claude_home.py. The survey takes nothing from there: it also runs with this file alone, out of a pipe. The
conversations that a phone keeps go by the statements of this file and are thrown away when one of them changes: only what
decides what the phone gets of a record stands here. Which conversation it is claude.py says.
"""
import glob
import json
import os
import sys
import time

# Record types the app never draws — every top-level type in the 218 transcripts on three machines (Claude Code
# 2.1.287–2.1.333, 2026-12-01) is either here or read by the app. Anything else still reaches the phone, which counts
# what it cannot read (D62) — a new type costs bandwidth, never silence. Added since: api-request-route (2.1.337,
# 2026-12-05 — which provider and credential a request went through; no words); call-started (2026-12-19, D250 — a
# tool call beginning: its name and input, which the assistant's tool_use block already carries); declined-call (2.1.357, 2026-12-24 —
# a call the person said no to, with the words that its tool_result has too); agent-color (2.1.357, 2026-12-24 — what /color was given).
NOISE = {
    "api-request", "api-request-blob", "api-request-shape", "data-flow-records", "data-flow-incomplete", "atis-latch",
    "isolation-latch", "mode", "permission-mode", "last-prompt", "file-history-snapshot", "file-history-delta",
    "tools-used", "derived-from", "queue-operation", "cost-state", "agent-setting", "continued-in",
    "fork-context-ref", "api-request-route", "call-started", "declined-call", "agent-color",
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
    """In UTF-8, whatever letters the login is set to. A record can hold half of one, where a long text was cut: it comes as 「?」, and what
    stands behind that record comes too."""
    sys.stdout.buffer.write(json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8", "replace") + b"\n")
    sys.stdout.buffer.flush()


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


def subagents(session_id):
    out = []
    for meta in sorted(glob.glob("%s/*/%s/subagents/agent-*.meta.json" % (PROJECTS, session_id)), key=os.path.getmtime):
        agent = os.path.basename(meta)[len("agent-"):-len(".meta.json")]
        try:
            with open(meta, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError):
            data = {}
        out.append({"agentId": agent, "description": data.get("description"), "agentType": data.get("agentType"),
                    "finished": bool(data.get("finished"))})
    emit({"sct": "subagents", "list": out})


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
    path, pos, rest, checked, began = None, offset, b"", 0.0, None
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
            shown = shown_by(pid)
            if shown[0] is None:
                return emit({"sct": "gone"})
            # Another one may stand there, or this one goes on in another record. Where it could be either of two, whoever asks the terminal can
            # tell (claude.py): so once more, whenever these are two others.
            there = {each.get("sessionId") for each in shown}
            began = began or there
            if session_id.partition("/")[0] not in there or len(there) > 1 and there != began:
                return emit({"sct": "switch", "why": "session"})
        time.sleep(POLL_SEC)


def survey(days):
    """Kinds outside NOISE·SHOWN·BLOCKS in recently written transcripts (subagent transcripts too), and the versions."""
    since = time.time() - days * 86400
    files = [path for each in ("*/*.jsonl", "*/*/subagents/*.jsonl") for path in glob.glob(os.path.expanduser("~/.claude/projects/" + each))]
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


COMMANDS = {
    "page": lambda args: page(args[1], int(args[2]), int(args[3])),
    "follow": lambda args: follow(int(args[1]), args[2], int(args[3])),
    "subagents": lambda args: subagents(args[1]),
    "survey": lambda args: survey(float(args[1])),
}


def main(args):
    try:
        COMMANDS[args[0]](args)
    except BrokenPipeError:
        pass


if __name__ == "__main__":
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
