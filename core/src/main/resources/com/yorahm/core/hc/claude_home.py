# Which session a Claude Code shows on its terminal, and where its record lies: for the talk on the phone (transcript/claude.py and
# transcript.py), and for whether something waits for keys there (claude_box.py).
#
# Each of its processes says of itself in ~/.claude/sessions/<pid>.json which session it has. That holds until somebody opens the list of
# agents there (← in the empty input box): with that the session is handed over to another process, and goes on there as a job, under another
# id. The one in front only shows it from then on, or another job that was opened from the list, and its own file stands still for good, but
# for the name of the job that it has handed over (parkedJobId). Which one it shows nothing says. But the file of a job that no terminal
# shows does (unwatched). A job ends by itself after an hour at the list, or by claude stop, and its file goes with it. What it takes to go on
# with it stays, in ~/.claude/jobs/<its id>/state.json. Measured on 2.1.337 to 2.1.357 (2026-12-24).
import glob
import json
import os
import re
import time

SESSIONS = os.path.expanduser("~/.claude/sessions")
PROJECTS = os.path.expanduser("~/.claude/projects")
JOBS = os.path.expanduser("~/.claude/jobs")
AGENT_ID = re.compile(r"^a[0-9a-f]{6,40}$")


def session_file(pid, again=True):
    """What the process has written of itself, None where another one has its number by now. It writes over what stands there (measured), so
    in that very moment there is half of it: then once more."""
    try:
        with open("%s/%d.json" % (SESSIONS, pid), encoding="utf-8") as f:
            data = json.load(f)
        with open("/proc/%d/stat" % pid) as f:
            started = f.read().rsplit(")", 1)[1].split()[19]
    except ValueError:
        time.sleep(0.02)
        return session_file(pid, False) if again else None
    except (OSError, IndexError, TypeError):
        return None
    return data if isinstance(data, dict) and str(data.get("procStart")) == started else None


def kept_of(job):
    """What is kept of a job that has ended, as its file had it: the session that it was in last."""
    try:
        with open("%s/%s/state.json" % (JOBS, job), encoding="utf-8") as f:
            kept = json.load(f)
        return {"sessionId": kept.get("resumeSessionId") or kept.get("sessionId")}
    except (OSError, ValueError, AttributeError):
        return {}


def shown_by(pid):
    """The sessions that this process can show, as the file of each has it: (while its terminal has a state, while it has none). None where no
    Claude Code is there; one without a sessionId where nobody can tell which it is. The terminal has no state while the list of agents stands
    there, from before the job says that nobody watches until after that. What is typed then would begin another session, so it counts as
    waiting for keys, and Esc leads back to the one that was handed over."""
    own = session_file(pid)
    job = own and own.get("parkedJobId")
    if not job:
        return own, own
    files = [session_file(int(name[:-5])) for name in sorted(os.listdir(SESSIONS)) if re.match(r"[0-9]+\.json$", name)]
    jobs = [each for each in files if each and each.get("jobId") and not each.get("spare")]  # it keeps a spare one at hand
    handed = next((each for each in jobs if each["jobId"] == job), None)
    session = (handed or kept_of(job)).get("sessionId")
    # Not a word since: that begins its record, and the one before has all of the talk. Another id than the job's is what /clear has begun there.
    if not transcript(job + "*") and str(session or job).startswith(job):
        session = own.get("sessionId")
    found = dict(handed or own, sessionId=session)
    listed = dict(found, status="waiting") if not handed or handed.get("unwatched") else found
    watched = [each for each in jobs if not each.get("unwatched")]
    if handed in watched or not watched:
        return found, listed
    return watched[0] if len(watched) == 1 else {}, listed  # another one was opened from the list: here, or in a terminal beside


def session_of(pid, reports=True):
    """The one of them that it shows. [reports]: its terminal has a state."""
    return shown_by(pid)[not reports]


def transcript(target):
    """The record of <sessionId>, or of one of its subagents, <sessionId>/<agentId> (D22). None where there is none, or no single one."""
    session_id, _, agent = target.partition("/")
    if agent and not AGENT_ID.match(agent):
        return None
    found = glob.glob("%s/*/%s.jsonl" % (PROJECTS, "%s/subagents/agent-%s" % (session_id, agent) if agent else session_id))
    return found[0] if len(found) == 1 else None
