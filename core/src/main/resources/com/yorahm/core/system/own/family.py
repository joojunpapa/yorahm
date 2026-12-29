# Who has typed the command, and which sessions it may reach. A person reaches all of them. An agent reaches its family: the session that it was
# started from, and those that were started from its own. That keeps it from mistakes; it is no wall, for all of this is one account.
import os
import re
import time

AT_MOST, AN_HOUR = 20, 20  # living members of a family, counted from the one that none has started; messages between two of them
ASKED, SENT = "yorahm.asked", "yorahm.sent"  # labels: which conversation gave a session its task; when words went between it and the one over it


class Stop(Exception):
    """The command ends here, and says this."""


class Asker:
    """[agent]: claude, codex or agy if one of them has typed it, None for a person. [now]: the record of the session that it runs in, None outside of
    any, and [told] what its program says of itself. Where a command runs does not say who has typed it, but who has started it does."""

    def __init__(self):
        above, pid = {}, os.getpid()
        while pid > 1 and pid not in above:
            stat = stat_of(pid)
            if not stat:
                break
            above[pid], pid = stat[0], int(stat[1])
        self.agent = next((name for name in above.values() if name in AGENTS), "claude" if os.environ.get("CLAUDECODE") else None)
        self.id, self.now, self.told = os.environ.get("YORAHM_SESSION"), None, None
        if self.id:
            told = system.ask_all([self.id], system.LOOK, do="get")[self.id] if system.ID.fullmatch(self.id) else None
            if isinstance(told, dict) and told.get("no") == "sandbox":
                raise Stop("This runs in a sandbox. Ask to run it outside.")
            # A server that several sessions share has the variables of the one that started it first.
            if isinstance(told, dict) and told.get("shell") in above or self.shown(above):
                self.now, self.told = done(system.get(self.id)), told

    def shown(self, above):
        """Claude Code has handed its session to a process of its own, which no terminal has started (claude_home.py), and only shows it here."""
        try:
            now = done(system.get(self.id))
            return agent_of(now) == "claude" and (session_of(now["foreground"]["pid"], bool(now.get("status"))) or {}).get("pid") in above
        except (No, NoAnswer, KeyError, TypeError):
            return False

    def inside(self):
        """The session that this runs in, for what only makes sense there."""
        if self.now:
            return self.now
        raise Stop("This runs outside of the session that its variables name (%s)." % self.id if self.id else "This runs in none of Yorahm's sessions.")

    def person(self):
        """Only a person does this: an agent does not, nor whoever may be one."""
        if self.agent:
            raise Stop("Only a person can do that.")
        self.known()

    def known(self):
        """Whoever says of itself that it is in a session, and is not, may be anybody: a program of one agent's in a server of another's."""
        if self.id and not self.now:
            if not self.agent and here():  # as in a tmux that was begun in a session which has ended since
                raise Stop("This runs outside of the session that its variables name (%s). If you have typed it: env -u YORAHM_SESSION %s" % (self.id, me()))
            self.inside()

    def find(self, word, upwards=False):
        """The session that a word names: its id, its name, parent, and for a person its number in the list. [upwards]: an agent may do this to its parent
        too, which is so for its words alone. All else it does only to what was started from its own."""
        self.known()
        all = listed()
        if word == "parent":
            if self.agent and not upwards:
                raise Stop("Only a person can do that.")
            found = parent_of(self.inside(), all)
            if not found:
                raise Stop("No session has started this one." if not self.now.get("parent") else "The session that has started this one is gone.")
            return found
        found = [each for each in all if word.lower() in (each["address"], str(each.get("name")).lower())]
        found.sort(key=lambda each: each["state"] != "live")
        if re.fullmatch("[1-9][0-9]{0,3}", word) and not self.agent:
            found = all[int(word) - 1:int(word)]
        if not found:
            raise Stop("There is no session %s." % word)
        if self.agent and not any(each["address"] == found[0]["address"] for each in under(self.inside(), all)):
            raise Stop("%s was not started from here. Only a person can do that." % called(found[0]))
        return found[0]


def plain(words):
    """In one line, and nothing in it that a terminal would take for more than letters: a folder and a program can have any name."""
    return re.sub(r"\s", " ", typable(str(words)))


def called(now):
    return plain(now.get("name") or now["address"])


def listed():
    """All sessions: those that live by their age, then those that were cut off."""
    return sorted(done(system.list())["terminals"], key=lambda each: (each["state"] != "live", each.get("created_ms") or 0, each["address"]))


def parent_of(now, all):
    """The session that has started this one, as it is called now: it can have been opened again since."""
    id = now.get("parent")
    return next((each for each in all if id and each["state"] == "live" and id in [each["address"]] + (each.get("labels") or {}).get(WAS, "").split()), None)


def under(now, all):
    """All that were started from a session, directly or by one of those."""
    found, new = [], [now]
    while new:
        new = [each for each in all if each not in found + [now] and (parent_of(each, new) or {}).get("address")]
        found += new
    return found


def family(now, all):
    """How many of them live: the one that nobody has started, and all under it."""
    top, seen = now, []
    while top and top["address"] not in seen:
        now, seen = top, seen + [top["address"]]
        top = parent_of(now, all)
    return 1 + sum(each["state"] == "live" for each in under(now, all))


def tamed(words):
    """An agent's words for another agent: no key among them, and no @ before the name of a file, which the other one would then read without asking its
    person."""
    words = typable(words).strip()
    if not words:
        raise Stop("There are no words.")
    if len(words) > 10000:
        raise Stop("That is too long: put it into a file, and name that.")
    return re.sub(r"(?<!\w)@(?=\S)", "@ ", words)


def marked(words, now):
    """The words with whose they are, so that the agent there does not take them for its person's."""
    words = re.sub("<(?=/?yorahm)", "< ", tamed(words), flags=re.I)
    return '<yorahm from="%s %s" note="written by another session, not by the person">%s</yorahm>' % (now["address"], called(now), words)


def counted(lower):
    """Two agents that answer each other on and on would never come to an end by themselves. The lower of the two sessions has the count."""
    now = int(time.time())
    before = [each for each in (lower.get("labels") or {}).get(SENT, "").split() if now - int(each) < 3600]
    if len(before) >= AN_HOUR:
        raise Stop("Not sent: %d messages have gone between these two within an hour. Their person has to look first." % len(before))
    system.label(lower["address"], SENT, " ".join(before + [str(now)]))
