# What keeps the sessions of a machine alive is a session system: hc, so far. This is what the helpers ask of any, and how it answers. An
# adapter knows one of them (hc.py): one class on [System], named after it and made without arguments for each call, and nothing else at the
# top level of its files, because several can go in one call. It is sent behind common.py and this file, and in front of the helpers, which
# know the agents and no system: theirs is [this_system]. (reply, True) is done:
#
#   here()                          version, running: whether it can be asked at all
#   list()                          terminals: the records of all its sessions, also of one with only a shell in it, of ended ones, and of one
#                                   that cannot be read, which is unknown then
#   get(id)                         one of them
#   read(id, lines)                 text: what stands on its terminal, and so many lines of what has gone off over it. Where the system can
#                                   tell, solid: the same without what is only suggested, a blank for each letter of that
#   keys(id, names, mark, still)    presses them: enter esc tab space backspace up down left right ctrl+u, or a letter
#   paste(id, text, mark, still)    types words as one paste, without Enter
#   quiet(id)                       waits until nobody types there
#   start(name, folder)             address: a new session, the person's shell in that folder
#   kill(id)                        ends it, and is done once its programs have ended
#   remove(id)                      one that has ended leaves the list
#   label(id, name, value)          keeps a word on it, None takes that away
#
# mark is what read has said of how the terminal stood then, where a system can tell whether it still stands so. still says, last of all and
# right before what is typed leaves, whether it may: what has to be looked up or opened for that is there by then.
#
# A record has address and state (live, finished), and as many of these as the system knows: name, cwd, title, rows, cols, parent, labels,
# foreground {name, pid, argv}: the program that gets the keys; status {app, state, kind, msg}: what an agent says of itself, null for a
# shell, and id where only a piece of its work says so; turn: which stop of it this is; status_ms, created_ms; records: the work of its that
# has a state of its own. Who is in front, and for how long what an agent has said counts, says programs.py for all systems. The states are
# [STATES], or unknown. What is left out nobody knows, null says that there is none: nothing is filled with a guess.
import re

STATES = ("idle", "working", "blocked", "done", "background", "error")
# Once an answer of Claude Code's is finished and something that it started runs on, it goes on reporting that it works, and this.
STILL = re.compile(r"\d+ .+ still running")
# What a terminal takes for something else than letters. In a paste an escape would end it, and a return be a key.
UNTYPED = re.compile("[\x00-\x08\x0b-\x1f\x7f-\x9f]")


class NoAnswer(Exception):
    """Nobody knows: the time is up, or what came back is none of the answers that are known. It is no value that one could take for a no,
    or for an empty list, by not looking: the phone keeps what it shows, and nothing is typed again. In front stands a word for the phone:
    timeout, output (no answer at all, or none that can be read), or what the system itself has called it."""
    pass  # the words over this stay at home, and a class has to have something in it


def no(kind, message="", **more):
    """The system has answered, and this is why not: gone (there is no such session, or it has ended and must not have) · changed (it stands
    otherwise than it was looked at) · busy (somebody goes on typing there) · live (it has not ended) · exists · no_folder · not_here ·
    not_running · cannot ([message] says why). [said]: what the system itself calls it. The phone goes by that until it has sentences for
    these words."""
    return {"error": dict(more, kind=kind, message=message)}, False


class System:
    """What an adapter need not have of its own."""
    name = letter = ""  # as it is called, and what its ids begin with
    # What it can do beyond here, list and get: read, type (keys, paste, quiet), start, kill, remove, label. No more is asked of it. relay: it
    # has sessions of other machines too.
    can = []
    tested = ()  # the versions of the system that the adapter was tested with. It goes on with others, by the rules above
    LOOK, TYPE, END = 5, 20, 30  # so many seconds a call may take: one that only looks, one that types, one that starts or ends something

    def quiet(self, id):
        return {}, True


def reported(status):
    """What an agent has reported of itself, as a record has it."""
    state = status.get("state")
    if state == "working" and STILL.fullmatch(status.get("msg") or ""):
        state = "background"
    return dict(status, state=state if state in STATES else "unknown")


def typable(text):
    """The letters, tabs and line ends of [text]."""
    return UNTYPED.sub("", text.replace("\r\n", "\n").replace("\r", "\n"))


def this_system(kind=System):
    """The one whose adapter was sent along, made: its class is the last of those that make each other larger."""
    larger = kind.__subclasses__()
    return this_system(larger[-1]) if larger else kind()
