# The models of Antigravity and the official quota of an account, as its own program says them (D236). The phone asks for that every few
# minutes, and for a page of a talk (agy.py) every second or two.
import json
import os
import re
import shutil
import subprocess
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")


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
        return say([])
    try:
        reply = subprocess.run([binary, "models"], env=clean_env(), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               universal_newlines=True, timeout=15)
        if reply.returncode != 0:
            return say([])
        say(parse_models_text(reply.stdout))
    except (OSError, subprocess.SubprocessError):
        say([])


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
            program = program_of(state_of(terminal), "agy")
            if not program:
                continue
            pid = program["pid"]
            env = process_env(pid)
            profile = account_profile(env)
            mappings[terminal] = profile
            if profile not in profiles or profiles[profile][0] is None:
                profiles[profile] = (os.readlink("/proc/%d/exe" % pid), env)
        except (OSError, ValueError, subprocess.SubprocessError, NoAnswer):
            continue
    with ThreadPoolExecutor(max_workers=4) as pool:
        jobs = {key: pool.submit(account_quota, *params) for key, params in profiles.items()}
        replies = {key: job.result() for key, job in jobs.items()}
    say({"defaultProfile": default_profile, "profiles": replies, "terminals": mappings})


COMMANDS.update({
    "account_usage": lambda args: account_usage(args[1:]),
    "models": lambda args: catalog(),
})
