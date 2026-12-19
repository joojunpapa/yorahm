"""Read the transcript, models and official quota for Antigravity CLI (agy) sessions (D236)."""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path


def emit(value):
    print(json.dumps(value, ensure_ascii=True, separators=(",", ":")))


UUID_RE = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
FD_DB_RE = re.compile(r"/conversations/(" + UUID_RE + r")\.db(?:-wal|-shm)?$")
FD_LOCK_RE = re.compile(r"/presence/(" + UUID_RE + r")\.lock$")
USER_REQUEST_RE = re.compile(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", re.S)
EFFORT_SUFFIX_RE = re.compile(r"-(none|low|medium|high|xhigh|max)$")
ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
RECENT_BYTES = 262144


def process_env(pid):
    data = Path("/proc/%d/environ" % pid).read_bytes()
    return dict(os.fsdecode(entry).split("=", 1) for entry in data.split(b"\0") if b"=" in entry)


def app_data_dir(pid=None):
    env = process_env(pid) if pid else os.environ
    home = Path(env.get("HOME") or Path.home())
    return (home / ".gemini" / "antigravity-cli").resolve()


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
    if program.get("name") == "agy" and isinstance(pid, int) and pid > 0:
        return program
    return {}


def locate(program, data_dir):
    """Map a live agy PID to its exact conversation UUID via its open DB or presence lock FDs."""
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
    if len(ids) != 1:
        return None
    cid = next(iter(ids))
    transcript = (data_dir / "brain" / cid / ".system_generated" / "logs" / "transcript.jsonl").resolve()
    if data_dir not in transcript.parents or not transcript.is_file():
        return None
    return transcript, cid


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


def parse_iso_epoch(value):
    if not isinstance(value, str) or not value.strip():
        return None
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return int(dt.timestamp())
    except ValueError:
        return None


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
    if typ == "GENERIC":
        content = entry.get("content")
        exit_code = entry.get("exit_code")
        error = isinstance(exit_code, int) and exit_code != 0
        if isinstance(content, str) and content.strip():
            out.append({"kind": "result", "id": key, "text": content.strip()[:1500], "error": error, "at": at})
        return out
    return out


def page(terminal, known, start, end):
    state = hc("get", terminal)
    program = program_of(state)
    if not program:
        return emit({"state": "empty"})
    found = locate(program, app_data_dir(program["pid"]))
    if found is None:
        return emit({"state": "empty"})
    path, identity = found
    recent = start < 0 or known != identity
    with path.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        if start > size:
            recent = True
        stop = min(end, size) if end >= 0 and known == identity else size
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
            return emit({"state": "ready", "id": identity, "from": start, "to": stop, "rows": []})
        rows = []
        while stream.tell() < min(stop, begin + limit):
            offset = stream.tell()
            raw = stream.readline()
            if not raw.endswith(b"\n"):
                stream.seek(offset)
                break
            try:
                expanded = records(json.loads(raw))
            except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
                continue
            for part, row in enumerate(expanded):
                row["offset"] = offset
                row["part"] = part
                rows.append(row)
        emit({"state": "ready", "id": identity, "from": begin, "to": stream.tell(),
              "reset": recent and end < 0, "rows": rows})


def agy_executable():
    local = Path.home() / ".local/bin/agy"
    return shutil.which("agy") or (str(local) if os.access(local, os.X_OK) else None)


def parse_models_text(output):
    models = []
    seen = set()
    for raw_line in output.splitlines():
        line = ANSI_RE.sub("", raw_line).split("\r")[-1].strip()
        if not line or line.startswith("Fetching ") or line.startswith("Error:"):
            continue
        parts = re.split(r"\t|\s{2,}", line, maxsplit=1)
        if len(parts) == 2 and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", parts[0]):
            if parts[0] not in seen:
                seen.add(parts[0])
                models.append({"id": parts[0], "label": parts[1].strip()})
    return models


def clean_env(env=None):
    """Strip SSH session markers so agy uses the host's local login instead of remote-SSH mode (D236)."""
    cleaned = dict(os.environ if env is None else env)
    for var in ("SSH_CLIENT", "SSH_CONNECTION", "SSH_TTY"):
        cleaned.pop(var, None)
    return cleaned


def catalog():
    binary = agy_executable()
    if not binary:
        return emit([])
    try:
        reply = subprocess.run([binary, "models"], env=clean_env(), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               universal_newlines=True, timeout=15)
        if reply.returncode != 0:
            return emit([])
        emit(parse_models_text(reply.stdout))
    except (OSError, subprocess.SubprocessError):
        emit([])


def digest(parts):
    return hashlib.sha256(json.dumps(parts, sort_keys=True).encode()).hexdigest()


def account_profile(env):
    keys = ("HOME", "XDG_CONFIG_HOME", "GOOGLE_APPLICATION_CREDENTIALS", "GEMINI_API_KEY")
    relevant = {key: env[key] for key in keys if key in env}
    relevant["HOME"] = str(Path(env.get("HOME") or Path.home()).resolve())
    return digest(relevant)


def parse_usage_json(raw):
    data = None
    for line in reversed((raw or "").splitlines()):
        text = ANSI_RE.sub("", line).split("\r")[-1].strip()
        if text.startswith("{") and text.endswith("}"):
            try:
                data = json.loads(text)
                break
            except ValueError:
                continue
    if data is None:
        start = (raw or "").find("{")
        if start < 0:
            raise ValueError("no json object in usage output")
        data = json.loads(raw[start:])
    if data.get("status") != "SUCCESS":
        return {"status": "retry"}
    command = data.get("command") or {}
    payload = command.get("data") or {}
    groups = []
    for group in payload.get("groups") or []:
        if not isinstance(group, dict) or not isinstance(group.get("name"), str):
            continue
        buckets = []
        for bucket in group.get("buckets") or []:
            if not isinstance(bucket, dict):
                continue
            rem = bucket.get("remaining_fraction")
            window = bucket.get("window")
            if not isinstance(rem, (int, float)) or not isinstance(window, str):
                continue
            used = round(max(0.0, min(1.0, 1.0 - float(rem))) * 100.0, 2)
            item = {
                "id": bucket.get("id") if isinstance(bucket.get("id"), str) else window,
                "name": bucket.get("name") if isinstance(bucket.get("name"), str) else window,
                "window": window,
                "used_percent": used,
            }
            reset_sec = parse_iso_epoch(bucket.get("reset_time"))
            if reset_sec is not None:
                item["resets_at"] = reset_sec
            buckets.append(item)
        if buckets:
            groups.append({"name": group["name"], "buckets": buckets})
    if not groups:
        return {"status": "unsupported"}
    return {"status": "ready", "groups": groups}


def account_quota(executable, env):
    if not executable:
        return {"status": "missing"}
    try:
        reply = subprocess.run([executable, "usage", "--json"], env=clean_env(env), cwd=Path.home(),
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               universal_newlines=True, timeout=15)
        combined = ((reply.stdout or "") + "\n" + (reply.stderr or "")).lower()
        if reply.returncode != 0:
            if any(phrase in combined for phrase in ("sign in", "not logged in", "unauthorized", "401")):
                return {"status": "unauthenticated"}
            if "unknown command" in combined or "unknown flag" in combined:
                return {"status": "unsupported"}
            return {"status": "retry"}
        return parse_usage_json(reply.stdout)
    except (OSError, ValueError, TypeError, subprocess.SubprocessError):
        return {"status": "retry"}


def account_usage(terminals):
    default_env = dict(os.environ)
    default_profile = account_profile(default_env)
    profiles = {default_profile: (agy_executable(), default_env)}
    mappings = {}
    for terminal in terminals:
        try:
            state = hc("get", terminal)
            program = program_of(state)
            if not program:
                continue
            pid = program["pid"]
            env = process_env(pid)
            profile = account_profile(env)
            mappings[terminal] = profile
            if profile not in profiles or profiles[profile][0] is None:
                profiles[profile] = (os.readlink("/proc/%d/exe" % pid), env)
        except (OSError, ValueError, subprocess.SubprocessError):
            continue
    with ThreadPoolExecutor(max_workers=4) as pool:
        jobs = {key: pool.submit(account_quota, *params) for key, params in profiles.items()}
        replies = {key: job.result() for key, job in jobs.items()}
    emit({"defaultProfile": default_profile, "profiles": replies, "terminals": mappings})


def main(args):
    try:
        if args[0] == "models":
            catalog()
        elif args[0] == "account_usage":
            account_usage(args[1:])
        else:
            page(args[1], args[2], int(args[3]), int(args[4]))
    except (OSError, IndexError, ValueError, subprocess.SubprocessError):
        emit({"state": "unavailable"})


if __name__ == "__main__":
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
