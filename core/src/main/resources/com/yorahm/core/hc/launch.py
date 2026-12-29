# Starting a session, and how far its agent has come.
#
#   new <b64 project> <b64 folder|-> <b64 command> [<b64 bases json>|- [<launch ticket>]]
#                                             a live session of that name is reused; else a shell
#                                             (--keep --no-parent) in <folder>, or <base>/<project> for the base folders
#                                             (default ~/project, /opt/stacks), then the command typed into it — through
#                                             the shell, so ~/.bashrc sets the token
#   codex_startup <terminal> <launch ticket>  the current Codex startup phase from the terminal and installer output
#   codex_restart <terminal> <previous ticket> <new ticket> <b64 command>
#                                             repeat the launch in the same shell after a verified update
#   agy_startup · agy_restart                 the same for Antigravity (D236)
import json
import os
import re
import shutil
import subprocess

AGY_START_COMMAND = re.compile(r"agy(?:[ \t]+[^\r\n\x00]+)?")


def agy_start_line(command, ticket):
    return "printf '\\n%%s\\n' 'Yorahm AGY launch %s'; %s" % (ticket, command)


def agy_launch_seen(terminal, ticket):
    read, ok = tried(system.read, terminal, 120)
    return ok and any(line.strip() == "Yorahm AGY launch " + ticket
                      for line in read["text"].splitlines())


def installed_agy_version():
    binary = shutil.which("agy") or os.path.join(HOME, ".local/bin/agy")
    try:
        version = subprocess.check_output([binary, "--version"], stderr=subprocess.DEVNULL,
                                          universal_newlines=True, timeout=3).strip()
    except (OSError, subprocess.SubprocessError):
        return None
    return version if re.fullmatch(r"\d+\.\d+(?:\.\d+)*\S*", version) else None


def agy_start_state(terminal, ticket):
    read, ok = tried(system.read, terminal, 120)
    if not ok:
        return {"startup": "unavailable"}
    state, ok = tried(system.get, terminal)
    if not ok:
        return {"startup": "unavailable"}
    lines = [line.strip() for line in read["text"].splitlines() if line.strip()]
    launch_indexes = [i for i, line in enumerate(lines) if line.startswith("Yorahm AGY launch ")]
    current = []
    if launch_indexes:
        latest = launch_indexes[-1]
        if lines[latest] != "Yorahm AGY launch " + ticket:
            return {"startup": "unavailable"}
        current = lines[latest + 1:]
    foreground = (state.get("foreground") or {}).get("name")
    status = state.get("status") or {}
    live = state.get("state") == "live"
    shell_prompt = bool(lines and re.search(r"[$#%❯>]$", lines[-1]))
    tail = (current if current else lines)[-15:]
    if live and not shell_prompt and any("Do you trust the contents of this project?" in line or "Trust this folder?" in line for line in tail):
        return {"startup": "trust"}
    if live and not shell_prompt and any("Continue with Google" in line or "Please sign in" in line for line in tail):
        return {"startup": "login"}
    if live and not shell_prompt and agent_of(state) == "agy":
        if status.get("state") in ("idle", "done", "background", "working") or any("? for shortcuts" in line for line in lines[-4:]):
            return {"startup": "ready"}
    if not current:
        return {"startup": "starting" if live else "unavailable"}
    at_shell = live and foreground in SHELLS and shell_prompt
    if at_shell and any("command not found" in line.lower() or "no such file or directory" in line.lower() for line in current):
        return {"startup": "missing"}
    if any(re.search(r"\bupdated\b.*restart|\bupdate\b.*complete", line, re.I) for line in current):
        if live and not at_shell:
            return {"startup": "installing"}
        version = installed_agy_version()
        return {"startup": "complete", "version": version} if at_shell and version else {"startup": "unavailable"}
    if at_shell or not live:
        failed = any(re.search(r"\bfailed\b|^error:|failed to start", line, re.I) for line in current)
        return {"startup": "failed" if failed else "unavailable"}
    for line in reversed(current):
        if re.search(r"\binstalling\b", line, re.I):
            return {"startup": "installing"}
        if re.search(r"\bdownloading\b", line, re.I):
            return {"startup": "downloading"}
        if re.search(r"\bupdating\b", line, re.I):
            return {"startup": "updating"}
    return {"startup": "starting"}


def run_command(terminal, command, folder=None, limit=20, new=False, only=None):
    """Types [command] into [terminal] once its shell waits at its prompt. Returns (reply, ok, typed)."""
    try:
        reply, ok = run(terminal, command, folder, limit=limit, new=new, only=only)
    except No as trouble:
        return {"error": trouble.args[0]}, False, False
    except NoAnswer as trouble:
        return no(*trouble.args[:2])[0], False, "unknown"
    if not ok:
        return reply, False, False
    if reply.get("typed"):
        return reply, True, True
    if reply.get("left"):
        return no("unconfirmed")[0], False, "unknown"
    return no("unavailable")[0], False, False


def restart(terminal, previous, ticket, command, pattern, state_of, start_line, seen):
    if not (CODEX_START_TICKET.fullmatch(previous) and CODEX_START_TICKET.fullmatch(ticket)
            and pattern.fullmatch(command)):
        return emit(False, "input")
    with held(terminal) as free:
        if not free:
            return emit(False, "busy")
        reply, ok = quiet(terminal)
        if not ok:
            return emit(False, why(reply), hc=reply)
        front = (tried(system.get, terminal)[0].get("foreground") or {}).get("pid")  # the shell of which the next line says that it has updated
        if state_of(terminal, previous).get("startup") != "complete":
            return emit(False, "stale")
        reply, ok, typed = run_command(terminal, start_line(command, ticket), only=front)
        if not ok and seen(terminal, ticket):
            ok, typed = True, True
        emit(ok, None if ok else why(reply), hc=reply, typed=typed)


def agy_restart(terminal, previous, ticket, command):
    restart(terminal, previous, ticket, command, AGY_START_COMMAND, agy_start_state, agy_start_line, agy_launch_seen)


CODEX_START_TICKET = re.compile(r"[a-f0-9]{32}")
CODEX_START_COMMAND = re.compile(r"codex(?:[ \t]+[^\r\n\x00]+)?")
SHELL_PROMPT = re.compile(r"[$#%❯>]$")


def codex_start_line(command, ticket):
    # The marker distinguishes this launch from installer output still in the terminal's scrollback.
    return "printf '\\n%%s\\n' 'Yorahm Codex launch %s'; %s" % (ticket, command)


def codex_launch_seen(terminal, ticket):
    read, ok = tried(system.read, terminal, 120)
    return ok and any(line.strip() == "Yorahm Codex launch " + ticket
                      for line in read["text"].splitlines())


def installed_codex_version():
    binary = shutil.which("codex") or os.path.join(HOME, ".local/bin/codex")
    try:
        version = subprocess.check_output([binary, "--version"], stderr=subprocess.DEVNULL,
                                          universal_newlines=True, timeout=3).strip()
    except (OSError, subprocess.SubprocessError):
        return None
    match = re.fullmatch(r"codex-cli (\S+)", version)
    return match[1] if match else None


def codex_box_there(terminal, state):
    """A Codex that is starting has drawn its input box."""
    screen, ok = tried(system.read, terminal)
    shown = (screen.get("text") or "").rstrip()
    return ok and state.get("state") == "live" and agent_of(state) == "codex" and not SHELL_PROMPT.search(shown) \
        and bool((codex_front(screen_lines(shown), state)[0] or [""])[0])


def codex_start_state(terminal, ticket):
    state, ok = tried(system.get, terminal)
    # The screen alone comes first: with the lines over it hc waits until nothing moves there, and Codex's logo does for some 14 s (measured).
    if ok and codex_box_there(terminal, state):
        return {"startup": "ready"}
    read, ok = tried(system.read, terminal, 120)
    state, known = tried(system.get, terminal)
    if not ok or not known:
        return {"startup": "unavailable"}
    lines = [line.strip() for line in read["text"].splitlines() if line.strip()]
    launch_indexes = [i for i, line in enumerate(lines) if line.startswith("Yorahm Codex launch ")]
    current = []
    if launch_indexes:
        latest = launch_indexes[-1]
        if lines[latest] != "Yorahm Codex launch " + ticket:
            return {"startup": "unavailable"}
        current = lines[latest + 1:]
    foreground = (state.get("foreground") or {}).get("name")
    live = state.get("state") == "live"
    shell_prompt = bool(lines and SHELL_PROMPT.search(lines[-1]))
    tail = (current if current else lines)[-12:]
    if live and not shell_prompt and any("Update available" in line for line in tail) and any(
            "Update now" in line for line in tail) and any("enter continue" in line for line in tail):
        return {"startup": "confirm"}
    if not current:
        return {"startup": "starting" if live else "unavailable"}
    started = next((i for i, line in enumerate(current) if line.startswith("Updating Codex via ")), None)
    if started is None:
        return {"startup": "starting" if live and not (foreground in SHELLS and shell_prompt) else "unavailable"}
    update = current[started:]
    at_shell = live and foreground in SHELLS and shell_prompt
    completed = "Update ran successfully! Please restart Codex."
    finished = next((i for i, line in enumerate(update) if line.lstrip("🎉 ").startswith(completed)), None)
    if finished is not None:
        if live and not at_shell:
            return {"startup": "installing"}
        if not at_shell or len(update) != finished + 2:
            return {"startup": "unavailable"}
        expected = next((m[1] for line in reversed(update) for m in
                         [re.fullmatch(r"Codex CLI (\S+) installed successfully\.", line)] if m), None)
        version = installed_codex_version() if expected else None
        return {"startup": "complete", "version": version} if version and version == expected else {"startup": "unavailable"}
    if at_shell or not live:
        failed = any(re.search(r"\bfailed\b|^curl:|^error:", line, re.I) for line in update)
        return {"startup": "failed" if failed else "unavailable"}
    for line in reversed(update):
        if line.startswith("==> Installing"):
            return {"startup": "installing"}
        if line.startswith("==> Downloading"):
            return {"startup": "downloading"}
    return {"startup": "updating"}


def codex_restart(terminal, previous, ticket, command):
    restart(terminal, previous, ticket, command, CODEX_START_COMMAND, codex_start_state, codex_start_line, codex_launch_seen)


def new(project, folder, command, bases=None, ticket=None):
    name = project.lower()  # hc names are lower case (MyApp → myapp)
    with held("", "launch") as free:
        if not free:
            return emit(False, "busy")
        there = tried(lambda: (system.named(name), True))[0]
        if there and "error" not in there:
            return emit(True, "exists", address=there["address"])
        if folder:
            if not os.path.isdir(folder):
                return emit(False, "no-folder", folders=[folder])
            place = folder
        else:
            found_dirs = [d for d in (os.path.join(b, project) for b in (bases or DEFAULT_BASES)) if os.path.isdir(d)]
            if len(found_dirs) != 1:  # none, or both: ask instead of guessing
                return emit(False, "no-folder" if not found_dirs else "two-folders", folders=found_dirs)
            place = found_dirs[0]
        reply, ok = tried(system.start, name, place)
        if not ok:
            if why(reply) == "exists" and reply["error"].get("address"):
                return emit(True, "exists", address=reply["error"]["address"])
            return emit(False, why(reply), hc=reply)
        address = reply.get("address")
        tracked_codex = ticket and CODEX_START_TICKET.fullmatch(ticket) and CODEX_START_COMMAND.fullmatch(command)
        tracked_agy = ticket and CODEX_START_TICKET.fullmatch(ticket) and AGY_START_COMMAND.fullmatch(command)
        if tracked_codex:
            command = codex_start_line(command, ticket)
        elif tracked_agy:
            command = agy_start_line(command, ticket)
        sent, ok, typed = run_command(address, command, place, new=True)
        if not ok and tracked_codex and codex_launch_seen(address, ticket):
            ok, typed = True, True
        elif not ok and tracked_agy and agy_launch_seen(address, ticket):
            ok, typed = True, True
        emit(ok, None if ok else "command-" + why(sent), address=address, cwd=place, typed=typed)


MODES.update({
    "new": lambda args: new(text(args[1]), "" if args[2] == "-" else text(args[2]), text(args[3]),
                            json.loads(text(args[4])) if len(args) > 4 and args[4] != "-" else None,
                            args[5] if len(args) > 5 else None),
    "codex_startup": lambda args: emit(True, **codex_start_state(args[1], args[2])),
    "codex_restart": lambda args: codex_restart(args[1], args[2], args[3], text(args[4])),
    "agy_startup": lambda args: emit(True, **agy_start_state(args[1], args[2])),
    "agy_restart": lambda args: agy_restart(args[1], args[2], args[3], text(args[4])),
})
