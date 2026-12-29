# The models that Codex would list, and what is left of an account's limits: its own app-server says that, for the account of each session. The
# phone asks for it every few minutes, and for a page of a talk (codex.py) every second or two.
import json
import os
import selectors
import shutil
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path


def catalog():
    try:
        models = json.loads((home_of() / "models_cache.json").read_text())["models"]
        say([{"id": m["slug"], "efforts": [x["effort"] for x in m.get("supported_reasoning_levels", [])]}
             for m in models if m.get("visibility") == "list" and isinstance(m.get("slug"), str)])
    except (OSError, ValueError, KeyError, TypeError):
        say([])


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


def account_quota(executable, env):
    if not executable:
        return {"status": "unsupported"}
    proc = None
    try:
        # Without a buffer: what a Codex that has ended did not take would be left in it, and to close it would mean to send that again.
        proc = subprocess.Popen([executable, "app-server", "--listen", "stdio://"], env=env, bufsize=0,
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
            state = state_of(terminal)
            program = program_of(state, "codex")
            if not program:
                continue
            pid = program["pid"]
            home = home_of(pid)
            try:
                env, executable = process_env(pid), os.readlink("/proc/%d/exe" % pid)
            except PermissionError:  # it hides them (codex_home.py)
                env, executable = dict(os.environ, CODEX_HOME=str(home)), codex_executable()
            rollouts[terminal] = (state, program, home)
            if uses_default_account(program.get("argv") or []):
                profile = account_profile(env)
                mappings[terminal] = profile
                if profile not in profiles or profiles[profile][0] is None:
                    profiles[profile] = (executable, env)
        except (OSError, ValueError, subprocess.SubprocessError, NoAnswer):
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
    say({"defaultProfile": default_profile, "profiles": replies, "terminals": mappings, "recent": recent})


COMMANDS.update({
    "account_usage": lambda args: account_usage(args[1:]),
    "models": lambda args: catalog(),
})
