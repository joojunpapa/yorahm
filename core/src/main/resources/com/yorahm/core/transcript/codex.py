"""Read the rollout held open by the Codex process in an hc terminal."""
import hashlib
import json
import selectors
import shutil
from concurrent.futures import ThreadPoolExecutor
import os
import re
import sqlite3
import subprocess
import sys
import time
from pathlib import Path


def emit(value):
    print(json.dumps(value, ensure_ascii=True, separators=(",", ":")))


def process_env(pid):
    data = Path("/proc/%d/environ" % pid).read_bytes()
    return dict(os.fsdecode(entry).split("=", 1) for entry in data.split(b"\0") if b"=" in entry)


def home_of(pid=None):
    env = process_env(pid) if pid else os.environ
    path = Path(env.get("CODEX_HOME") or "")
    return path if path.is_absolute() else Path.home() / ".codex"


def catalog():
    try:
        models = json.loads((home_of() / "models_cache.json").read_text())["models"]
        emit([{"id": m["slug"], "efforts": [x["effort"] for x in m.get("supported_reasoning_levels", [])]}
              for m in models if m.get("visibility") == "list" and isinstance(m.get("slug"), str)])
    except (OSError, ValueError, KeyError, TypeError):
        emit([])


THREAD_ID = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
LINK_LABEL = "sct.codex-thread"
STATUS_FOOTER = "tabs ·"


def hc(*args):
    reply = subprocess.run([str(Path.home() / ".local/bin/hc"), *args, "--json"],
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=5)
    if reply.returncode:
        return {}
    result = json.loads(reply.stdout)
    return result if isinstance(result, dict) else {}


def program_of(state):
    program = state.get("foreground") or {}
    pid = program.get("pid")
    if program.get("name") == "codex" and isinstance(pid, int) and pid > 0:
        return program
    return {}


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
    for fd in Path("/proc/%d/fd" % pid).iterdir():
        try:
            found = read_meta(Path(os.readlink(str(fd))), root)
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


def status_lines(terminal):
    text = hc("read", terminal).get("text") or ""
    return [line.strip() for line in text.splitlines() if line.strip()]


def status_open(lines):
    return bool(lines and STATUS_FOOTER in lines[-1] and "esc close" in lines[-1] and
                any(line.startswith(">_ Session status") for line in lines[-18:]))


def link(terminal):
    state = hc("get", terminal)
    program = program_of(state)
    status = state.get("status") or {}
    if not program or status.get("state") not in ("idle", "done"):
        return emit({"ok": False, "why": "codex-link-busy"})
    pid = program["pid"]
    stamp = process_stamp(pid)
    lines = status_lines(terminal)
    if not status_open(lines):
        prompt = next((line for line in reversed(lines) if line.startswith("›")), "")
        if prompt not in ("›", "› Ask Codex to do anything"):
            return emit({"ok": False, "why": "codex-link-busy"})
        hc("keys", terminal, *list("/status"), "enter")
    linked = False
    try:
        for _ in range(4):
            for _ in range(8):
                lines = status_lines(terminal)
                if status_open(lines):
                    break
                time.sleep(0.12)
            if not status_open(lines):
                break
            ids = [re.fullmatch(r"Session:\s+(" + THREAD_ID + ")", line) for line in lines[-18:]]
            matches = [match[1] for match in ids if match]
            if len(matches) == 1:
                identity = matches[0]
                fresh = program_of(hc("get", terminal))
                if fresh.get("pid") != pid or process_stamp(pid) != stamp:
                    break
                found = exact_rollout(home_of(pid), identity)
                if not found or found[1] != identity:
                    break
                hc("label", terminal, "%s=%s:%s" % (LINK_LABEL, stamp, identity))
                saved = (hc("get", terminal).get("labels") or {}).get(LINK_LABEL)
                linked = saved == stamp + ":" + identity
                break
            hc("keys", terminal, "right")
            time.sleep(0.15)
    finally:
        if program_of(hc("get", terminal)).get("pid") == pid and status_open(status_lines(terminal)):
            hc("keys", terminal, "esc")
    return emit({"ok": True} if linked else {"ok": False, "why": "codex-link-failed"})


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


RECENT_BYTES = 262144


def limit_windows(payload):
    limits = payload.get("rate_limits") or {}
    return [{k: row[k] for k in ("used_percent", "window_minutes", "resets_at")
             if isinstance(row.get(k), (int, float))}
            for row in (limits.get("primary"), limits.get("secondary")) if isinstance(row, dict)]


def recent_limits(path):
    with path.open("rb") as stream:
        start = max(0, stream.seek(0, os.SEEK_END) - RECENT_BYTES)
        stream.seek(max(0, start - 1))
        raw = stream.read(RECENT_BYTES + 1)
    # The first or last row can straddle the read boundary or still be getting written.
    for line in reversed(raw.split(b"\n")[bool(start):-1]):
        try:
            entry = json.loads(line)
            payload = entry.get("payload") or {}
            if entry.get("type") == "event_msg" and payload.get("type") == "token_count":
                windows = limit_windows(payload)
                if windows:
                    return {"at": entry.get("timestamp"), "limits": windows}
        except (ValueError, TypeError, AttributeError, RecursionError):
            continue
    return None


def digest(parts):
    return hashlib.sha256(json.dumps(parts, sort_keys=True).encode()).hexdigest()


def account_profile(env):
    keys = ("HOME", "XDG_CONFIG_HOME", "OPENAI_API_KEY", "OPENAI_BASE_URL", "CODEX_API_KEY",
            "CODEX_ACCESS_TOKEN", "CODEX_AUTH_TOKEN", "CODEX_PROFILE", "CODEX_CONFIG_FILE",
            "CHATGPT_BASE_URL")
    relevant = {key: env[key] for key in keys if key in env}
    relevant["CODEX_HOME"] = str(Path(env.get("CODEX_HOME") or (Path.home() / ".codex")).resolve())
    return digest(relevant)


def uses_default_account(argv):
    for index, word in enumerate(argv):
        if word in ("-c", "--config"):
            if not (index + 1 < len(argv) and argv[index + 1].startswith("model_reasoning_effort=")):
                return False
        elif (word in ("-p", "--profile", "--oss", "--local-provider", "--remote") or
              word.startswith(("-c=", "--config=", "--profile=", "--local-provider=", "--remote=")) or
              (word.startswith(("-c", "-p")) and not word.startswith("--") and len(word) > 2)):
            return False
    return True


def rpc_reply(proc, output, pending, request_id, deadline):
    while time.monotonic() < deadline:
        while b"\n" in pending:
            line, _, pending = pending.partition(b"\n")
            message = json.loads(line)
            if message.get("id") == request_id:
                return message, pending
        if not output.select(max(0, deadline - time.monotonic())):
            break
        chunk = os.read(proc.stdout.fileno(), 65536)
        if not chunk:
            break
        pending += chunk
        if len(pending) > 1048576:
            break
    raise TimeoutError()


def rpc_send(proc, message):
    proc.stdin.write(json.dumps(message).encode() + b"\n")
    proc.stdin.flush()


def account_quota(executable, env):
    if not executable:
        return {"status": "unsupported"}
    proc = None
    try:
        proc = subprocess.Popen([executable, "app-server", "--listen", "stdio://"], env=env,
                                cwd=Path.home(), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + 8
        with selectors.DefaultSelector() as output:
            output.register(proc.stdout, selectors.EVENT_READ)
            rpc_send(proc, {"id": 1, "method": "initialize",
                            "params": {"clientInfo": {"name": "yorahm", "version": "0.1"}}})
            init, pending = rpc_reply(proc, output, b"", 1, deadline)
            if "error" in init:
                return {"status": "unsupported"}
            rpc_send(proc, {"method": "initialized"})
            rpc_send(proc, {"id": 2, "method": "account/rateLimits/read",
                            "params": {"excludeResetCreditDetails": True}})
            response, pending = rpc_reply(proc, output, pending, 2, deadline)
            if response.get("error", {}).get("code") == -32602:
                rpc_send(proc, {"id": 3, "method": "account/rateLimits/read"})
                response, _ = rpc_reply(proc, output, pending, 3, deadline)
        error = response.get("error")
        if error:
            if error.get("code") in (-32600, -32601):
                return {"status": "unsupported"}
            message = (error.get("message") or "").lower()
            if "401" in message or "unauthorized" in message:
                return {"status": "unsupported"}
            return {"status": "retry"}
        result = response.get("result") or {}
        by_id = result.get("rateLimitsByLimitId") or {}
        limits = by_id.get("codex") or result.get("rateLimits") or {}
        if limits.get("limitId") not in (None, "codex"):
            return {"status": "unsupported"}
        windows = []
        for window in (limits.get("primary"), limits.get("secondary")):
            if not isinstance(window, dict):
                continue
            used, minutes, reset = (window.get(k) for k in ("usedPercent", "windowDurationMins", "resetsAt"))
            if isinstance(used, (float, int)) and isinstance(minutes, int) and isinstance(reset, int):
                windows.append({"used_percent": used, "window_minutes": minutes, "resets_at": reset})
        account = result.get("accountId")
        return {"status": "ready", "account": digest(account) if isinstance(account, str) and account else None,
                "limits": windows}
    except (OSError, ValueError, TypeError, AttributeError):
        return {"status": "retry"}
    finally:
        if proc:
            with proc:
                if proc.poll() is None:
                    proc.kill()


def codex_executable():
    local = Path.home() / ".local/bin/codex"
    return shutil.which("codex") or (str(local) if os.access(local, os.X_OK) else None)


def account_usage(terminals):
    default_env = dict(os.environ)
    default_profile = account_profile(default_env)
    profiles = {default_profile: (codex_executable(), default_env)}
    mappings, rollouts = {}, {}
    for terminal in terminals:
        try:
            state = hc("get", terminal)
            program = program_of(state)
            if not program:
                continue
            pid = program["pid"]
            env = process_env(pid)
            home = home_of(pid)
            rollouts[terminal] = (state, program, home)
            if uses_default_account(program.get("argv") or []):
                profile = account_profile(env)
                mappings[terminal] = profile
                if profile not in profiles or profiles[profile][0] is None:
                    profiles[profile] = (os.readlink("/proc/%d/exe" % pid), env)
        except (OSError, ValueError, subprocess.SubprocessError):
            continue
    with ThreadPoolExecutor(max_workers=4) as pool:
        jobs = {key: pool.submit(account_quota, *params) for key, params in profiles.items()}
        replies = {key: job.result() for key, job in jobs.items()}
    recent = {}
    for terminal, (state, program, home) in rollouts.items():
        if replies.get(mappings.get(terminal), {}).get("status") == "ready":
            continue
        try:
            found, _ = locate(state, program, home)
            report = recent_limits(found[0]) if found else None
            if report:
                recent[terminal] = report
        except (OSError, ValueError, subprocess.SubprocessError):
            continue
    emit({"defaultProfile": default_profile, "profiles": replies, "terminals": mappings, "recent": recent})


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
        if kind == "task_complete" and isinstance(payload.get("duration_ms"), int):
            return {"kind": "took", "ms": payload["duration_ms"], "at": entry.get("timestamp")}
        if kind == "turn_aborted":
            return {"kind": "interrupted"}
        if kind == "item_completed" and paginated:
            item = payload.get("item") or {}
            typ = item.get("type")
            if typ == "UserMessage":
                return user_message(item.get("id"), item.get("content"))
            if typ == "AgentMessage":
                return {"kind": "assistant", "id": item.get("id"), "text": text(item.get("content"))}
            if typ == "Reasoning":
                return {"kind": "thinking", "text": text(item.get("summary"))}
            if typ == "CommandExecution":
                return {"kind": "tool", "id": item.get("id"), "name": "Bash", "text": text(item.get("command"), 1500),
                        "result": text(item.get("aggregated_output"), 1500), "error": item.get("exit_code") not in (0, None)}
            if typ in ("McpToolCall", "WebSearch", "FileChange", "ImageGeneration", "CollabAgentToolCall"):
                return {"kind": "tool", "id": item.get("id"), "name": item.get("tool") or typ,
                        "text": text(item.get("query") or item.get("server"), 1500)}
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
                "text": text(payload.get("arguments") or payload.get("input"), 1500)}
    if kind in ("function_call_output", "custom_tool_call_output"):
        return {"kind": "result", "id": payload.get("call_id"), "text": text(payload.get("output"), 1500)}
    return None


def page(terminal, known, start, end):
    state = hc("get", terminal)
    program = program_of(state)
    if not program:
        return emit({"state": "empty"})
    found, linked = locate(state, program, home_of(program["pid"]))
    if found is None:
        return emit({"state": "empty" if "--no-daemon" in program.get("argv", []) else "unlinked"})
    path, identity, meta = found
    recent = start < 0 or known != identity
    with path.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        if start > size:
            recent = True
        stop = min(end, size) if end >= 0 and known == identity else size
        # Even a busy or exceptionally large turn has bounded SSH output. A later read resumes at the next line.
        limit = RECENT_BYTES
        if recent:
            start = max(0, stop - limit)
        stream.seek(start)
        if recent and start:
            stream.seek(start - 1)
            if stream.read(1) != b"\n":
                stream.readline()
        begin = stream.tell()
        if end >= 0 and recent and start > 0 and begin >= stop:
            return emit({"state": "ready", "linked": linked, "id": identity, "from": start, "to": stop, "rows": []})
        rows = []
        while stream.tell() < min(stop, begin + limit):
            offset = stream.tell()
            raw = stream.readline()
            if not raw.endswith(b"\n"):
                stream.seek(offset)
                break
            try:
                row = record(json.loads(raw), meta.get("history_mode") == "paginated")
                if row:
                    row["offset"] = offset
                    rows.append(row)
            except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
                continue
        emit({"state": "ready", "linked": linked, "id": identity, "from": begin, "to": stream.tell(),
              "reset": recent and end < 0, "rows": rows})


def main(args):
    try:
        if args[0] == "models":
            catalog()
        elif args[0] == "link":
            link(args[1])
        elif args[0] == "account_usage":
            account_usage(args[1:])
        else:
            page(args[1], args[2], int(args[3]), int(args[4]))
    except (OSError, IndexError, ValueError, subprocess.SubprocessError):
        if args[0] == "link":
            emit({"ok": False, "why": "codex-link-failed"})
        else:
            emit({"state": "unavailable"})


if __name__ == "__main__":
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
