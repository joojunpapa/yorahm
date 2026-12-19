"""SCT session actions. Runs on the machine that hosts the session; the app sends it over SSH on every call like
transcript.py (D17·D18·D23·D25·D98). Text a person typed arrives base64-encoded and reaches hc as one argv element —
never through a shell. Python 3.6+ standard library only.

  send <terminal> <b64 text>                hc send (hc refuses while a dialog is open, waits for a person's draft) —
                                            not while a menu or picker waits for keys (its Enter would pick)
  send_files <terminal> <b64 paths json> <b64 text|->
                                            D233: pictures and files with words, as a person gives them in the
                                            terminal — each path pasted alone, then the words, then Enter — so every
                                            agent takes them as attachments; same guards as send, and never onto a draft
  keys <terminal> <key>...                  hc keys — the key pad
  command <terminal> <b64 /command>         a / command that starts no turn (/model·/effort): typed as keys, only into an
                                            empty input box (hc send would wait 5 s for a turn that never starts)
  answer <terminal> <turn> <kind> <key>...  hc keys, only while the session still shows that dialog (same turn, kind)
  answer_text <terminal> <turn> <kind> <key> <b64 text>
                                            a question answered in the person's words (D173): <key> = its 「Type
                                            something」 row, then the words pasted with Enter — same guard as answer
  stop <terminal> <clear>                   hc interrupt, then <clear> × ctrl+u — Claude Code puts the stopped prompt
                                            back in the input box and the next send would be appended to it (measured)
  kill <terminal> <rm 0|1>                  hc kill, and hc rm once it has finished
  rm <terminal>                             hc rm (hc refuses a live terminal: kill first)
  read <terminal> [lines]                   hc read — the screen (+ lines of history above it): question dialogs and the
                                            /model·/effort pickers are only there (D18·D103)
  mcps                                      MCP config files in ~/.claude (*mcp*.json), for the new-agent window
  agents <b64 project|->                    personas for --agent: ~/.claude/agents/*.md, and the project's .claude/agents
  files <b64 folder> <b64 query>            for @ in the input box (D24): up to 30 paths in the folder (git's list when it
                                            is a repository, else a bounded walk) that hold <query>, best first
  commands <b64 folder|->                   / names a session there can use besides the built-ins: skills and commands of
                                            the enabled plugins (plugin:name), ~/.claude and the folder's .claude (D119)
  usage                                     the weekly usage cache the status line writes (D29, same as hcl)
  new <b64 project> <b64 folder|-> <b64 command> [<b64 bases json>|- [<launch ticket>]]
                                            a live session of that name is reused; else a shell
                                            (--keep --no-parent) in <folder>, or <base>/<project> for the base folders
                                            (default ~/project, /opt/stacks), then the command typed into it — through
                                            the shell, so ~/.bashrc sets the token
  codex_startup <terminal> <launch ticket>  the current Codex startup phase from the terminal and installer output
  codex_restart <terminal> <previous ticket> <new ticket> <b64 command>
                                            repeat the launch in the same shell after a verified update
  folders <b64 bases json|->                for the new-session window (D126): the folders this machine's sessions
                                            work in, the base folders (given, else guessed from those) and the
                                            folders under each, and the home folder

One output line: {"sct":"done","ok":true|false,"why":…,"address":…,"hc":<hc's JSON>}
"""
import base64
import fcntl
import pty
import select
import struct
import termios
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import time

HOME = os.path.expanduser("~")
HC = os.path.join(HOME, ".local/bin/hc")


def emit(ok, why=None, **extra):
    out = {"sct": "done", "ok": ok}
    if why:
        out["why"] = why
    out.update(extra)
    sys.stdout.write(json.dumps(out, ensure_ascii=False, separators=(",", ":")) + "\n")
    sys.stdout.flush()


def text(arg):
    return base64.b64decode(arg).decode("utf-8")


def hc(*args, timeout=30):
    """hc's JSON reply (its errors are JSON too), and whether it succeeded."""
    try:
        r = subprocess.run([HC] + list(args) + ["--json"], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           universal_newlines=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return {"error": {"kind": "timeout"}}, False
    try:
        reply = json.loads(r.stdout or r.stderr)
    except ValueError:
        reply = {"error": {"kind": "output", "message": (r.stdout or r.stderr)[:200]}}
    return reply, r.returncode == 0 and "error" not in reply


def why(reply):
    err = reply.get("error") if isinstance(reply, dict) else None
    return (err or {}).get("kind") or "hc"


# The footer of a Claude Code menu or picker waiting for keys — same as QuestionScreen.MENU_FOOTER in the app.
MENU_FOOTER = re.compile(r"Esc to [a-z]|Enter to (select|confirm|save|submit)|to use this session only")


def menu_open(screen):
    return any(MENU_FOOTER.search(line) for line in [l.strip() for l in screen.splitlines() if l.strip()][-4:])


def codex_menu(screen):
    return any(re.search(r"enter (select|confirm|default)|esc (back|close|to cancel)", line, re.I)
               for line in [line for line in screen.splitlines() if line.strip()][-4:])


def agy_menu(screen):
    return any(re.search(r"Keyboard:.*enter Select|↑/↓ Navigate · enter (Confirm|Select)|esc Go Back|esc Skip", line, re.I)
               for line in [line for line in screen.splitlines() if line.strip()][-5:])


def agy_command(terminal, b64):
    """Open /model or /effort inside an idle agy session only when no menu is open (D240)."""
    cmd = text(b64)
    if cmd not in ("/model", "/effort"):
        return emit(False, "input")
    state, ok = hc("get", terminal)
    status = state.get("status") or {}
    if not ok or (state.get("foreground") or {}).get("name") != "agy" or status.get("state") not in ("idle", "done"):
        return emit(False, "input")
    screen, ok = hc("read", terminal)
    shown = screen.get("text") or "" if ok else ""
    if not ok or agy_menu(shown):
        return emit(False, "menu", text=shown)
    reply, ok = hc("keys", terminal, *list(cmd), "enter")
    emit(ok, None if ok else why(reply), hc=reply)


def agy_approval(screen):
    lines = [line.rstrip() for line in screen.splitlines()]
    starts = [i for i, line in enumerate(lines) if line.strip() == "Requesting permission for:"]
    options = [i for i, line in enumerate(lines) if re.fullmatch(r"[>› ]*1\.\s+Yes, run command", line.strip())]
    if not starts or not options or starts[-1] >= options[-1]:
        return None
    return "\n".join(lines[starts[-1]:options[-1]]).strip()


def agy_answer(terminal, turn, expected64, answer):
    state, ok = hc("get", terminal)
    status = state.get("status") or {}
    if (not ok or (state.get("foreground") or {}).get("name") != "agy" or
            status.get("state") != "blocked" or status.get("kind") != "permission" or
            state.get("turn") != int(turn) or answer not in ("yes", "no")):
        return emit(False, "stale")
    screen, ok = hc("read", terminal)
    what = agy_approval(screen.get("text") or "") if ok else None
    if what is None or what != text(expected64):
        return emit(False, "stale")
    # Press 1 for once-only execution; never option 3 which persists to settings.json (D236).
    keys(terminal, ["1" if answer == "yes" else "esc"])


AGY_START_COMMAND = re.compile(r"agy(?:[ \t]+[^\r\n\x00]+)?")


def agy_start_line(command, ticket):
    return "printf '\\n%%s\\n' 'Yorahm AGY launch %s'; %s" % (ticket, command)


def agy_launch_seen(terminal, ticket):
    read, ok = hc("read", terminal, "--lines", "120")
    return ok and any(line.strip() == "Yorahm AGY launch " + ticket
                      for line in (read.get("text") or "").splitlines())


def installed_agy_version():
    binary = shutil.which("agy") or os.path.join(HOME, ".local/bin/agy")
    try:
        version = subprocess.check_output([binary, "--version"], stderr=subprocess.DEVNULL,
                                          universal_newlines=True, timeout=3).strip()
    except (OSError, subprocess.SubprocessError):
        return None
    return version if re.fullmatch(r"\d+\.\d+(?:\.\d+)*\S*", version) else None


def agy_start_state(terminal, ticket):
    read, ok = hc("read", terminal, "--lines", "120")
    if not ok:
        return {"startup": "unavailable"}
    state, ok = hc("get", terminal)
    if not ok:
        return {"startup": "unavailable"}
    lines = [line.strip() for line in (read.get("text") or "").splitlines() if line.strip()]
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
    if live and not shell_prompt and (foreground == "agy" or status.get("app") == "antigravity"):
        if status.get("state") in ("idle", "done", "working") or any("? for shortcuts" in line for line in lines[-4:]):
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


def agy_restart(terminal, previous, ticket, command):
    if not (CODEX_START_TICKET.fullmatch(previous) and CODEX_START_TICKET.fullmatch(ticket)
            and AGY_START_COMMAND.fullmatch(command)):
        return emit(False, "input")
    if agy_start_state(terminal, previous).get("startup") != "complete":
        return emit(False, "stale")
    reply, ok = hc("send", terminal, agy_start_line(command, ticket), timeout=20)
    if not ok and agy_launch_seen(terminal, ticket):
        ok = True
    emit(ok, None if ok else why(reply), hc=reply)


def codex_command(terminal, b64):
    command = text(b64)
    if command not in ("/model", "/status", "/permissions"):
        return emit(False, "input")
    state, ok = hc("get", terminal)
    status = state.get("status") or {}
    if not ok or (state.get("foreground") or {}).get("name") != "codex" or status.get("state") not in ("idle", "done"):
        return emit(False, "input")
    screen, ok = hc("read", terminal)
    shown = (screen.get("text") or "").splitlines()
    prompt = next((line.strip() for line in reversed(shown) if line.lstrip().startswith("›")), "")
    if not ok or codex_menu("\n".join(shown)) or prompt not in ("›", "› Ask Codex to do anything"):
        return emit(False, "input")
    reply, ok = hc("keys", terminal, *list(command), "enter")
    emit(ok, None if ok else why(reply), hc=reply)


def codex_pick(terminal, heading64, choice64):
    state, ok = hc("get", terminal)
    if not ok or (state.get("foreground") or {}).get("name") != "codex":
        return emit(False, "input")
    screen, ok = hc("read", terminal)
    lines = [line.strip() for line in (screen.get("text") or "").splitlines() if line.strip()]
    heading = text(heading64)
    choice = text(choice64)
    footer = lines[-1] if lines else ""
    if not ok or heading not in lines or not codex_menu(footer):
        return emit(False, "menu")
    if heading == "Select Model and Effort":
        confirm = "enter" if "enter select" in footer else None
    elif heading.startswith("Select Reasoning Level"):
        confirm = "s" if "s session" in footer else None
        if confirm and choice.startswith("More reasoning"):
            confirm = "enter"
    else:
        confirm = None
    if confirm is None:
        return emit(False, "menu")
    options = [re.fullmatch(r"(›)?\s*([1-9][0-9]*)\.\s+(.*)", line) for line in lines[lines.index(heading) + 1:]]
    options = [m for m in options if m]
    current = next((i for i, option in enumerate(options) if option[1]), None)
    wanted = next((i for i, option in enumerate(options) if option[3] == choice), None)
    if current is None or wanted is None:
        return emit(False, "menu")
    step = "down" if wanted > current else "up"
    keys(terminal, [step] * abs(wanted - current) + [confirm])


def codex_approval(screen):
    heading = "Would you like to run the following command?"
    lines = [line.rstrip() for line in screen.splitlines()]
    starts = [i for i, line in enumerate(lines) if line.strip() == heading]
    options = [i for i, line in enumerate(lines) if re.fullmatch(r"[› ]*1\. Yes, proceed \(y\)", line)]
    if not starts or not options or starts[-1] >= options[-1] or not codex_menu("\n".join(lines)):
        return None
    return "\n".join(lines[starts[-1]:options[-1]]).strip()


def codex_answer(terminal, turn, expected64, answer):
    state, ok = hc("get", terminal)
    status = state.get("status") or {}
    if (not ok or (state.get("foreground") or {}).get("name") != "codex" or
            status.get("state") != "blocked" or status.get("kind") != "permission" or
            state.get("turn") != int(turn) or answer not in ("yes", "no")):
        return emit(False, "stale")
    screen, ok = hc("read", terminal)
    what = codex_approval(screen.get("text") or "") if ok else None
    if what is None or what != text(expected64):
        return emit(False, "stale")
    keys(terminal, ["y" if answer == "yes" else "esc"])


def codex_keys(terminal, names):
    # Codex's final picker saves a default on Enter; s applies the same selection to this session.
    if "enter" in names:
        reply, ok = hc("read", terminal)
        screen = reply.get("text") or ""
        if not ok or not codex_menu(screen):
            return emit(False, "menu")
        if any("s session" in line for line in [s for s in screen.splitlines() if s.strip()][-4:]):
            names = ["s" if key == "enter" else key for key in names]
    keys(terminal, names)


CODEX_START_TICKET = re.compile(r"[a-f0-9]{32}")
CODEX_START_COMMAND = re.compile(r"codex(?:[ \t]+[^\r\n\x00]+)?")
SHELLS = {"bash", "zsh", "fish", "sh", "dash", "ksh"}


def codex_start_line(command, ticket):
    # The marker distinguishes this launch from installer output still in the terminal's scrollback.
    return "printf '\\n%%s\\n' 'Yorahm Codex launch %s'; %s" % (ticket, command)


def codex_launch_seen(terminal, ticket):
    read, ok = hc("read", terminal, "--lines", "120")
    return ok and any(line.strip() == "Yorahm Codex launch " + ticket
                      for line in (read.get("text") or "").splitlines())


def installed_codex_version():
    binary = shutil.which("codex") or os.path.join(HOME, ".local/bin/codex")
    try:
        version = subprocess.check_output([binary, "--version"], stderr=subprocess.DEVNULL,
                                          universal_newlines=True, timeout=3).strip()
    except (OSError, subprocess.SubprocessError):
        return None
    match = re.fullmatch(r"codex-cli (\S+)", version)
    return match[1] if match else None


def codex_start_state(terminal, ticket):
    read, ok = hc("read", terminal, "--lines", "120")
    if not ok:
        return {"startup": "unavailable"}
    state, ok = hc("get", terminal)
    if not ok:
        return {"startup": "unavailable"}
    lines = [line.strip() for line in (read.get("text") or "").splitlines() if line.strip()]
    launch_indexes = [i for i, line in enumerate(lines) if line.startswith("Yorahm Codex launch ")]
    current = []
    if launch_indexes:
        latest = launch_indexes[-1]
        if lines[latest] != "Yorahm Codex launch " + ticket:
            return {"startup": "unavailable"}
        current = lines[latest + 1:]
    foreground = (state.get("foreground") or {}).get("name")
    live = state.get("state") == "live"
    shell_prompt = bool(lines and re.search(r"[$#%❯>]$", lines[-1]))
    tail = (current if current else lines)[-12:]
    if live and not shell_prompt and any("Update available" in line for line in tail) and any(
            "Update now" in line for line in tail) and any("enter continue" in line for line in tail):
        return {"startup": "confirm"}
    # The input box and its footer can be visible before hc reports the new foreground.
    codex_footer = bool(lines and re.search(r"for agents.*\? for shortcuts", lines[-1]))
    if live and not shell_prompt and (foreground == "codex" or codex_footer):
        if any(line.startswith("›") and not re.match(r"›\s*\d+\.", line) for line in lines[-5:]):
            return {"startup": "ready"}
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
    if not (CODEX_START_TICKET.fullmatch(previous) and CODEX_START_TICKET.fullmatch(ticket)
            and CODEX_START_COMMAND.fullmatch(command)):
        return emit(False, "input")
    if codex_start_state(terminal, previous).get("startup") != "complete":
        return emit(False, "stale")
    reply, ok = hc("send", terminal, codex_start_line(command, ticket), timeout=20)
    if not ok and codex_launch_seen(terminal, ticket):
        ok = True
    emit(ok, None if ok else why(reply), hc=reply)


def send(terminal, b64):
    # hc send pastes and presses Enter. With a menu or picker open that Enter picks for the person — in /effort and
    # /model it saves a default for every new session (2026-12-02, a test session). hc refuses only while blocked.
    screen, ok = hc("read", terminal)
    shown = screen.get("text") or "" if ok else ""
    if menu_open(shown):
        return emit(False, "menu", text=shown)
    if codex_menu(shown):
        current, known = hc("get", terminal)
        if known and (current.get("foreground") or {}).get("name") == "codex":
            return emit(False, "menu", text=shown)
    if agy_menu(shown):
        current, known = hc("get", terminal)
        if known and (current.get("foreground") or {}).get("name") == "agy":
            return emit(False, "menu", text=shown)
    # A person's unsent draft makes hc wait; bounded so the phone is not left hanging.
    reply, ok = hc("send", terminal, text(b64), timeout=20)
    emit(ok, None if ok else why(reply), hc=reply)


class Attached:
    """D233: this terminal as a person at it would have it — `hc attach` in a pty of the terminal's own size, so it
    is not resized for whoever else watches it (another attached screen stays on, measured 2026-12-18). hc send
    pastes and presses Enter at once, and the agents take a pasted path as a picture only when it comes alone
    (Codex: one path, the whole paste; Claude Code: a line of paths; agy: one path then words — measured
    2026-12-18). Pasting each piece apart gives all three the same: [Image #1] [Image #2] words, pictures attached."""

    def __init__(self, terminal):
        info, ok = hc("get", terminal)
        if not ok:
            raise OSError(why(info))
        self.pid, self.fd = pty.fork()
        if self.pid == 0:
            os.execv(HC, [HC, "attach", terminal])
        fcntl.ioctl(self.fd, termios.TIOCSWINSZ, struct.pack("HHHH", info.get("rows") or 24, info.get("cols") or 80, 0, 0))
        self.settle(1.0)

    def settle(self, seconds):
        """Waits, reading what the terminal draws (unread, the attach would stall)."""
        end = time.time() + seconds
        while time.time() < end:
            ready, _, _ = select.select([self.fd], [], [], 0.05)
            if ready:
                try:
                    os.read(self.fd, 65536)
                except OSError:
                    return

    def paste(self, words):
        os.write(self.fd, b"\x1b[200~" + words.encode("utf-8") + b"\x1b[201~")

    def enter(self):
        os.write(self.fd, b"\r")

    def close(self):
        try:
            os.write(self.fd, b"\x1c")  # ctrl+\ detaches
            self.settle(0.5)
        except OSError:
            pass
        try:
            os.waitpid(self.pid, 0)
        except OSError:
            pass


def agent_box(screen, agent):
    """What is in the agent's input box (its prompt mark taken off), or None when the box is not where it should be."""
    lines = [line.strip() for line in screen.splitlines()]
    mark = {"claude": "\u276f", "codex": "\u203a", "agy": ">"}.get(agent)
    if not mark:
        return None
    marks = [line for line in lines if line.startswith(mark)]
    return marks[-1][len(mark):].strip() if marks else None


# agy shows its mode in the empty box: 「Auto mode: … (shift+tab to cycle)」.
AGY_BOX_HINT = re.compile(r".*\(shift\+tab to cycle\)$")
ONE_PICTURE = re.compile(r"\[Image #\d+\]")


def send_files(terminal, b64paths, b64):
    paths = json.loads(text(b64paths))
    words = "" if b64 == "-" else text(b64).strip()
    if not paths or not all(isinstance(p, str) and p.startswith("/") and "\n" not in p for p in paths):
        return emit(False, "input")
    screen, ok = hc("read", terminal)
    if not ok:
        return emit(False, why(screen))
    shown = screen.get("text") or ""
    current, known = hc("get", terminal)
    if not known:
        return emit(False, why(current))
    agent = (current.get("foreground") or {}).get("name")
    agent = {"antigravity": "agy"}.get(agent, agent)
    if (current.get("status") or {}).get("state") == "blocked":
        return emit(False, "blocked")
    if menu_open(shown) or (agent == "codex" and codex_menu(shown)) or (agent == "agy" and agy_menu(shown)):
        return emit(False, "menu", text=shown)
    if agent not in ("claude", "codex", "agy"):
        return emit(False, "input")
    # Never onto a person's draft. agy shows nothing of a pasted picture in its box, so its box is looked at first;
    # Claude Code and Codex grey a hint into an empty box that a read cannot tell from words, so theirs is looked at
    # after the first picture, which replaces a hint but joins a draft.
    box = agent_box(shown, agent)
    if agent == "agy" and box not in ("",) and not (box and AGY_BOX_HINT.match(box)):
        return emit(False, "input")
    try:
        term = Attached(terminal)
    except OSError as e:
        return emit(False, str(e) or "hc")
    try:
        term.paste(paths[0])
        term.settle(0.8)
        if agent in ("claude", "codex"):
            now, ok = hc("read", terminal)
            first = agent_box(now.get("text") or "", agent) if ok else None
            if first is None or not ONE_PICTURE.fullmatch(first):
                if agent == "claude":
                    term.settle(0.1)
                    hc("keys", terminal, "backspace")  # takes the picture back (measured); Codex keeps it
                return emit(False, "input")
        for path in paths[1:]:
            term.paste(path)
            term.settle(0.6)
        if words:
            term.paste(words)
            term.settle(0.6)
        term.settle(0.4)  # Codex takes an Enter too close behind a paste as part of it (measured)
        term.enter()
        term.settle(0.5)
    finally:
        term.close()
    emit(True)


def keys(terminal, names):
    reply, ok = hc("keys", terminal, *names)
    emit(ok, None if ok else why(reply), hc=reply)


def command(terminal, b64):
    # hc send waits for the turn a send starts — a picker command starts none, so it gives up after 5 s (measured
    # 2026-12-02: 5.2 s every time; a message returns in 0.23 s). Keys do not wait for a person's draft, so they go
    # only into an empty input box; otherwise nothing is typed and the app says why.
    cmd = text(b64)
    screen, ok = hc("read", terminal)
    if not ok:
        return emit(False, why(screen))
    shown = screen.get("text") or ""
    if menu_open(shown):
        return emit(False, "menu", text=shown)
    if not re.fullmatch(r"/[a-z][a-z0-9-]{0,30}", cmd):
        return emit(False, "input")
    if input_empty(shown):
        typed = list(cmd)
    elif slash_over_hint(terminal, input_line(shown)):
        typed = list(cmd[1:])  # its / is in already
    else:
        return emit(False, "input")
    reply, ok = hc("keys", terminal, *typed, "enter")
    emit(ok, None if ok else why(reply), hc=reply)


def slash_over_hint(terminal, before):
    """Claude Code greys a hint into an empty input box (「Try "fix typecheck errors"」 in a new session, a suggested
    next prompt) and a screen read cannot tell grey from typed — the command was refused over words nobody wrote
    (2026-12-04, /compact). A key replaces a hint but joins a draft (measured 2026-12-04, 2.1.336: / over the hint
    left 「❯ /」, over 「hello」 left 「hello/」, backspace undid both). Type the /, look; on a draft take it back.
    True = the / stands alone in the box."""
    hc("keys", terminal, "/")
    now = before
    for _ in range(10):  # the program redraws a moment after the key
        time.sleep(0.1)
        screen, ok = hc("read", terminal)
        now = input_line(screen.get("text") or "") if ok else before
        if now != before:
            break
    if now is not None and now.split() == ["\u276f", "/"]:
        return True
    if now != before:  # only a / that landed is taken back: a blind backspace would eat the person's last letter
        hc("keys", terminal, "backspace")
    return False


def input_line(screen):
    """Claude Code's input box is the last line starting with ❯; a dialog's ❯ line has an option after it."""
    marks = [line.strip() for line in screen.splitlines() if line.strip().startswith("\u276f")]
    return marks[-1] if marks else None


def input_empty(screen):
    return input_line(screen) == "\u276f"


def changed(terminal, turn, kind):
    """None while the session still shows that dialog (same turn, kind); else what it shows now."""
    now, ok = hc("get", terminal)
    status = (now.get("status") or {}) if ok else {}
    if status.get("state") == "blocked" and str(now.get("turn")) == turn and status.get("kind") == kind:
        return None
    return {"state": status.get("state"), "turn": now.get("turn")}


def answer(terminal, turn, kind, names):
    now = changed(terminal, turn, kind)
    if now:
        return emit(False, "changed", hc=now)
    keys(terminal, names)


def answer_text(terminal, turn, kind, key, b64):
    # Measured 2026-12-05 (Claude Code 2.1.337): the row's number moves the cursor into it — keys sent with it in one
    # go may reach the list before it has moved; ctrl+u empties words typed there before; hc send pastes and presses
    # Enter, which answers. --force: hc refuses to type while the session is blocked, and here that is the point.
    now = changed(terminal, turn, kind)
    if now:
        return emit(False, "changed", hc=now)
    for step in ([key], ["ctrl+u"]):
        reply, ok = hc("keys", terminal, *step)
        if not ok:
            return emit(False, why(reply), hc=reply)
        time.sleep(0.3)
    reply, ok = hc("send", "--force", terminal, text(b64), timeout=20)
    emit(ok, None if ok else why(reply), hc=reply)


def stop(terminal, clear):
    reply, ok = hc("interrupt", terminal)
    if ok and reply.get("outcome") == "stopped" and clear > 0:
        hc("keys", terminal, *(["ctrl+u"] * clear))
    emit(ok, None if ok else why(reply), hc=reply)


def kill(terminal, remove):
    reply, ok = hc("kill", terminal)
    if not ok:
        return emit(False, why(reply), hc=reply)
    if not remove:
        return emit(True, hc=reply)
    for _ in range(50):  # hc kill hangs up, then escalates; rm needs it finished
        now, _ = hc("get", terminal)
        if now.get("state") != "live":
            break
        time.sleep(0.1)
    reply, ok = hc("rm", terminal)
    emit(ok, None if ok else why(reply), hc=reply)


def rm(terminal):
    reply, ok = hc("rm", terminal)
    emit(ok, None if ok else why(reply), hc=reply)


def read(terminal, lines=0):
    reply, ok = hc("read", terminal, *(["--lines", str(lines)] if lines else []))
    emit(ok, None if ok else why(reply), text=reply.get("text") if ok else None)


def mcps():
    names = sorted(n for n in os.listdir(os.path.join(HOME, ".claude")) if "mcp" in n and n.endswith(".json")
                   and not n.startswith("mcp-needs-auth"))
    emit(True, files=["~/.claude/" + n for n in names])


def agent_name(path):
    try:
        with open(path, encoding="utf-8") as f:
            head = f.read(2000)
    except OSError:
        return None
    if head.startswith("---"):
        for line in head.split("\n")[1:]:
            if line.strip() == "---":
                break
            if line.startswith("name:"):
                return line.split(":", 1)[1].strip().strip("'\"") or None
    return os.path.splitext(os.path.basename(path))[0]


def agents(project):
    dirs = [os.path.join(HOME, ".claude/agents")]
    if project:
        dirs += [os.path.join(HOME, "project", project, ".claude/agents"), os.path.join("/opt/stacks", project, ".claude/agents")]
    names = set()
    for d in dirs:
        for path in glob.glob(os.path.join(d, "*.md")):
            name = agent_name(path)
            if name:
                names.add(name)
    emit(True, files=sorted(names))


SKIP_DIRS = {".git", "node_modules", "build", ".gradle", "dist", "__pycache__", ".venv", "venv", "target", ".idea"}


def files(folder, query, limit=30, walk_cap=20000):
    if not os.path.isdir(folder):
        return emit(False, "no-folder")
    try:
        r = subprocess.run(["git", "-C", folder, "ls-files", "--cached", "--others", "--exclude-standard"],
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, universal_newlines=True, timeout=10)
        paths = r.stdout.splitlines() if r.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        paths = None
    if paths is None:  # not a repository: walk, skipping build and hidden folders, a bounded number of entries
        paths = []
        for root, dirs, names in os.walk(folder):
            dirs[:] = [d for d in dirs if d not in SKIP_DIRS and not d.startswith(".")]
            paths += [os.path.relpath(os.path.join(root, n), folder) for n in names]
            if len(paths) > walk_cap:
                break
    q = query.lower()
    hits = [p for p in paths if q in p.lower()]
    # File names that start with the query first, then the name holding it, then the path; shorter before longer.
    hits.sort(key=lambda p: (not os.path.basename(p).lower().startswith(q), q not in os.path.basename(p).lower(), len(p), p))
    emit(True, files=hits[:limit])


def commands(folder):
    places = [(os.path.join(HOME, ".claude"), "")]
    if folder:
        places.append((os.path.join(folder, ".claude"), ""))
    try:
        with open(os.path.join(HOME, ".claude/settings.json")) as f:
            enabled = [k for k, v in (json.load(f).get("enabledPlugins") or {}).items() if v is True]
        with open(os.path.join(HOME, ".claude/plugins/installed_plugins.json")) as f:
            installed = json.load(f).get("plugins") or {}
    except (OSError, ValueError, AttributeError):
        enabled, installed = [], {}
    for key in enabled:
        entry = installed.get(key)
        entry = entry[0] if isinstance(entry, list) and entry else entry
        path = entry.get("installPath") if isinstance(entry, dict) else None
        if path:
            places.append((path, key.split("@")[0] + ":"))
    names = set()
    for root, prefix in places:
        names.update(prefix + os.path.basename(os.path.dirname(p)) for p in glob.glob(os.path.join(root, "skills/*/SKILL.md")))
        names.update(prefix + os.path.basename(p)[:-3] for p in glob.glob(os.path.join(root, "commands/*.md")))
    emit(True, files=sorted(n for n in names if re.fullmatch(r"[A-Za-z0-9_.:-]{1,64}", n)))


def usage():
    try:
        with open(os.path.join(HOME, ".cache/claude-usage/week.json")) as f:
            data = json.load(f)
    except (OSError, ValueError):
        return emit(False, "no-usage")
    emit(True, usage={k: data.get(k) for k in ("used_percentage", "resets_at", "asof")})


DEFAULT_BASES = (os.path.join(HOME, "project"), "/opt/stacks")  # when the app sends none: where the maintainer keeps projects (/opt/stacks is also Dockge's)


def new(project, folder, command, bases=None, ticket=None):
    name = project.lower()  # hc names are lower case (MyApp → myapp)
    now, ok = hc("get", name)
    if ok and now.get("state") == "live":
        return emit(True, "exists", address=now.get("address"))
    if folder:
        if not os.path.isdir(folder):
            return emit(False, "no-folder", folders=[folder])
        place = folder
    else:
        found = [d for d in (os.path.join(b, project) for b in (bases or DEFAULT_BASES)) if os.path.isdir(d)]
        if len(found) != 1:  # none, or both: ask instead of guessing
            return emit(False, "no-folder" if not found else "two-folders", folders=found)
        place = found[0]
    reply, ok = hc("run", "--bg", "--name", name, "--cwd", place, "--keep", "--no-parent")
    if not ok:
        return emit(False, why(reply), hc=reply)
    address = reply.get("address")
    tracked_codex = ticket and CODEX_START_TICKET.fullmatch(ticket) and CODEX_START_COMMAND.fullmatch(command)
    tracked_agy = ticket and CODEX_START_TICKET.fullmatch(ticket) and AGY_START_COMMAND.fullmatch(command)
    if tracked_codex:
        command = codex_start_line(command, ticket)
    elif tracked_agy:
        command = agy_start_line(command, ticket)
    sent, ok = hc("send", address, command, timeout=20)
    if not ok and tracked_codex and codex_launch_seen(address, ticket):
        ok = True
    elif not ok and tracked_agy and agy_launch_seen(address, ticket):
        ok = True
    emit(ok, None if ok else "command-" + why(sent), address=address, cwd=place)


TEMP_ROOTS = ("/tmp/", "/var/tmp/", "/dev/shm/")  # test and scratch sessions, not places to start work in


def session_folders():
    """Where this machine's sessions work now, most used first — no setting needed, whatever the layout."""
    reply, ok = hc("ls")
    count = {}
    for t in (reply.get("terminals") or []) if ok else []:
        cwd = t.get("cwd")
        if "/" not in str(t.get("address")) and isinstance(cwd, str) and os.path.isdir(cwd) and cwd != HOME \
                and not (cwd.startswith(TEMP_ROOTS) and not cwd.startswith(HOME + "/")):
            count[cwd] = count.get(cwd, 0) + 1
    return sorted(count, key=lambda c: (-count[c], c))


def guessed_bases(used):
    """The folders that hold the sessions' folders (~/project, ~/workspace, ~/code — however each person keeps them)."""
    parents = {}
    for cwd in used:
        parent = os.path.dirname(cwd)
        if parent not in ("/", HOME, ""):
            parents[parent] = parents.get(parent, 0) + 1
    # A folder holding two or more sessions' folders is a base; a single stray one only when nothing else is.
    ranked = sorted(parents, key=lambda p: (-parents[p], p))
    found = [p for p in ranked if parents[p] >= 2][:3] or ranked[:1]
    return found + [b for b in DEFAULT_BASES if os.path.isdir(b) and b not in found]


def folders(bases):
    used = session_folders()
    out = {}
    for base in bases or guessed_bases(used):
        try:
            out[base] = sorted(e.name for e in os.scandir(base) if e.is_dir() and not e.name.startswith("."))[:200]
        except OSError:
            out[base] = None  # missing or unreadable: the window says so instead of hiding it
    emit(True, folders=used, bases=out, home=HOME)


SKILLS = os.path.join(HOME, ".claude/skills")
# D144 · D159: the app's skills (core AppSkills) — only these folders are ever written or removed.
SKILL_NAMES = ("yorahm-window", "yorahm-share")
# D244: their names until 2026-12-18. Install and remove take these away too — left, each would run beside its new
# twin. Only a folder whose SKILL.md says it is that skill is touched.
OLD_SKILL_NAMES = ("sct-window", "sct-files")


def skill(action, b64):
    """[b64] = {name: text}. installed = any of them is there; current = all are there with this text."""
    want = {} if b64 == "-" else json.loads(text(b64))
    paths = {name: os.path.join(SKILLS, name, "SKILL.md") for name in SKILL_NAMES}
    for name, path in paths.items():
        folder = os.path.dirname(path)
        if action == "install" and name in want:
            os.makedirs(folder, exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                f.write(want[name])
        elif action == "remove":
            if os.path.exists(path):
                os.remove(path)
            if os.path.isdir(folder) and not os.listdir(folder):
                os.rmdir(folder)
    old = [name for name in OLD_SKILL_NAMES if old_skill(name)]
    if action in ("install", "remove"):
        for name in old:
            path = os.path.join(SKILLS, name, "SKILL.md")
            os.remove(path)
            if not os.listdir(os.path.dirname(path)):
                os.rmdir(os.path.dirname(path))
        old = []
    there = {name: os.path.isfile(path) for name, path in paths.items()}

    def same(name):
        with open(paths[name], encoding="utf-8") as f:
            return f.read() == want.get(name)
    # An old install shows as installed, not current: Update moves it to the new names.
    emit(True, installed=any(there.values()) or bool(old),
         current=not old and all(there.values()) and all(same(n) for n in SKILL_NAMES))


def old_skill(name):
    path = os.path.join(SKILLS, name, "SKILL.md")
    try:
        with open(path, encoding="utf-8") as f:
            return f.read(200).startswith("---\nname: " + name + "\n")
    except OSError:
        return False


def main(args):
    mode = args[0]
    if mode == "send":
        send(args[1], args[2])
    elif mode == "send_files":
        send_files(args[1], args[2], args[3])
    elif mode == "keys":
        keys(args[1], args[2:])
    elif mode == "codex_answer":
        codex_answer(args[1], args[2], args[3], args[4])
    elif mode == "codex_pick":
        codex_pick(args[1], args[2], args[3])
    elif mode == "codex_keys":
        codex_keys(args[1], args[2:])
    elif mode == "codex_command":
        codex_command(args[1], args[2])
    elif mode == "codex_startup":
        emit(True, **codex_start_state(args[1], args[2]))
    elif mode == "codex_restart":
        codex_restart(args[1], args[2], args[3], text(args[4]))
    elif mode == "agy_answer":
        agy_answer(args[1], args[2], args[3], args[4])
    elif mode == "agy_startup":
        emit(True, **agy_start_state(args[1], args[2]))
    elif mode == "agy_restart":
        agy_restart(args[1], args[2], args[3], text(args[4]))
    elif mode == "agy_command":
        agy_command(args[1], args[2])
    elif mode == "command":
        command(args[1], args[2])
    elif mode == "answer":
        answer(args[1], args[2], args[3], args[4:])
    elif mode == "answer_text":
        answer_text(args[1], args[2], args[3], args[4], args[5])
    elif mode == "stop":
        stop(args[1], int(args[2]))
    elif mode == "kill":
        kill(args[1], args[2] == "1")
    elif mode == "rm":
        rm(args[1])
    elif mode == "read":
        read(args[1], int(args[2]) if len(args) > 2 else 0)
    elif mode == "mcps":
        mcps()
    elif mode == "files":
        files(text(args[1]), text(args[2]))
    elif mode == "commands":
        commands("" if args[1] == "-" else text(args[1]))
    elif mode == "usage":
        usage()
    elif mode == "agents":
        agents("" if args[1] == "-" else text(args[1]))
    elif mode == "new":
        new(text(args[1]), "" if args[2] == "-" else text(args[2]), text(args[3]),
            json.loads(text(args[4])) if len(args) > 4 and args[4] != "-" else None,
            args[5] if len(args) > 5 else None)
    elif mode == "skill":
        skill(args[1], args[2])
    elif mode == "folders":
        folders(None if args[1] == "-" else json.loads(text(args[1])))
    else:
        emit(False, "usage")


if __name__ == "__main__":
    main(sys.argv[2:] if sys.argv[0] == "-c" else sys.argv[1:])
