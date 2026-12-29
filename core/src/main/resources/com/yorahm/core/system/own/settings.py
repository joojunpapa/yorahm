# Whether the settings that a folder has for agents are as they were. What an agent may start says command.py; but such a file in the folder can
# loosen the other agent as an option would, and an agent can often write one there without a question.
import glob
import os

# Which files, in the folder and in those over it. Of the home folder's own only what counts there alone: the rest is the person's for every folder, and
# her agents write it themselves, day by day.
SETTINGS = (".codex", ".claude/settings.json", ".claude/settings.local.json", ".claude/hooks", ".mcp.json", ".agents/*.json")
AT_HOME = (".claude/settings.local.json", ".mcp.json")
# Where Claude Code writes down what its person has allowed for good. It asks before it writes there for any other reason (seen 2026-12-25).
ANSWERS = ".claude/settings.local.json"


def changed_since(folder, ms, agent):
    """The first of them that has changed since then, None if none has; the asking [agent]'s own way to write down an answer is no change. Linux notes the time
    of each change itself, and nobody can set that back. From the folder up to the home folder, or to the top: where a project begins each agent sees in its
    own way."""
    at, home = os.path.realpath(folder), os.path.realpath(HOME)
    while True:
        for name in AT_HOME if at == home else SETTINGS:
            for path in glob.glob(os.path.join(glob.escape(at), name)) if agent != "claude" or name != ANSWERS else ():
                for each in [path] + [os.path.join(over, one) for over, folders, files in os.walk(path) for one in folders + files]:
                    try:
                        if max(os.lstat(each).st_ctime, os.stat(each).st_ctime) * 1000 >= ms:
                            return each
                    except OSError:  # a link to nothing, or gone in that moment
                        continue
        if at in (home, "/"):
            return None
        at = os.path.dirname(at)
