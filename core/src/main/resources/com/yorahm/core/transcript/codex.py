"""Read the rollout held open by the Codex process in a terminal. What is asked only now and then goes in front of this file, with what
needs it: codex_quota.py, the models and what is left of an account's limits; codex_link.py, a talk of the shared server."""
import json
import os
import re
import shlex
import sqlite3
import sys
from pathlib import Path

THREAD_ID = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
LINK_LABEL = "sct.codex-thread"


def process_stamp(pid):
    start = Path("/proc/%d/stat" % pid).read_text().rsplit(")", 1)[1].split()[19]
    return "%d-%s" % (pid, start)


def read_meta(path, root):
    path = path.resolve()
    if root not in path.parents or not re.fullmatch(r"rollout-.*\.jsonl", path.name):
        return None
    with path.open("rb") as stream:
        header = json.loads(stream.readline(1048576))
    meta = header.get("payload") or {}
    identity = meta.get("id")
    if (header.get("type") == "session_meta" and isinstance(identity, str) and
            re.fullmatch(THREAD_ID, identity) and path.name.endswith(identity + ".jsonl") and
            isinstance(meta.get("source"), str) and meta.get("thread_source") in (None, "user")):
        return path, identity, meta
    return None


def exact_rollout(home, identity):
    root = (home / "sessions").resolve()
    db = home / "state_5.sqlite"
    if db.is_file():
        try:
            with sqlite3.connect(db.as_uri() + "?mode=ro", uri=True, timeout=0.3) as index:
                hit = index.execute("select rollout_path from threads where id = ?", (identity,)).fetchone()
            if hit:
                candidate = read_meta(Path(hit[0]), root)
                if candidate and candidate[1] == identity:
                    return candidate
        except (OSError, sqlite3.Error, ValueError, TypeError):
            pass
    found = list(root.glob("*/*/*/rollout-*-" + identity + ".jsonl"))
    return read_meta(found[0], root) if len(found) == 1 else None


def locate(state, program, home):
    pid = program["pid"]
    root = (home / "sessions").resolve()
    candidates = {}
    try:
        opened = [os.readlink(str(fd)) for fd in Path("/proc/%d/fd" % pid).iterdir()]
    except PermissionError:  # it hides them (codex_home.py)
        opened = []
        for identity in written(pid, home):
            records = list(root.glob("*/*/*/rollout-*-" + identity + ".jsonl"))
            if not records:
                return None, False  # one that has begun nothing yet can be the one in front
            opened += records
    for path in opened:
        try:
            found = read_meta(Path(path), root)
            if found:
                candidates[found[0]] = found
        except (OSError, ValueError, KeyError, TypeError):
            continue
    if len(candidates) == 1:
        return next(iter(candidates.values())), False
    label = (state.get("labels") or {}).get(LINK_LABEL, "")
    match = re.fullmatch(r"(\d+-\d+):(" + THREAD_ID + ")", label)
    if match and match[1] == process_stamp(pid):
        return exact_rollout(home, match[2]), True
    return None, False


def text(value, maximum=20000):
    if isinstance(value, str):
        return value[:maximum]
    if isinstance(value, list):
        parts = [x if isinstance(x, str) else x.get("text") if isinstance(x, dict) else None for x in value]
        return "\n".join(part for part in parts if isinstance(part, str))[:maximum]
    return ""


# D233: Codex wraps each pasted picture in its own parts — 「<image name=[Image #1] path="/tmp/codex-clipboard-….jpg">」,
# the image, 「</image>」 (measured 2026-12-18, 0.178). The path is the copy it keeps; the words follow in a last part.
IMAGE_OPEN = re.compile(r'^<image name=[^>]*?path="([^"]+)">$')


def command_line(command):
    """A command as somebody would type it. Codex hands each one to a shell, as a list of words: the phone shows two lines of a tool's text,
    and the first two were only the shell's."""
    if not isinstance(command, list) or not all(isinstance(word, str) for word in command):
        return command
    if len(command) == 3 and command[1] in ("-lc", "-c"):
        return command[2]
    return " ".join(map(shlex.quote, command))


def called(arguments):
    """What a tool was called with: of a command alone the command, of anything else what stands in the record."""
    try:
        given = json.loads(arguments)
    except (TypeError, ValueError, RecursionError):
        return arguments
    return command_line(given.get("cmd") or given.get("command")) or arguments if isinstance(given, dict) else arguments


def user_message(ident, content):
    pictures, rest = [], []
    for part in content if isinstance(content, list) else [content]:
        if isinstance(part, dict) and "image" in str(part.get("type", "")).lower() and isinstance(part.get("path"), str):
            pictures.append(part["path"])  # the thread form names a pasted picture by its path
            continue
        words = part.get("text") if isinstance(part, dict) else part
        if not isinstance(words, str):
            continue
        opened = IMAGE_OPEN.match(words.strip())
        if opened:
            pictures.append(opened.group(1))
        elif words.strip() != "</image>":
            rest.append(words)
    row = {"kind": "user", "id": ident, "text": "\n".join(rest)[:20000]}
    if pictures:
        row["pictures"] = pictures[:20]
    return row


def limit_windows(payload):
    limits = payload.get("rate_limits") or {}
    return [{k: row[k] for k in ("used_percent", "window_minutes", "resets_at")
             if isinstance(row.get(k), (int, float))}
            for row in (limits.get("primary"), limits.get("secondary")) if isinstance(row, dict)]


def trouble(error):
    """What has ended a turn without an answer: no more of the account's limit, a request turned down, no network. In the words of the terminal;
    where that has a refusal as the service sent it, in JSON, in what that says."""
    words = error.get("message") if isinstance(error, dict) else None
    try:
        words = text(json.loads(words)["error"]["message"]) or words
    except (TypeError, ValueError, KeyError, RecursionError):
        pass
    return {"text": text(words, 2000)} if text(words) else {}


def record(entry, paginated):
    payload = entry["payload"]
    kind = payload.get("type")
    if entry["type"] == "turn_context":
        return {"kind": "settings", "model": payload.get("model"), "effort": payload.get("effort")}
    if entry["type"] == "compacted":
        return {"kind": "compacted"}
    if entry["type"] == "event_msg":
        if kind == "thread_settings_applied":
            settings = payload.get("thread_settings") or {}
            mode = (settings.get("collaboration_mode") or {}).get("settings") or {}
            return {"kind": "settings", "model": settings.get("model") or mode.get("model"),
                    "effort": mode.get("reasoning_effort")}
        if kind == "token_count":
            info = payload.get("info") or {}
            tokens = (info.get("last_token_usage") or {}).get("total_tokens")
            return {"kind": "usage", "tokens": tokens, "window": info.get("model_context_window"),
                    "at": entry.get("timestamp"), "limits": limit_windows(payload)}
        if kind == "task_complete":
            took = {"ms": payload["duration_ms"], "at": entry.get("timestamp")} if isinstance(payload.get("duration_ms"), int) else {}
            failed = trouble(payload.get("error"))
            return {"kind": "took", **took, **failed} if took or failed else None
        if kind == "turn_aborted":
            return {"kind": "interrupted", **trouble(payload.get("error"))}
        if kind == "error":  # in a line of its own, in records from before the end of a turn had it
            return {"kind": "failed", **trouble(payload)}
        if kind == "item_completed" and paginated:
            item = payload.get("item") or {}
            typ = item.get("type")
            if typ == "UserMessage":
                return user_message(item.get("id"), item.get("content"))
            if typ == "AgentMessage":
                return {"kind": "assistant", "id": item.get("id"), "text": text(item.get("content"))}
            if typ == "Reasoning":
                return {"kind": "thinking", "text": text(item.get("summary_text") or item.get("summary"))}
            if typ == "CommandExecution":
                # One that the person said no to never ran: it has no exit code.
                return {"kind": "tool", "id": item.get("id"), "name": "Bash", "text": text(command_line(item.get("command")), 1500),
                        "result": text(item.get("aggregated_output"), 1500), "error": item.get("exit_code") not in (0, None) or item.get("status") == "declined"}
            if typ in ("McpToolCall", "WebSearch", "FileChange", "ImageGeneration", "CollabAgentToolCall"):
                files = item.get("changes")
                return {"kind": "tool", "id": item.get("id"), "name": item.get("tool") or typ,
                        "text": text(item.get("query") or item.get("server") or (list(files) if isinstance(files, dict) else None), 1500)}
        return None
    if entry["type"] != "response_item" or paginated:
        return None
    if kind == "message" and payload.get("role") == "user":
        return user_message(payload.get("id"), payload.get("content"))
    if kind == "message" and payload.get("role") == "assistant":
        return {"kind": payload["role"], "id": payload.get("id"), "text": text(payload.get("content"))}
    if kind == "reasoning":
        return {"kind": "thinking", "text": text(payload.get("summary"))}
    if kind in ("function_call", "custom_tool_call"):
        return {"kind": "tool", "id": payload.get("call_id"), "name": payload.get("name"),
                "text": text(called(payload.get("arguments")) or payload.get("input"), 1500)}
    if kind in ("function_call_output", "custom_tool_call_output"):
        return {"kind": "result", "id": payload.get("call_id"), "text": text(payload.get("output"), 1500)}
    return None


def page(terminal, known, start, end):
    there = agent_at(terminal, "codex")
    if there is None:
        return
    state, program = there
    found, linked = locate(state, program, home_of(program["pid"]))
    if found is None:
        return say({"state": "empty" if "--no-daemon" in program.get("argv", []) else "unlinked"})
    path, identity, meta = found
    paginated = meta.get("history_mode") == "paginated"
    say_page(path, identity, known, start, end, lambda entry: filter(None, [record(entry, paginated)]), linked=linked)


if __name__ == "__main__":
    if "COMMANDS" not in globals():
        # Alone, by its path, also where the file is stdin: what the app sends in front of it lies beside it. A pipe has no such place.
        here = os.path.dirname(os.path.realpath("/proc/self/fd/0" if sys.argv[0] == "-" else sys.argv[0]))
        for part in ("../hc/common.py", "../system/system.py", "../system/hc.py", "../hc/programs.py", "../system/hc_records.py", "../hc/codex_home.py",
                     "pages.py", "codex_quota.py"):
            with open(os.path.join(here, part), encoding="utf-8") as f:
                exec(f.read())
    COMMANDS.update({"page": lambda args: page(args[1], args[2], int(args[3]), int(args[4]))})
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
