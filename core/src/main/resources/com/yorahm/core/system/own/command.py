# The command yorahm: the words that a person and an agent type, and what they are told. Behind all of the others.
import os
import re
import resource
import sys
import time

MINE = os.path.join(system.FOLDER, "yorahm.py")
TITLES = {"claude": "Claude Code", "codex": "Codex", "agy": "Antigravity"}
PLACES = ("right", "down", "tab", "tab-right", "tab-down")
PLACE = "yorahm.place"
HELP = [
    ("", "the sessions of this machine; a number opens one"),
    ("start [--name N] [--in FOLDER] [claude ...]", "a new session in this folder, with that command typed into its shell"),
    ("open NAME", "shows a session here. ctrl+\\ leaves it, and it goes on"),
    ("end NAME", "ends it, with all that runs in it"),
    "\nAn agent has these too, for the sessions that it has started, and for the one that has started it (parent):",
    ("start --beside PLACE [--name N] [--in FOLDER] -- AGENT [--model M] [--effort E] \"TASK\"", "PLACE: %s. AGENT: claude, codex, agy" % ", ".join(PLACES)),
    ("send parent|NAME \"WORDS\"", "gives it a message; - in place of the words reads them from stdin"),
    ("wait NAME [--for SECONDS]", "says when it is done, asks something, or has ended"),
    ("read NAME [--lines N]", "what stands on its screen, and N lines over it"),
    """
A session is a terminal that goes on when its window is closed, until its shell ends, or this machine does. Its shell is your login shell. Of the
variables of the terminal in which you start it, it gets only where your display, your bus and your ssh agent are. What is written there can set your
clipboard, as in any terminal. After a restart nothing starts by itself: "open" brings a session back, with its conversation.

All of it is one file and its folder, ~/.yorahm. It writes down nothing of what you type or see. To take it away without the app:""",
    ("end --all", "and then: rm -r ~/.yorahm ~/.local/bin/yorahm; and if you had it switched on here: loginctl disable-linger")]


def me():
    """This command, as it was called: that is what works here."""
    name = os.path.basename(sys.argv[0])
    return "python3 ~/.yorahm/yorahm.py" if not os.access(MINE, os.X_OK) else "~/.yorahm/yorahm.py" if name == "yorahm.py" else name


def say(text, end="\n"):
    """In UTF-8, whatever letters the login is set to: an older Python would break down at a name that has none of those."""
    sys.stdout.flush()
    sys.stdout.buffer.write((text + end).encode("utf-8", "replace"))
    sys.stdout.buffer.flush()


def answer_to(question):
    say(question, end=" ")
    said = sys.stdin.buffer.readline()
    if not said:
        raise EOFError
    return said.decode("utf-8", "replace").strip()


def options(args, **known):
    """({name: its value}, the words behind the options). An option that is not known is none of ours: a word begins there."""
    given = dict.fromkeys(known)
    while args and args[0][:2] == "--":
        name, sign, value = args[0][2:].partition("=")
        if name == "":
            return given, args[1:]
        if name not in known:
            raise Stop("There is no option %s here." % args[0])
        if known[name] is bool:
            given[name], args = True, args[1:]
            continue
        if not sign and len(args) < 2:
            raise Stop("%s needs something behind it." % args[0])
        given[name], args = value if sign else args[1], args[1 if sign else 2:]
    return given, args


def behind(args):
    """Options that stand behind the name come before it."""
    return args[1:] + args[:1] if args[1:2] and args[1][:2] == "--" else args


def number(text, most):
    if not re.fullmatch("[0-9]{1,7}", text or ""):
        raise Stop("%s is no number." % text)
    return min(int(text), most)


def here():
    """Somebody can be shown something here, and be asked."""
    return os.isatty(0) and os.isatty(1)


def yes(question):
    """Whether a person says so."""
    if not here():
        raise Stop("It asks something first (%s), and there is no terminal to answer in." % question)
    try:
        return answer_to(question + " [y/N]").lower() in ("y", "yes", "\u315b", "\ub124", "\uc608")  # the same key in Korean, and yes in it
    except (EOFError, KeyboardInterrupt):
        say("")
        return False


# --- the list

def ago(ms):
    minutes = max(0, int(time.time() - ms / 1000.0) // 60)
    return "%d min" % minutes if minutes < 120 else "%d h" % (minutes // 60) if minutes < 2880 else "%d days" % (minutes // 1440)


def doing(now):
    """What goes on there, in a few words."""
    status, state = now.get("status"), (now.get("status") or {}).get("state")
    if now["state"] != "live":
        return "cut off by a restart" if now.get("cut_off") == "restart" else "ended from outside"
    if status is None and "status" in now:
        return ""
    since = now.get("status_ms")
    return {"working": "at work" + (", %s" % ago(since) if since else ""), "blocked": "asks you something", "done": "done", "background": "done, something it started still runs",
            "error": "stopped by an error", "idle": "at rest"}.get(state) or ("does not answer" if "rows" not in now else "")


def runs(now):
    """What runs there, by its name, as any program can call itself."""
    app = (now.get("labels") or {}).get(system.TALK, "").partition(" ")[0]
    if now["state"] != "live":
        return next((TITLES[name] for name, its in AGENTS.items() if its == app), "")
    name = agent_of(now) or (now.get("foreground") or {}).get("name") or ""
    return "shell" if name in SHELLS else TITLES.get(name, name)


def short(folder):
    return "~" + folder[len(HOME):] if (folder + "/").startswith(HOME + "/") else folder


def list_(args):
    who, all = Asker(), listed()
    if not all:
        return say('No sessions here. "%s start" begins one.' % me())
    rows = []
    for i, now in enumerate(all):
        upper = parent_of(now, all)
        more = "started by %s" % called(upper) if upper else "opens with its conversation" if now["state"] != "live" and system.TALK in now.get("labels", {}) else ""
        rows.append(["%2d" % (i + 1), called(now), runs(now), doing(now), short(now.get("cwd") or ""), more])
        rows[-1] = [plain(each) for each in rows[-1]]
        if now["state"] == "live":
            remember(now)
    wide = [max(len(row[k]) for row in rows) for k in range(6)]
    say("\n".join("  ".join(row[k].ljust(wide[k]) for k in range(6)).rstrip() for row in rows))
    if who.agent or who.id or not here():
        return
    try:
        which = answer_to("Which one? (a number, Enter for none)")
    except (EOFError, KeyboardInterrupt):
        return say("")
    if which:
        show(who.find(which))


# --- a person's

def show(now):
    """The session in this terminal, until it is left or has ended."""
    if now["state"] != "live":
        new = done(again(now["address"]))
        if not new.get("typed"):
            say("Its conversation is not known, or did not open: this is a shell in its folder.")
        now = done(system.get(new["address"]))
    if not here():
        raise Stop("This is no terminal that could show it.")
    name, id = called(now), now["address"]
    while True:
        how = Window(id).show()
        if how != "taken":
            break
        told = done(system.get(id))
        try:
            answer_to("%s is open in another window now (%s x %s). Enter brings it back here, ctrl+c leaves it." % (name, told.get("cols"), told.get("rows")))
        except (EOFError, KeyboardInterrupt):
            how = "left"
            say("")
            break
    now, ok = tried(system.get, id)
    remember(now)
    how = "cut off" if how == "ended" and ok and now["state"] != "live" else how
    with_ = " with its conversation" * (system.TALK in now.get("labels", {}))
    say({"cut off": "%s was cut off. It opens again%s: %s open %s" % (name, with_, me(), quoted(name, "bash")), "left": "%s goes on. Back to it: %s open %s" % (name, me(), quoted(name, "bash")), "ended": "%s has ended." % name}.get(how) or "%s does not answer. It may go on: %s open %s" % (name, me(), quoted(name, "bash")))


def open_(args):
    who = Asker()
    who.person()
    if who.now:
        raise Stop("Leave this one first: ctrl+\\")
    show(who.find(one(args)))


def one(args):
    """The one word that this command takes."""
    if len(args) != 1:
        raise Stop("Which one? %s lists them." % me())
    return args[0]


def end(args):
    who = Asker()
    given, args = options(behind(args), all=bool, yes=bool)
    if given["all"]:
        who.person()
        all, rest = [[each for each in listed() if (each["state"] == "live") is lives] for lives in (True, False)]
        if not all:
            return say("No session runs.%s" % (" %d that were cut off are still in the list: %s end NAME takes one away." % (len(rest), me()) if rest else ""))
        if all and not given["yes"] and not yes("End %d sessions? %s" % (len(all), ", ".join(map(called, all)))):
            return
    else:
        all = [who.find(one(args))]
        if not who.agent and all[0]["state"] == "live" and not given["yes"] and not yes("End %s?%s" % (called(all[0]), " %s is at work there." % runs(all[0]) if doing(all[0]).startswith("at work") else "")):
            return
    for now in sorted(all, key=lambda each: each["address"] == who.id):  # its own comes last: with it ends this command
        if now["state"] != "live":
            done(system.remove(now["address"]))
        else:
            try:
                done(system.kill(now["address"]))
            except NoAnswer:
                if who.agent or not yes("%s does not answer. End it by force?" % called(now)):
                    raise Stop("%s does not answer." % called(now))
                system.force(now["address"])
        say("%s %s" % (called(now), "has ended." if now["state"] == "live" else "is taken off the list."))


def stays():
    """Asks once what is to become of sessions when the person logs out, where that would end them."""
    if not here() or not system.login()[0] or system.answer_given():
        return
    say("Programs that you start here end some seconds after you have logged out of this machine, and sessions with them.\n"
        "Linux has a switch against that, for your account: loginctl enable-linger")
    if not yes("Turn it on?"):
        system.answered("no")
    elif not system.linger(True):
        say("This machine does not let you. Its administrator can: sudo loginctl enable-linger %s" % os.environ.get("USER", ""))


# --- a new session

def start(args):
    who = Asker()
    who.known()
    given, words = options(args, name=str, beside=str, **{"in": str})
    if given["beside"] not in (None,) + PLACES:
        raise Stop("Beside means one of: %s." % ", ".join(PLACES))
    try:
        folder = os.path.abspath(os.path.expanduser(given["in"] or os.getcwd()))
    except FileNotFoundError:
        raise Stop("The folder in which this terminal is has been deleted. Go to another one, or name it: --in FOLDER")
    # Who wants each of his terminals to be a session writes this into a start file, and each session's shell reads that too. There nobody has typed yet.
    if who.now and not who.agent and who.told.get("typed", 0) is None:
        raise Stop("No other session begins here: a start file of this shell asks for one, and this is a session already.")
    if sum(time.time() * 1000 - (each.get("created_ms") or 0) < 10000 for each in listed()) > 9:
        raise Stop("Ten sessions have begun within ten seconds, so this begins none. Does a start file of your shell begin one (~/.bashrc, ~/.profile)? Each session reads it too.")
    job, around, needed_relaxed = {}, None, False
    if who.agent or given["beside"]:
        upper, all = who.inside(), listed()
        job = {"parent": upper["address"], "labels": {PLACE: given["beside"]} if given["beside"] else {}}
        if who.agent:
            words, needed_relaxed = allowed(words)
            if parent_of(upper, all):
                raise Stop("This session was itself started by another one, so it starts none. Ask your person.")
            if family(upper, all) >= AT_MOST:
                raise Stop("%d sessions belong together here already. End one first: %s end NAME" % (AT_MOST, me()))
            unchanged(folder, upper, who)
            around = process_env(who.told["shell"])  # its own could have another folder with programs in front, or another home
            talk = talk_of(upper)
            job["labels"].update({ASKED: "%s %s" % talk[:2]} if talk else {})
    if not who.agent:
        stays()
    if words and words[0] in ("codex", "agy"):  # a server that they share with others would run commands outside of the session
        alone = {"codex": "--no-daemon", "agy": "--no-server"}[words[0]]
        words = words[:1] + [alone] * (alone not in words) + words[1:]
    name = given["name"] or free_name(words[0] if who.agent else os.path.basename(folder))
    new, ok = system.begin(name, folder, desk=not who.agent, around=around, **job)
    if not ok and new["error"]["kind"] == "exists":
        raise Stop("There is a %s already. Back to it: %s open %s" % (name, me(), quoted(name, "bash")) if not who.agent else "There is a %s already: take another name." % name)
    id = done((new, ok))["address"]
    def agent_ok():
        if needed_relaxed and not system.limits_relaxed():
            raise Stop("Only a person can start it so: limits were turned back on.")
        unchanged(folder, upper, who)
        return True

    try:
        # One word with blanks in it is a whole line of the person's.
        still = agent_ok if who.agent else None  # it takes a while until the shell is there
        came = done(run(id, words[0] if len(words) == 1 and " " in words[0] else words, folder, still=still)) if words else {}
    except (No, Stop):
        system.kill(id)  # nothing has begun in it
        raise
    if who.agent:
        said = said_started(id, name, words, came)
        try:
            agent_ok()  # and until the other one has read them
        except Stop:
            system.kill(id)
            raise
        return say(said)
    if words and not came["typed"]:
        say("The command did not run: %s" % ("somebody else has typed there, and it stands there still." if came.get("left") else "the shell there did not wait for one."))
    if who.id or not here():
        end = time.monotonic() + 0.3
        while time.monotonic() < end:  # the shell of an account without a login ends at once
            if not system.get(id)[1]:
                raise Stop("%s has ended at once, for its shell has: %s" % (name, os.environ.get("SHELL") or pwd.getpwuid(os.getuid()).pw_shell or "sh"))
            time.sleep(0.05)
        return say("%s has started. %s it: %s open %s" % (name, "Leave this one with ctrl+\\, then to" if who.id else "To", me(), quoted(name, "bash")))
    if not words or came["typed"]:
        say("%s: ctrl+\\ leaves it, and it goes on." % name)
    show(done(system.get(id)))


def unchanged(folder, now, who):
    """For an agent: the folder has no settings for agents that are newer than the session it asks from, unless relaxed (D282)."""
    if system.limits_relaxed():
        return
    path = changed_since(folder, now["created_ms"], who.agent)
    if path:
        raise Stop("Only a person can start one there: %s has changed since this session began." % plain(short(path)))


# Known permission and settings options unlocked when limits are relaxed (D282).
# {agent: {option_name: arity (0 = flag only, 1 = takes one value)}}. Unknown options stay refused.
RELAXED_OPTIONS = {
    "claude": {
        "--permission-mode": 1,
        "--dangerously-skip-permissions": 0,
        "--allow-dangerously-skip-permissions": 0,
        "--settings": 1,
        "--setting-sources": 1,
    },
    "codex": {
        "-a": 1,
        "--ask-for-approval": 1,
        "-s": 1,
        "--sandbox": 1,
        "--approve-for-me": 0,
        "--dangerously-bypass-approvals-and-sandbox": 0,
        "--dangerously-bypass-hook-trust": 0,
        "-c": 1,
        "--config": 1,
        "-p": 1,
        "--profile": 1,
    },
    "agy": {
        "--mode": 1,
        "--dangerously-skip-permissions": 0,
        "--sandbox": 0,
        "--settings": 1,
    },
}


def allowed(words):
    """What an agent may start: another one, by its name, with a model, an effort and a task. Its person has perhaps said once and for all that it may use
    this command; so nothing goes along that loosens what an agent asks its person for, or brings settings — unless relaxed in Settings (D282)."""
    if not words or words[0] not in AGENTS:
        raise Stop("Only a person can start it so. An agent starts claude, codex or agy, by that name and with a task.")
    relaxed, known = system.limits_relaxed(), RELAXED_OPTIONS.get(words[0], {})
    line, rest, task, used_relaxed = words[:1], words[1:], None, False
    while rest:
        name, sign, value = rest[0].partition("=")
        mapped = {"-m": "--model"}.get(name, name)
        if mapped in ("--model", "--effort") and (sign or len(rest) > 1):
            value, rest = value if sign else rest[1], rest[1 if sign else 2:]
            if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._\[\]-]{0,63}", value):
                raise Stop("%s is no %s." % (value, mapped[2:]))
            line += ["-c", "model_reasoning_effort=%s" % value] if mapped == "--effort" and words[0] == "codex" else [mapped, value]
        elif rest[0] == "-i" and words[0] == "agy":
            rest = rest[1:]
        elif relaxed and name in known:
            arity = known[name]
            if arity == 0:
                if sign:
                    raise Stop("Only a person can start it so (%s)." % rest[0][:40])
                line.append(name)
                rest = rest[1:]
            else:
                if sign:
                    val, step = value, 1
                elif len(rest) >= 2 and not rest[1].startswith("-"):
                    val, step = rest[1], 2
                else:
                    raise Stop("Only a person can start it so (%s)." % rest[0][:40])
                if not val or typable(val) != val:
                    raise Stop("Only a person can start it so (%s)." % rest[0][:40])
                line += [name + "=" + val] if sign else [name, val]
                rest = rest[step:]
            used_relaxed = True
        elif task is None and rest[0][:1] not in ("-", ""):
            task, rest = tamed(rest[0]), rest[1:]
            if task[0] in "/!#":
                raise Stop("A task begins with a word, and not with %s." % task[0])
        else:
            raise Stop("Only a person can start it so (%s). An agent gives it a model, an effort and a task." % rest[0][:40])
    if task and "send parent" not in task:
        task += "\n\nThis comes from another session. When you are done, or stuck, tell it so once, in a few lines (a long result belongs into a file that they name): %s send parent \"<your words>\"" % (
            "~/.yorahm/yorahm.py" if os.access(MINE, os.X_OK) else "python3 ~/.yorahm/yorahm.py")
    return line + (["-i"] * (words[0] == "agy") + [task] if task else []), used_relaxed


def came_of(command, lines):
    """What stands on a screen under this command, which can go over several rows. None where it is not to be seen. Over it there can be advice for a
    new account, and what came of it can have words of its own."""
    def signs(text):
        return re.sub(r"[\s'\"\\]", "", text)
    whole = signs(command)
    for i, line in enumerate(lines):
        row = signs(line)
        at = next((n for n in range(min(len(row), len(whole)), min(len(whole), 3) - 1, -1) if row.endswith(whole[:n])), 0)  # behind the prompt
        while at:
            i += 1
            if at == len(whole):
                return lines[i:]
            row = signs(lines[i]) if i < len(lines) else ""
            at = at + len(row) if row and whole.startswith(row, at) else 0
    return None


def said_started(id, name, words, came):
    """What an agent hears: that the other one has begun, or why not. Then nothing is left of the session."""
    began, look = time.monotonic(), None
    while came["typed"] and time.monotonic() < began + 15:
        look = Look(id)
        if look.agent == words[0]:  # not just any program: some machines have one that says what could be meant when there is none of that name
            return "%s %s has started." % (id, name)
        if time.monotonic() > began + 1 and at_prompt(look, 2):  # its shell waits for the next one already
            break
        time.sleep(0.05)
    else:
        if came["typed"]:
            return "%s %s has started. Nothing of it is in front there yet." % (id, name)
    lines = [line.strip() for line in (look.text if look else "").split("\n") if line.strip()][:-1]  # without the prompt that waits
    after = came_of(" ".join(words), lines)
    system.kill(id)
    raise Stop("It did not start: %s" % ((" ".join(lines)[-300:] if after is None else " ".join(after)[:300]) or "the shell there did not wait for a command"))


# --- an agent's, for its family

def send_(args):
    who = Asker()
    if len(args) < 2:
        raise Stop('%s send NAME "WORDS"' % me())
    words = sys.stdin.buffer.read().decode("utf-8", "replace") if args[1:] == ["-"] else " ".join(args[1:])
    if not typable(words).strip():
        raise Stop("There are no words.")
    to, talk = who.find(args[0], upwards=True), None
    if to["state"] != "live":
        raise Stop("Not sent: %s was cut off." % called(to))
    if who.agent:
        mine = who.inside()
        lower = mine if args[0] == "parent" else to
        words = marked(words, mine)
        # A report is for the conversation that has given the task; other words are for the one that is there now, however long they wait.
        talk = (mine.get("labels") or {}).get(ASKED) if lower is mine else " ".join((talk_of(to) or ())[:2])
        counted(lower)
    end, turn = time.monotonic() + (90 if who.agent else 0), to.get("turn")
    while True:
        said, ok = send_words(to["address"], words, (to.get("foreground") or {}).get("pid"), talk)
        if ok or said["error"].get("left") or said["error"]["kind"] not in ("dialog", "draft", "busy", "changed", "unknown") or time.monotonic() > end:
            break
        time.sleep(1)
    if not ok:
        why = said["error"]
        if why["kind"] == "talk":
            raise Stop("Not sent: another conversation is open in %s by now. Tell your person.%s" % (called(to), " Something of it stands in its input box still." if why.get("left") else ""))
        raise Stop("Not sent: %s.%s" % (why["message"] or why["kind"], " Something of it stands in its input box still." if why.get("left") else ""))
    end = time.monotonic() + 3
    while time.monotonic() < end:  # whoever waits for it next must not take the last answer for this one's
        now, ok = tried(system.get, to["address"])
        if not ok or (now.get("status") or {}).get("state") not in ("done", "background", "idle", "error") or now.get("turn") != turn:
            break
        time.sleep(0.05)
    say("Arrived." if said["arrived"] is True else "Sent; nobody can tell whether it arrived.")


def stopped(now, worked):
    """What has become of its work, None while it goes on or has not begun."""
    state = (now.get("status") or {}).get("state")
    if now["state"] != "live":
        return "ended"
    if "status" in now and now["status"] is None:
        return "its agent has ended"
    if state == "blocked":
        words = now["status"].get("msg") or now["status"].get("kind") or "something"
        return "asks: %s" % " ".join(typable(words).split())  # its own words, and this may be a terminal
    return {"done": "done", "background": "done, something it started still runs", "error": "stopped by an error"}.get(state) or ("stopped by hand" if state == "idle" and worked else None)


def wait(args):
    who = Asker()
    given, args = options(behind(args), **{"for": str})
    id, limit = who.find(one(args))["address"], number(given["for"] or "100", 86400)
    end, worked, began = time.monotonic() + limit, False, time.monotonic()
    while True:
        now, ok = system.get(id)
        how = stopped(now, worked) if ok else "ended"
        worked = worked or (now.get("status") or {}).get("state") in ("working", "blocked")
        if how:
            remember(now)
            return say(how)
        if time.monotonic() > end:
            return say({"working": "still at work", "idle": "at rest"}.get((now.get("status") or {}).get("state"), "still starting"))
        time.sleep(0.5)


def read_(args):
    who = Asker()
    given, args = options(behind(args), lines=str)
    shown = done(system.read(who.find(one(args))["address"], number(given["lines"] or "0", 1000)))
    say(shown["text"].strip("\n"))


def help_(args):
    for each in HELP:
        say(each if isinstance(each, str) else "  %s %s\n      %s" % ((me(),) + each))


WORDS = {"list": list_, "start": start, "open": open_, "end": end, "send": send_, "wait": wait, "read": read_, "help": help_, "--help": help_, "-h": help_,
         "--version": lambda args: say(done(system.here()).get("version", ""))}


def main(args):
    if not args:
        args = ["list"]
    if args[0] not in WORDS:
        raise Stop("There is no word %s here. %s help says which there are." % (args[0], me()))
    WORDS[args[0]](args[1:])


def no_dump():
    """Words go through here. If this breaks down they come into no file (session.py has the same, and why); but the shell of a session that is started
    from here keeps what is usual on this machine."""
    limits, path = resource.getrlimit(resource.RLIMIT_CORE), "/proc/self/coredump_filter"
    usual = slurp(path)

    def set_to(soft, kinds):
        resource.setrlimit(resource.RLIMIT_CORE, (soft, limits[1]))
        with open(path, "wb") as f:
            f.write(kinds)
    set_to(1 if limits[1] else 0, b"0")
    system.before_start = lambda: set_to(limits[0], b"0x" + usual.strip())


def told(trouble):
    """A no in words."""
    error = trouble.args[0]
    if error.get("said") == "sandbox":
        return "This runs in a sandbox. Ask to run it outside."
    return {"gone": "That session is gone.", "no_folder": "There is no folder %s." % error["message"], "live": "It still runs."}.get(error["kind"]) or "%s." % (error["message"] or error["kind"]).rstrip(".")


try:
    no_dump()
except (OSError, ValueError):  # it is no matter of life and death
    pass
try:
    main(sys.argv[1:])
except Stop as trouble:
    sys.exit(str(trouble))
except No as trouble:
    sys.exit(told(trouble))
except NoAnswer as trouble:
    sys.exit("No answer: %s." % " ".join(map(str, trouble.args)))
except KeyboardInterrupt:
    sys.exit(130)
except BrokenPipeError:  # nobody reads it any more
    os._exit(1)
except OSError as trouble:
    sys.exit("This machine does not let it: %s" % ": ".join(str(each) for each in (trouble.strerror, trouble.filename) if each))
except Exception as trouble:  # a mistake in here. Its place is enough to find it, and what it was about is nobody's business
    at = trouble.__traceback__
    while at.tb_next:
        at = at.tb_next
    sys.exit("yorahm has a mistake and stops here: %s in %s, line %d" % (type(trouble).__name__, at.tb_frame.f_code.co_name, at.tb_lineno))
