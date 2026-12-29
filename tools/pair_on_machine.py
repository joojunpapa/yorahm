"""What tools/yorahm_pair.py asks of a machine, on the machine itself: `ssh <machine> python3 -` gets this file with the question in front of it, and the PC,
being one of them, gets the same without ssh. It tells what there is; what that means is decided on the PC (tools/pair_networks.py). The only file it ever
writes is ~/.ssh/authorized_keys.

A machine may have an old Python, so 3.6 has to do. Standard library only.
"""

import base64
import contextlib
import errno
import fcntl
import glob
import hashlib
import ipaddress
import json
import os
import pwd
import re
import socket
import subprocess
import threading
import time

MARK = "yorahm-pair: "   # a login shell may have said something of its own before
OURS = ("yorahm-", "sct-")   # how the comment of a phone's key begins, from the tool or from the app; the second before 0.3.0


def out(*command, **more):
    """What a program says; nothing when it is not there, or takes too long."""
    try:
        r = subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT if more.get("errors") else subprocess.DEVNULL,
                           timeout=10, universal_newlines=True)
    except (OSError, subprocess.SubprocessError):
        return ""
    return r.stdout


def json_of(text):
    """`ip` of a small system does not know -j and explains itself instead."""
    try:
        return json.loads(text)
    except ValueError:
        return []


# ── its addresses ────────────────────────────────────────────────────────────────────────────────────────────────
def look(ask):
    """ask: local = this is the PC; first = the first of its addresses in pair.json; others = hosts of the other machines; answers = try its own addresses."""
    links = json_of(out("ip", "-j", "-d", "addr"))
    came = [] if ask.get("local") else os.environ.get("SSH_CONNECTION", "").split()
    mine = [a["local"] for l in links for a in l.get("addr_info", []) if a.get("family") == "inet" and a.get("scope") == "global"]
    ends = local_ends(ask.get("others", []) + ["192.0.2.1"])   # nobody's address: the way to it is the way out
    outward = (ends.pop("192.0.2.1", None) or [None])[0]
    tailscale = [w for w in out("tailscale", "ip", "-4").split() if re.match(r"[0-9.]+$", w)]   # stopped, it says so in words
    mine = mine or list(dict.fromkeys(tailscale + [a for a in [outward] if a]))
    settings = {} if came else sshd_settings("/etc/ssh/sshd_config")
    port = int(came[3]) if len(came) == 4 else own_port(settings, mine if ask.get("answers") else [])
    if came:
        keys = scanned(came[2], port) or key_files({})
    else:
        keys = key_files(settings) or scanned(ask.get("first") or (mine or ["127.0.0.1"])[0], port)
    return {
        "user": pwd.getpwuid(os.getuid()).pw_name, "came": came, "port": port, "keys": keys,
        "links": links, "routes": json_of(out("ip", "-j", "route", "show", "table", "all")),
        "devices": [l["ifname"] for l in links if os.path.exists("/sys/class/net/%s/device" % l["ifname"])],
        "tailscale": tailscale, "outward": outward, "masks": {} if links else masks(), "sources": ends,
        # One after the other: sshd turns callers away when too many stand there without a login.
        "answers": {a: greets(a, port) for a in mine[:16]} if ask.get("answers") else {},
    }


def masks():
    """How long the network part of each address is, where there is no `ip`: a Mac writes netmask 0xfffffc00, Linux 255.255.252.0, a very small system Mask:."""
    found = {}
    for address, mask in re.findall(r"inet (?:addr:)?([\d.]+).*?(?:netmask |Mask:)(0x[0-9a-f]{8}\b|[\d.]+)", out("ifconfig")):
        with contextlib.suppress(ValueError):
            dots = ipaddress.ip_address(int(mask, 16) if mask.startswith("0x") else mask)
            found[str(ipaddress.ip_address(address))] = ipaddress.ip_network("0.0.0.0/%s" % dots).prefixlen
    return found


def local_ends(hosts):
    """From which of its addresses this machine would call each of these. Connecting a UDP socket only looks that up; nothing is sent."""
    found = {}

    def one(host):
        try:
            to = socket.getaddrinfo(host, 22, type=socket.SOCK_DGRAM)
        except (OSError, UnicodeError):
            return
        ends = []
        for family, kind, proto, _, address in to:
            with contextlib.suppress(OSError), socket.socket(family, kind, proto) as s:
                s.connect(address)
                ends.append(s.getsockname()[0])
        found[host] = list(dict.fromkeys(ends))
    side_by_side([lambda h=h: one(h) for h in hosts], 5)
    return dict(found)


def side_by_side(jobs, seconds):
    """A name server that does not answer keeps nobody waiting longer than that."""
    threads, end = [threading.Thread(target=j, daemon=True) for j in jobs], time.monotonic() + seconds
    for t in threads:
        t.start()
    for t in threads:
        t.join(max(0, end - time.monotonic()))


# ── its sshd ─────────────────────────────────────────────────────────────────────────────────────────────────────
def greets(address, port, seconds=3):
    try:
        with socket.create_connection((address, port), timeout=seconds) as s:
            return s.recv(4) == b"SSH-"
    except OSError:
        return False


def sshd_settings(path, depth=0):
    """What sshd_config and the files it includes say for everybody: the lines ahead of a Match. Nothing when it may not be read, as on Fedora."""
    said = {}
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            lines = f.read().splitlines()
    except OSError:
        return said
    for line in lines:
        words = line.split("#")[0].replace("=", " ", 1).split()
        if len(words) < 2:
            continue
        word = words[0].lower()
        if word == "match":
            break
        if word == "include" and depth < 5:
            for pattern in words[1:]:
                for name in sorted(glob.glob(os.path.join("/etc/ssh", pattern))):
                    for k, v in sshd_settings(name, depth + 1).items():
                        said.setdefault(k, []).extend(v)
        else:
            said.setdefault(word, []).append(words[1])
    return said


def own_port(settings, addresses):
    """The port in its settings, or the one that a caller is greeted at. The other programs that listen here are asked who they are only when nobody greets
    at the first, and only for a draft or a check: without addresses it is what the settings say."""
    ports = [int(p) for p in settings.get("port", []) if p.isdigit()] or [22]
    some = addresses[:4]
    for p in ports if some else []:
        if any(greets(a, p) for a in some):
            return p
    greeted = []
    side_by_side([lambda p=p: greeted.append(p) if any(greets(a, p, 1) for a in some) else None for p in (listening() if some else [])], 3)
    return min(greeted) if greeted else ports[0]


def listening():
    found = set()
    for name in ("/proc/net/tcp", "/proc/net/tcp6"):
        try:
            with open(name) as f:
                rows = [l.split() for l in f][1:]
        except OSError:
            continue
        found.update(int(r[1].rpartition(":")[2], 16) for r in rows if len(r) > 3 and r[3] == "0A")
    return sorted(found)[:64]


def key_files(settings):
    """Its public halves as they lie there. For the PC itself, where asking an address could reach a container that has the same port there."""
    names = settings.get("hostkey") or ["/etc/ssh/ssh_host_%s_key" % k for k in ("ed25519", "ecdsa", "rsa")]
    found = []
    for name in names:
        with contextlib.suppress(OSError, UnicodeDecodeError), open(name + ".pub", encoding="utf-8") as f:
            words = f.read().split()
            if len(words) >= 2:
                found.append(" ".join(words[:2]))
    return found


def scanned(address, port):
    said = out("ssh-keyscan", "-T", "5", "-p", str(port), "-t", "ed25519,ecdsa,rsa", address)
    return [l.split(" ", 1)[1] for l in said.splitlines() if " " in l and not l.startswith("#")]


def logins(ask):
    """The ways in that its sshd offers to somebody who has shown nothing yet."""
    said = out("ssh", "-F", "/dev/null", "-p", str(ask["port"]), "-o", "BatchMode=yes", "-o", "PreferredAuthentications=none", "-o", "ConnectTimeout=5",
               "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=/dev/null", "-o", "GlobalKnownHostsFile=/dev/null", "-o", "LogLevel=ERROR",
               "%s@%s" % (pwd.getpwuid(os.getuid()).pw_name, ask["address"]), "true", errors=True)
    m = re.search(r"Permission denied \(([^)]*)\)", said)
    return {"logins": m.group(1).split(",") if m else []}


# ── ~/.ssh/authorized_keys ───────────────────────────────────────────────────────────────────────────────────────
class Line(object):
    """A line with a key: options, which may have spaces inside quotes, then type, key and comment."""

    def __init__(self, text):
        self.text, self.options, self.type, self.key, self.comment = text, "", "", "", ""
        rest = text.strip()
        m = re.match(r'((?:[^\s"]|"(?:\\.|[^"\\])*")+)\s+(.*)', rest)
        if m and not rest.startswith("#"):
            if not self.is_type(m.group(1)):
                self.options, rest = m.groups()
            words = rest.split(None, 2)
            if len(words) >= 2 and self.is_type(words[0]):
                self.type, self.key, self.comment = words[0], words[1], words[2] if len(words) > 2 else ""

    @staticmethod
    def is_type(word):
        return re.match(r"(ssh|ecdsa|sk)-[\w@.-]+$", word) is not None

    @property
    def said(self):
        """Its options: name -> value, None for those without one."""
        return {n.lower(): v if q else None for n, q, v in re.findall(r'([A-Za-z0-9-]+)(="((?:\\.|[^"\\])*)")?(?:,|$)', self.options)}

    def looser(self, new):
        """Whether this one lets the key do something that [new] does not, or come from somewhere else."""
        mine, limits = self.said, new.said
        if "restrict" not in mine or any(back in mine for back in ("pty", "port-forwarding", "agent-forwarding", "x11-forwarding", "user-rc")):
            return True
        if limits.get("from") is None:
            return False
        among = limits["from"].split(",")
        # What begins with ! only takes away.
        return mine.get("from") is None or not all(p.startswith("!") or inside(p, among) for p in mine["from"].split(","))

    @property
    def ours(self):
        return self.comment.startswith(OURS)

    def told(self):
        try:
            blob = base64.b64decode(self.key)
        except ValueError:
            blob = b""
        shown = "SHA256:" + base64.b64encode(hashlib.sha256(blob).digest()).decode().rstrip("=")
        return {"text": self.text, "fingerprint": shown, "comment": self.comment, "options": self.options}


def inside(pattern, among):
    """Whether everybody who fits this entry of a from= fits one of those too. Names and stars are only compared by their letters."""
    try:
        net, others = ipaddress.ip_network(pattern), [ipaddress.ip_network(o) for o in among]
    except ValueError:
        return pattern in among
    return any(net.version == o.version and o.network_address <= net.network_address and net.broadcast_address <= o.broadcast_address for o in others)


def keys_file():
    return os.path.join(os.path.expanduser("~"), ".ssh", "authorized_keys")


def key_lines():
    try:
        with open(keys_file(), encoding="utf-8", errors="surrogateescape", newline="") as f:   # as it is, or [remove] does not find a line of it again
            return [Line(l) for l in f.read().split("\n")]
    except OSError as e:
        if isinstance(e, FileNotFoundError):
            return []
        raise


def change(edit, by_hand):
    """The whole file anew: a copy of the old one is kept, the new one is written beside it and takes its place in one step, so sshd never sees half a file,
    and then it is read again. A link stays a link. edit gets the lines and gives the ones there shall be. by_hand = what somebody would have to do himself
    where that is not possible: to write into the file it would have to be emptied first, and with a full disk just then nobody could log in any more."""
    path = keys_file()
    folder = os.path.dirname(path)
    if not os.path.isdir(folder):
        os.mkdir(folder, 0o700)
    lock = os.open(folder, os.O_RDONLY)
    try:
        fcntl.flock(lock, fcntl.LOCK_EX)   # two of the machines may be the same one
        real = os.path.realpath(path)
        for _ in range(5):
            before = read(real)
            lines = (before or b"").decode("utf-8", "surrogateescape").split("\n")
            after = "".join(l + "\n" for l in edit(lines[:-1] if lines[-1] == "" else lines)).encode("utf-8", "surrogateescape")
            if after == (before or b""):
                return
            kept = keep(path, before)
            try:
                done = replace(real, before, after)
            except OSError as e:
                if kept:
                    os.unlink(kept)
                if e.errno == errno.EBUSY:
                    raise OSError("%s is mounted by itself, so it can't be changed safely from here. Do it by hand where that file is kept: %s" % (path, by_hand))
                raise
            if done:
                break
            if kept:
                os.unlink(kept)
        else:
            raise OSError("something else keeps changing %s; nothing was done" % path)
        if read(real) != after:   # not put back: what stands there now somebody else has just written
            raise OSError("something else has changed %s at the same moment; look at it%s" % (path, ", the one from before is %s" % kept if kept else ""))
    finally:
        os.close(lock)


def replace(real, before, after):
    """False = it is not as it was [before] any more: whoever has changed it does not know of the lock."""
    new = real + ".yorahm.tmp"
    try:
        write(new, after)
        if read(real) == before:
            os.rename(new, real)
            return True
    except OSError:
        with contextlib.suppress(OSError):
            os.unlink(new)
        raise
    os.unlink(new)
    return False


def keep(path, before):
    """The copy, under a name with the time in it: a second change on the same day must not take the place of the first."""
    if before is None:
        return None
    first = "%s.bak.%s-yorahm-pair" % (path, time.strftime("%Y%m%d-%H%M%S"))
    for n in range(100):
        name = first + ("-%d" % n if n else "")
        try:
            write(name, before, os.O_EXCL)
            return name
        except FileExistsError:
            continue
    raise OSError("no free name for a copy of %s" % path)


def read(path):
    try:
        with open(path, "rb") as f:
            return f.read()
    except FileNotFoundError:
        return None


def write(path, content, more=os.O_TRUNC):
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | more, 0o600), "wb") as f:
        os.fchmod(f.fileno(), 0o600)
        f.write(content)
        f.flush()
        os.fsync(f.fileno())


def add(ask):
    """The phone's line, in place of older ones for the same key from the tool or from the app: sshd takes any line that fits, so one of those without from=
    would let the key in from anywhere. A line with this key that a person has named otherwise stays; it is told when it allows more than this one."""
    new = Line(ask["line"])
    change(lambda lines: [l for l in lines if not (Line(l).key == new.key and Line(l).ours)] + [ask["line"]], "add " + ask["line"])
    others = [l for l in key_lines() if l.key == new.key and l.text.strip() != new.text]
    return {"looser": [l.told() for l in others if l.looser(new)]}


def phones(ask):
    """Every phone's line; and whatever the person may have called them, those of the keys with these fingerprints."""
    told = [(l.ours, l.told()) for l in key_lines() if l.key]
    return {"phones": [t for ours, t in told if ours or t["fingerprint"] in ask.get("fingerprints", [])]}


def remove(ask):
    """gone = how many of them were there."""
    those, counts = set(ask["lines"]), []

    def without(lines):
        counts.append(sum(l in those for l in lines))
        return [l for l in lines if l not in those]
    change(without, "take out " + " and ".join(ask["lines"]))
    return {"gone": counts[-1]}


if globals().get("ASK"):
    os.environ["PATH"] = os.environ.get("PATH", "") + ":/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:/opt/homebrew/bin"
    os.environ["LC_ALL"] = "C"
    question = json.loads(globals()["ASK"])
    try:
        answer = {"look": look, "logins": logins, "add": add, "phones": phones, "remove": remove}[question["do"]](question)
    except (OSError, ValueError) as problem:
        answer = {"error": str(problem)}
    # On a line of its own, whatever stands there: many a login sets the terminal's title, which ends without one.
    print("\n" + MARK + json.dumps(answer), flush=True)
    os._exit(0)   # whoever still waits for a name server does not hold up the answer
