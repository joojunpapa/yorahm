# What Linux tells of the programs that run, and by that who is in front of a terminal: the program that gets what is typed there. For every
# session system that is
#
# - the agent, whoever has started it. Linux puts a group of processes in front, and the one that leads it may only wait for another: a person's
#   script, npm's launcher in node. With no agent in there it is the one that leads or, once that has ended, the first that is left: in
#   「ps aux | less」 less gets the keys.
# - not an agent that another program there has at work: one that does not read the terminal, or whose answers go into a pipe. A file or a pipe
#   for its input does not say so by itself: Claude Code opens the terminal on its own then. Nor does a file for its output: Antigravity writes a
#   log there, and draws (seen 2026-12-24). One that hides what it has open, as every Codex with a secret from its terminal (codex_home.py), is
#   told by whether it has reported a state there. One that only prints an answer on the terminal cannot be told apart.
# - of two agents the one that began first: it has started the other.
# - where an agent has a terminal of its own inside of another program (sudo, script, docker exec, ssh -t), that program. Nobody sees from here
#   who is in there, but what the agent reports of itself comes through, and says that there is one ([agent_of]).
#
# What an agent has reported counts for as long as somebody is in front who can have said it. A shell cannot: where one waits for a command the
# agent has ended. But it leads as well while its script has the agent in another terminal, and then it matters who else is there ([still_there]).
import os
import re
import time

# The agents by the name of their program, and what each calls itself where it reports its state. And the shells: in front of a terminal one
# of these waits for a command, or runs a script.
AGENTS = {"claude": "claude-code", "codex": "codex", "agy": "antigravity"}
SHELLS = {"bash", "zsh", "fish", "sh", "dash", "ksh"}


def slurp(path):
    """A file of the system's, empty where it cannot be read."""
    try:
        with open(path, "rb") as f:
            return f.read()
    except OSError:
        return b""


def process_env(pid):
    """The variables a program was started with. PermissionError where it hides them."""
    with open("/proc/%s/environ" % pid, "rb") as f:
        return dict(os.fsdecode(entry).split("=", 1) for entry in f.read().split(b"\0") if b"=" in entry)


def stat_of(pid):
    """(its name, its parent, its group, the group in front on its terminal, when it began) of a process, as the system tells everyone.
    None for one that has ended, also while nobody has asked yet how it did."""
    name, _, rest = os.fsdecode(slurp("/proc/%s/stat" % pid)).partition("(")[2].rpartition(")")
    rest = rest.split()
    return (name, rest[1], rest[2], rest[5], rest[19]) if len(rest) > 19 and rest[0] != "Z" else None


def group_of(leader):
    """The processes of one group by their numbers, each as [stat_of] has it. What stands in front of a terminal is such a group."""
    found = {}
    for each in map(int, filter(str.isdigit, os.listdir("/proc"))):
        try:
            if os.getpgid(each) == leader:
                found[each] = stat_of(each)
        except OSError:  # it ended in that moment
            continue
    return {each: stat for each, stat in found.items() if stat}


def front_of(pid):
    """(who leads the group in front of the terminal of process [pid], all that are in it)."""
    front = int((stat_of(pid) or "0000")[3])
    return front, group_of(front) if front > 0 else {}


def files_of(pid):
    """What a program has open, a line for each: its number for it, and what it is. None where it hides that, or is another user's, as sudo is."""
    lines = ""
    try:
        for each in os.listdir("/proc/%s/fd" % pid):
            try:
                lines += "%s %s\n" % (each, os.readlink("/proc/%s/fd/%s" % (pid, each)))
            except FileNotFoundError:  # closed in that moment
                continue
    except PermissionError:
        return None
    except OSError:  # it has ended
        pass
    return lines


def reads_keys(has):
    """One that has this open reads a terminal."""
    return re.search(r"^0 /dev/(pts/|tty)|^\d+ /dev/tty$", has, re.M)


def in_front(pid, said=None):
    """The program in front of the terminal of process [pid], as hc's record has it, None where that is not to be seen. [said]: by which name an
    agent has reported a state there, "" if none has, None if that is not known. hc itself names the one that leads, up to half a second late,
    and (0.1.23) none that hides itself."""
    front, group = front_of(pid)

    def under(each):
        """How many of them stand over it. When it began the system tells to a hundredth of a second, and numbers begin anew at some point:
        of two that began together the one is the first that has started the other."""
        return 1 + under(int(group[each][1])) if int(group[each][1]) in group else 0

    def at_work(each):
        """Another program there has it at work."""
        has = files_of(each)
        if has is None:
            return said not in (None, AGENTS[group[each][0]])
        return not reads_keys(has) or re.search("^1 (pipe|socket):", has, re.M)
    there = [each for each in group if group[each][0] not in AGENTS or not at_work(each)]
    agents = [each for each in there if group[each][0] in AGENTS]
    program = min(agents or ([front] if front in group else there), key=lambda each: (int(group[each][4]), under(each)), default=None)
    if program is None:
        return None
    argv = os.fsdecode(slurp("/proc/%s/cmdline" % program)).split("\0")[:-1]
    return {"pid": program, "name": group[program][0], "argv": argv}


def still_there(pid, ms):
    """A shell leads in front of the terminal of process [pid], and an agent has reported something there: whether somebody is there beside that
    shell who can have said it. That is one who was there at [ms], by when it was said: what a script goes on with after its agent was not. And
    whoever may bring it from elsewhere, over a connection or from a terminal that it has made, or hides whether it does. For [ms] can be only
    since when it is so, as with hc, and an agent that the script has started anew says the same again. Where nobody knows when, whoever is there
    can have said it."""
    # By this clock (CLOCK_BOOTTIME) Linux says in which hundredth of a second a program began. A container has another one in /proc/uptime (lxcfs).
    booted = time.time() - time.clock_gettime(7)
    for each, stat in front_of(pid)[1].items():
        has = "" if stat[0] in SHELLS else files_of(each)
        if has is None or reads_keys(has) and (ms is None or booted + (int(stat[4]) + 1) / 100 <= ms / 1000 or re.search(" socket:|/ptmx$", has, re.M)):
            return True
    return False


def agent_of(now):
    """Which agent runs in a terminal by the record of that, claude, codex or agy; None for any other program. It is the one in front, and where
    that is none of them who has reported a state there: a record has no state of one that has ended."""
    front, app = (now.get("foreground") or {}).get("name"), (now.get("status") or {}).get("app")
    return front if front in AGENTS else next((name for name, its in AGENTS.items() if its == app), None)
