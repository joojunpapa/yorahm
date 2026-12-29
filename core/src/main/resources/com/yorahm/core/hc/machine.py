# What is on the machine: for the windows that start a session, the suggestions under the input box, and the settings.
#
#   mcps                                      MCP config files in ~/.claude (*mcp*.json), for the new-agent window
#   agents <b64 project|->                    personas for --agent: ~/.claude/agents/*.md, and the project's .claude/agents
#   files <b64 folder> <b64 query>            for @ in the input box (D24): up to 30 paths in the folder (git's list when it
#                                             is a repository, else a bounded walk) that hold <query>, best first
#   commands <b64 folder|->                   / names a session there can use besides the built-ins: skills and commands of
#                                             the enabled plugins (plugin:name), ~/.claude and the folder's .claude (D119)
#   usage                                     the weekly usage cache the status line writes (D29, same as hcl)
#   folders <b64 bases json|->                for the new-session window (D126): the folders this machine's sessions
#                                             work in, the base folders (given, else guessed from those) and the
#                                             folders under each, and the home folder
#   skill <status|install|remove> <b64 json|->
#                                             the app's own skills in ~/.claude/skills (D144·D159), given by name and text
import glob
import json
import os
import re
import subprocess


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


TEMP_ROOTS = ("/tmp/", "/var/tmp/", "/dev/shm/")  # test and scratch sessions, not places to start work in


def session_folders():
    """Where this machine's sessions work now, most used first — no setting needed, whatever the layout."""
    count = {}
    for t in tried(system.list)[0].get("terminals", []):
        cwd = t.get("cwd") if t["state"] == "live" else None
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


MODES.update({
    "mcps": lambda args: mcps(),
    "agents": lambda args: agents("" if args[1] == "-" else text(args[1])),
    "files": lambda args: files(text(args[1]), text(args[2])),
    "commands": lambda args: commands("" if args[1] == "-" else text(args[1])),
    "usage": lambda args: usage(),
    "folders": lambda args: folders(None if args[1] == "-" else json.loads(text(args[1]))),
    "skill": lambda args: skill(args[1], args[2]),
})
