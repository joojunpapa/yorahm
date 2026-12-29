"""What a new setup needs before pairing, and what the machines say of themselves (D114, D180). For tools/yorahm_pair.py. Standard library only.

pair.json lists the person's machines: a name, a login, how this PC's ssh calls it, and the addresses the phone tries, in that order. --init drafts it from
this PC and the machines its hc knows, and never overwrites one that is there. --check looks at every machine the way the app will use it and says, for
anything missing, how to fix it; it only reads. Pairing itself asks the machines the same questions.

The machines answer for themselves (tools/pair_on_machine.py, sent over the PC's own ssh), so what this rests on is that ssh reaches the right one: it is
always called with StrictHostKeyChecking=yes, whatever the person's settings say, and the phone only ever gets a key that this PC knows the machine by.
"""

import base64
import concurrent.futures
import hashlib
import json
import os
import re
import select
import selectors
import shlex
import socket
import subprocess
import sys
import threading
import time
from pathlib import Path

import pair_networks as net
from pair_on_machine import MARK, greets

HC = '"$HOME/.local/bin/hc"'  # where the app looks for it (core HcCommands.HC)
OWN = 'python3 -I "$HOME/.yorahm/yorahm.py"'  # and where the app puts Yorahm's own session program (core OwnProgram). By python3, as the app does it: a home may allow no programs in it
# -T and RemoteCommand: for those whose settings open a terminal on that machine, or tmux in it. Nor do their forwardings belong here: a port that another
# ssh of theirs has taken already may end this one, and nobody over there needs their agent.
SSH = ["ssh", "-T", "-a", "-x", "-o", "ClearAllForwardings=yes", "-o", "RemoteCommand=none", "-o", "BatchMode=yes", "-o", "ConnectTimeout=5", "-o", "StrictHostKeyChecking=yes"]
MOST = 4 << 20   # bytes of what one call prints; a whole answer has some thousand
KEY_TYPES = ("ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "ssh-rsa")   # the app's (HostKey.TYPES), best first


class Trouble(Exception):
    """What is wrong, in words for the person."""


class Stranger(Trouble):
    """Whoever answers there is not the machine that this PC knows."""


# ── pair.json ────────────────────────────────────────────────────────────────────────────────────────────────────
class Config:
    """hosts = its entries, each with addresses as net.Address and ssh None for this PC itself; background; also = the networks of alsoFrom."""

    def __init__(self, text: str):
        try:
            said = json.loads(text)
        except ValueError as e:
            raise Trouble(f"it is no JSON: {e}") from None
        entries = said.get("hosts") if isinstance(said, dict) else None
        if not isinstance(entries, list) or not entries or not all(isinstance(e, dict) for e in entries):
            raise Trouble('it lists no machines: {"hosts": [{"name": …, "user": …, "addresses": […]}]}')
        self.hosts = [self._host(e) for e in entries]
        names = [h["name"] for h in self.hosts]
        twice = {n for n in names if names.count(n) > 1}
        if twice:
            raise Trouble(f"two machines are called {twice.pop()}")
        # D171: the machine it names for the background stream, or the first one when it names none or one it does not list. The phone does the same.
        self.background = said.get("backgroundHost") if said.get("backgroundHost") in names else names[0]
        try:
            self.also = net.also_from(said.get("alsoFrom", []))
        except ValueError as e:
            raise Trouble(str(e)) from None

    @staticmethod
    def _host(e: dict) -> dict:
        """The phone would refuse the whole list for one of these, at the very end of a pairing."""
        name, user, ssh = str(e.get("name", "")), str(e.get("user", "")), e.get("ssh") or None
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", name):
            raise Trouble(f'"{name}" is no name for a machine: letters, digits, dots, hyphens and underscores, as in hc')
        if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,31}", user):
            raise Trouble(f'{name}: "{user}" is no login' if user else f"{name}: its login is missing (user)")
        if ssh is not None and (not isinstance(ssh, str) or ssh.startswith("-")):
            raise Trouble(f"{name}: ssh is what `ssh` on this PC calls it")
        listed = e.get("addresses", [str(net.Address(str(e.get("address", "")), e.get("port", net.SSH_PORT)))])
        try:
            addresses = net.read(",".join(map(str, listed)) if isinstance(listed, list) else str(listed))
        except net.Unreadable as bad:
            raise Trouble(f'{name}: "{bad.part}" is no address; one looks like 192.168.0.10, desk.example.net or 192.168.0.10:2222' if bad.part
                          else f"{name}: one to {net.MOST} addresses") from None
        for a in addresses:
            if a.kind == net.LOOPBACK:
                raise Trouble(f"{name}: {a.host} is every machine's own name for itself, and the phone's as well")
        return {"name": name, "user": user, "ssh": ssh, "addresses": addresses}


# ── asking a machine ─────────────────────────────────────────────────────────────────────────────────────────────
def told(command: list[str], typed: str = "", seconds: float = 30) -> tuple[int, str, str]:
    """What it ends with and prints, to stdout and to stderr, once [typed] has gone in. No more than MOST of either: one endless line in one machine's .bashrc
    filled this PC's memory, and with it went the question to all the others."""
    until, left = time.monotonic() + seconds, typed.encode()
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as p, selectors.DefaultSelector() as pipes:
        said = {p.stdout: bytearray(), p.stderr: bytearray()}
        pipes.register(p.stdin, selectors.EVENT_WRITE)
        for pipe in said:
            pipes.register(pipe, selectors.EVENT_READ)
        try:
            while pipes.get_map():
                for pipe in [key.fileobj for key, _ in pipes.select(max(0.0, until - time.monotonic()))]:
                    if pipe is p.stdin:
                        try:
                            left = left[os.write(pipe.fileno(), left[:select.PIPE_BUF]):]
                        except BrokenPipeError:   # it has ended without listening, and says why elsewhere
                            left = b""
                        if not left:
                            pipes.unregister(pipe)
                            pipe.close()
                        continue
                    came = os.read(pipe.fileno(), 65536)
                    if not came:
                        pipes.unregister(pipe)
                    said[pipe] += came
                    if len(said[pipe]) > MOST:
                        raise Trouble("what it prints has no end; look at the login scripts there, .bashrc for one")
                if time.monotonic() > until:
                    raise subprocess.TimeoutExpired(command, seconds)
            code = p.wait(max(0.0, until - time.monotonic()))
        except subprocess.TimeoutExpired:
            raise Trouble(f"no answer within {seconds:.0f} s") from None
        finally:
            p.kill()   # nothing, once it has ended
    return code, *(bytes(said[pipe]).decode(errors="replace") for pipe in (p.stdout, p.stderr))


def ask(host: dict, question: dict, seconds: float = 30) -> dict:
    """What the machine says to it. host["ssh"] = None is this PC. Trouble says why there is no answer, to be read after the machine's name."""
    script = f"ASK = {json.dumps(json.dumps(question))}\n" + (Path(__file__).resolve().parent / "pair_on_machine.py").read_text(encoding="utf-8")
    alias = host.get("ssh")
    # -I: Python would look for its modules in the folder first where it is started. Here that can be any, and there it is the home folder.
    command = [*SSH, "--", alias, "python3 -I -"] if alias else [sys.executable, "-I", "-"]
    try:
        code, out, err = told(command, script, seconds)
    except OSError as e:
        raise Trouble(str(e)) from None
    # The last one: whatever a login's own scripts print stands before it.
    said = next((l[len(MARK):] for l in reversed(out.splitlines()) if l.startswith(MARK)), None)
    if said is None:
        if "Host key verification failed" in err:
            raise Stranger(f"this PC doesn't know its key, or knows another one: run `ssh {alias}` once and check the key, so that it is in known_hosts, "
                           "then run this again")
        if code == 127 or "python3" in err and "not found" in err:
            raise Trouble("python3 is missing there, and the app's helpers run with it")
        words = [plain(l) for l in err.splitlines() if l.strip()]
        raise Trouble((f"`ssh {alias}` doesn't work from here: " if alias and code == 255 else "") + (words[-1] if words else f"exit code {code}"))
    try:
        answer = json.loads(said)
    except (ValueError, RecursionError):
        raise Trouble("its answer can't be read") from None
    return checked(question, answer)


def checked(question: dict, answer) -> dict:
    """The answer when it has the shape that belongs to the question, else a Trouble of this one machine. Every answer comes through here: a machine may be in
    other hands — whoever has a lost phone can log in there —, and what it says must neither end the tool, which has the others to ask as well, nor go
    onto this terminal and into their key lines as it is."""
    if isinstance(answer, dict) and "error" in answer:
        raise Trouble(plain(str(answer["error"]), 2000))   # a line to add by hand may be in it, and has to be whole
    if not isinstance(answer, dict) or not _FITS[question["do"]](answer):
        raise Trouble("its answer makes no sense")
    return answer


def plain(text: str, most: int = 300) -> str:
    """Words of another machine for this terminal: one line, and no escape codes."""
    return "".join(c if c.isprintable() else "?" for c in text.strip())[:most]


def ssh_settings(target: str) -> dict:
    """What this PC's ssh makes of a name: hostname, port, user, and where it keeps the keys it knows."""
    try:
        out = subprocess.run(["ssh", "-G", "--", target], capture_output=True, text=True, timeout=10).stdout
    except (OSError, subprocess.TimeoutExpired):
        return {}
    return dict(line.split(" ", 1) for line in out.splitlines() if " " in line)


def known_keys(target: str, settings: dict) -> set[str]:
    """The keys that this PC knows the machine by. ssh-keygen reads hashed names as well."""
    host, port = settings.get("hostname", target), settings.get("port", "22")
    name = settings.get("hostkeyalias") or (host if port == "22" else f"[{host}]:{port}")
    found = set()
    for file in (settings.get("userknownhostsfile", "") + " " + settings.get("globalknownhostsfile", "")).split():
        try:
            out = subprocess.run(["ssh-keygen", "-F", name, "-f", str(Path(file).expanduser())], capture_output=True, text=True).stdout
        except OSError:
            break
        rows = [l.split() for l in out.splitlines() if l and not l.startswith(("#", "@"))]
        found |= {" ".join(r[1:3]) for r in rows if len(r) >= 3}
    return found


def look_up(name: str, seconds: float = 4) -> list[str]:
    """What this PC's name server says of it; nothing when it takes too long."""
    found: list[str] = []

    def one():
        try:
            found.extend(dict.fromkeys(a[4][0] for a in socket.getaddrinfo(name, 22, type=socket.SOCK_STREAM)))
        except (OSError, UnicodeError):
            pass
    t = threading.Thread(target=one, daemon=True)
    t.start()
    t.join(seconds)
    return list(found)


def _of_itself(said: dict) -> bool:
    """What a machine says of its addresses, its sshd and its keys."""
    try:
        shapes = {"came": list, "tailscale": list, "keys": list, "links": list, "routes": list, "devices": list, "sources": dict, "answers": dict, "masks": dict, "user": str, "port": int}
        if not all(isinstance(said[k], t) for k, t in shapes.items()) or not all(isinstance(v, list) for v in said["sources"].values()) \
                or not all(isinstance(r.get("dst", ""), str) for r in said["routes"]) or not all(isinstance(n, int) and 0 <= n <= 32 for n in said["masks"].values()):
            return False
        came, outward = said["came"], said["outward"]
        ips = [*came[::2], *said["tailscale"], *said["answers"], *([outward] if outward else [])]
        ips += [i for source in said["sources"].values() for i in source] + [a["local"] for l in said["links"] for a in l["addr_info"]]
        net.own_addresses(said), net.own_addresses(said, 6)
        return (len(came) in (0, 4) and all(p.isdigit() for p in came[1::2]) and 0 < said["port"] < 65536
                and all(net.ip(net.bare(i)) is not None for i in ips) and all(re.fullmatch(r"[\w@.-]+ [A-Za-z0-9+/=]+", k) for k in said["keys"]))
    except (KeyError, TypeError, ValueError, AttributeError):
        return False


def _key_lines(found) -> bool:
    return isinstance(found, list) and all(isinstance(l, dict) and all(isinstance(l.get(part), str) for part in ("text", "fingerprint", "comment", "options")) for l in found)


_FITS = {
    "look": _of_itself,
    "logins": lambda said: isinstance(said.get("logins"), list) and all(isinstance(way, str) for way in said["logins"]),
    "add": lambda said: _key_lines(said.get("looser")),
    "phones": lambda said: _key_lines(said.get("phones")),
    "remove": lambda said: isinstance(said.get("gone"), int),
}


def side_by_side(jobs: dict) -> dict:
    """What each gives, or the Trouble it ended in."""
    def one(job):
        try:
            return job()
        except Trouble as e:
            return e
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, len(jobs))) as pool:
        return dict(zip(jobs, pool.map(one, jobs.values())))


class Survey:
    """Every machine of a pair.json, asked at the same time. by = who asks: this file, or a test's own with the same four functions."""

    def __init__(self, hosts: list[dict], answers: bool = False, by=None):
        by = by or sys.modules[__name__]
        self.settings = {h["name"]: by.ssh_settings(h["ssh"]) for h in hosts if h["ssh"]}

        def look(h: dict) -> dict:
            return by.ask(h, {"do": "look", "local": not h["ssh"], "first": h["addresses"][0].host if h["addresses"] else None,
                              "others": [a.host for o in hosts if o is not h for a in o["addresses"]], "answers": answers and h["name"] != ""})
        jobs = {h["name"]: lambda h=h: look(h) for h in hosts}
        if all(h["ssh"] for h in hosts):   # this PC is none of them, and still it is the one that the phone calls
            jobs[""] = lambda: look({"name": "", "ssh": None, "addresses": []})
        names = [a.host for h in hosts for a in h["addresses"]] + [s.get("hostname", "") for s in self.settings.values()]
        looked = {("name", n): lambda n=n: by.look_up(n) for n in names if n and net.ip(n) is None}
        found = side_by_side({**jobs, **looked})
        self.names = {key[1]: [net.bare(i) for i in found[key]] for key in looked}
        self.said = {n: found[n] for n in jobs if not isinstance(found[n], Trouble)}
        self.trouble = {n: str(found[n]) for n in jobs if isinstance(found[n], Trouble)}
        self._strangers = [n for n in jobs if isinstance(found[n], Stranger)]
        # This PC's own addresses, and all those that the others may see it by: every machine has a 127.0.0.1, and many the same one for their containers.
        local = next((self.said[n] for n in ["", *(h["name"] for h in hosts if not h["ssh"])] if n in self.said), {})
        self.here, self.here6 = net.own_addresses(local), net.own_addresses(local, 6)
        devices = {o.device for o in self.here + self.here6}
        self._mine = {o.address for o in self.here} | {net.bare(a["local"]) for l in local.get("links") or [] if l["ifname"] in devices for a in l["addr_info"]}
        self.keys = {h["name"]: self._key(h, by.known_keys(h["ssh"], self.settings[h["name"]]) if h["ssh"] else None) for h in hosts}
        self.machines = [self._machine(h, self.said.get(h["name"])) for h in hosts]

    def _machine(self, h: dict, said: dict | None) -> net.Machine:
        if said is None:
            return net.Machine(h["name"], h["addresses"], None, self.names)
        return net.Machine(h["name"], h["addresses"], net.own_addresses(said), self.names, said["sources"], self._hidden(h, said))

    def _key(self, h: dict, known: set[str] | None) -> str | None:
        """The key that the phone will know it by: one that this PC knows as well, for nobody else has vouched for it. known = None: it is this PC."""
        said = self.said.get(h["name"])
        if h["name"] in self._strangers:
            return None
        shown = said["keys"] if said else []
        found = [k for k in shown or known or [] if (known is None or k in known) and k.split()[0] in KEY_TYPES]
        if said and not found:
            self.trouble[h["name"]] = "its SSH server shows no key — is one running here?" if known is None else \
                f"its SSH server has another key than this PC knows it by: run `ssh {h['ssh']}` once and check the key, then run this again"
        best = min((KEY_TYPES.index(k.split()[0]) for k in found), default=None)
        found = [k for k in found if KEY_TYPES.index(k.split()[0]) == best]
        if len(found) > 1 and not shown:
            # One is from before it was set up anew. With that one the phone would take it for a stranger's device.
            self.trouble[h["name"]] = f"{self.trouble.get(h['name'], 'it does not tell its key')}, and this PC knows two keys for it. Only the machine itself can say which one is " \
                                      "right: switch it on, or take the old line out of known_hosts, then run this again"
            return None
        return found[0] if found else None

    def ips(self, a: net.Address) -> list[str]:
        return [net.bare(a.host)] if net.ip(a.host) is not None else self.names.get(a.host, [])

    def dialled(self, h: dict) -> set[net.Address]:
        """Where this PC's ssh called it."""
        s = self.settings.get(h["name"], {})
        return {net.Address(i, int(s.get("port", 22))) for i in self.ips(net.Address(s.get("hostname", "")))}

    def forwarded(self, h: dict, said: dict) -> bool:
        """This PC called one address and sshd was called at another: a router, a container or a proxy in between passes the calls on. So the machine's own
        addresses are not where a phone finds it. Through a jump host nothing of the sort can be told."""
        s, called = self.settings.get(h["name"], {}), self.dialled(h)
        direct = s.get("proxyjump", "none") == "none" and s.get("proxycommand", "none") == "none"
        return bool(direct and called and len(said["came"]) == 4 and net.Address(net.bare(said["came"][2]), int(said["came"][3])) not in called)

    def _hidden(self, h: dict, said: dict) -> str | None:
        """What every caller looks like to its sshd, when whoever passes the calls on does it in its own name. A from= with networks would shut the phone out
        then. It only matters at an address that the phone will call as well."""
        listed = {net.Address(i, a.port) for a in h["addresses"] for i in self.ips(a)}
        on_cards = {a["local"] for l in said["links"] for a in l["addr_info"]}
        if on_cards and any(a.host in said["tailscale"] and a.host not in on_cards for a in listed):
            return "127.0.0.1"   # Tailscale without a network interface, as on some NAS: it takes the calls itself and makes them anew
        both = [a for a in self.dialled(h) & listed if a.kind != net.PUBLIC]
        caller = net.bare(said["came"][0]) if said["came"] else None
        return caller if both and self.forwarded(h, said) and caller not in self._mine else None


# ── --init ───────────────────────────────────────────────────────────────────────────────────────────────────────
def tailscale_devices() -> tuple[int | None, list]:
    """The person's number in Tailscale, and the devices it lists."""
    try:
        r = subprocess.run(["tailscale", "status", "--json"], capture_output=True, text=True, timeout=10)
        said = json.loads(r.stdout) if r.returncode == 0 else {}
    except (OSError, ValueError, subprocess.TimeoutExpired):
        said = {}
    return (said.get("Self") or {}).get("UserID"), list((said.get("Peer") or {}).values())


def tailnet_addresses(host: str, me: int | None, devices: list) -> list[str]:
    """The person's own devices of that name. The list also has devices of others, shared with this one, and those can be called the same (D188)."""
    name = host.lower().rstrip(".")
    found = []
    for d in devices:
        names = {str(d.get("HostName", "")).lower(), str(d.get("DNSName", "")).lower().rstrip(".")}
        names |= {n.split(".")[0] for n in names if n}
        if name in names and me is not None and d.get("UserID") == me and not d.get("ShareeNode"):
            found += [i for i in d.get("TailscaleIPs") or [] if "." in i][:1]
    return found


def hc_machines() -> list[dict]:
    r = subprocess.run(["sh", "-c", f"{HC} machine ls --json"], capture_output=True, text=True)
    return [m for m in _machines_in(r.stdout) if isinstance(m.get("target"), str)] if r.returncode == 0 else []


def _machines_in(said: str) -> list[dict]:
    """What `hc machine ls --json` lists; nothing when it says something else, or a login's own scripts have said something before it."""
    try:
        return [m for m in json.loads(said)["machines"] if isinstance(m["name"], str)]
    except (ValueError, KeyError, TypeError, RecursionError):
        return []


def draft(name: str, machines: list[dict], survey_of, devices) -> tuple[dict, list[str]]:
    """The pair.json to start from, and what the person has to look at. machines = what hc on this PC lists; survey_of(hosts) asks them; devices() = Tailscale."""
    hosts = [{"name": name, "ssh": None, "user": "", "addresses": []}] + [{"name": m["name"], "ssh": m["target"], "user": "", "addresses": []} for m in machines]
    survey, entries, notes = survey_of(hosts), [], []
    vpn, moving = [], []   # addresses that are worth a word for all machines together
    if not machines:
        notes.append("hc on this PC lists no other machines — add them with hc machine add, or write them in by hand")
    for h in hosts:
        said = survey.said.get(h["name"])
        settings = survey.settings.get(h["name"], {})
        if said:
            addresses, more = _worth(h, said, survey)
            notes += more
            own = {o.address: o for o in net.own_addresses(said)}
            vpn += [f"{a} ({h['name']})" for a in addresses if a.host in own and own[a.host].tunnel and a.kind == net.PRIVATE]
            moving += [f"{a} ({h['name']})" for a in addresses if a.host in own and own[a.host].changes and not own[a.host].tunnel]
        else:
            addresses = _guessed(settings.get("hostname", h["ssh"] or ""), int(settings.get("port", 22)), devices)
            notes.append(f"{h['name']}: {survey.trouble[h['name']]} — so look over its addresses and its user")
            if len(addresses) > 1:
                notes.append(f"{h['name']}: more than one of your devices in Tailscale is called that; leave the right address")
        user = plain(said["user"]) if said else settings.get("user", "")
        entries.append({"name": h["name"], "addresses": [str(a) for a in addresses], "user": user, **({"ssh": h["ssh"]} if h["ssh"] else {})})
    if vpn:
        notes.append(f"{', '.join(vpn)}: of a VPN. Take out what belongs to one that the phone is not in, for example a company's")
    if moving:
        notes.append(f"{', '.join(moving)}: given by the router (DHCP), and lost for the phone when it changes. Most routers can reserve it for the machine")
    always_on = [m["name"] for m in machines if m.get("keeps_running_after_logout")]
    background = always_on[0] if always_on else name
    notes.append(f"backgroundHost = {background}: it keeps the connection while the app is closed — pick one that is always on")
    return {"hosts": entries, "backgroundHost": background}, notes


def _worth(h: dict, said: dict, survey: Survey) -> tuple[list[net.Address], list[str]]:
    """The addresses for the draft, and what the person should know about them."""
    name, port, notes = h["name"], said["port"], []
    own = net.own_addresses(said)
    if survey.forwarded(h, said):   # what it has inside is nobody's way in, but for a VPN that it is in itself
        own = [o for o in own if o.tunnel]
        outside = sorted(survey.dialled(h))
    else:
        outside = []
    good = [net.Address(o.address, port) for o in own if o.kind in (net.VPN, net.PRIVATE) and not o.providers]
    good += [a for a in outside if a.kind in (net.VPN, net.PRIVATE) and a not in good]
    public = [net.Address(o.address, port) for o in own if o.kind == net.PUBLIC] + [a for a in outside if a.kind == net.PUBLIC]
    for o in own:
        if o.providers:
            notes.append(f"{name} also has {o.address}: it looks like Tailscale's, but is its internet provider's, so it is left out")
    if public and good:
        notes.append(f"{name} also has {net.show(public)}: add it only if the phone should come in from the internet; its key can then be used from anywhere")
    silent = [a for a in good if said["answers"].get(a.host) is False]
    if silent and len(silent) < len(good):
        good = [a for a in good if a not in silent]
        notes.append(f"{name}: its SSH server does not answer at {net.show(silent)}, so that is left out")
    found = good or public
    if not found:
        notes.append(f"{name}: no address found that a phone could reach — write it in")
    return found[:net.MOST], notes


def _guessed(hostname: str, port: int, devices) -> list[net.Address]:
    """For a machine that does not answer: where this PC's ssh would call it."""
    try:
        a = net.read(hostname)[0]._replace(port=port)
    except net.Unreadable:
        return []
    found = tailnet_addresses(hostname, *devices()) if net.ip(hostname) is None else []
    return [net.Address(i, port) for i in found] or [a]


# ── --check ──────────────────────────────────────────────────────────────────────────────────────────────────────
OK, MISSING, WARN, SAID = "✓", "✗", "!", "·"


def check_host(h: dict, config: Config, survey: Survey, lines: net.KeyLines, run, answers, passwords) -> list[tuple[str, str]]:
    """(mark, line) for each thing about one machine. run(host, command) -> (exit code, output); answers = the addresses at which an sshd greets this PC;
    passwords(host, said) -> whether its sshd takes them."""
    name = h["name"]
    if name in survey.trouble:
        return [(MISSING, survey.trouble[name])]
    said = survey.said[name]
    rows = _addresses(h, survey, said, next(m for m in survey.machines if m.name == name).own or [], answers)
    rows.append((OK, f"host key {fingerprint(survey.keys[name])}"))
    rows.append((SAID, f"a phone's key line there: {lines.options(name)}"))
    if name in lines.open:
        rows.append((WARN, f"{lines.open[name]}, so that line names no networks"))
        if passwords(h, said):
            rows.append((WARN, "its SSH server takes passwords, which anybody who can reach it may try — set PasswordAuthentication no and KbdInteractiveAuthentication no in sshd_config there"))
    rc, out = run(h, f"{HC} --version")
    has_hc = rc == 0
    if has_hc:
        rows.append((OK, _last(out)))
    else:   # since 0.3.0 a machine works without it
        rc, out = run(h, f"{OWN} --version")
        rows.append((OK, f"Yorahm's own session program {_last(out)}") if rc == 0 else
                    (WARN, "no program that keeps sessions yet — once paired, install Yorahm's own from the app's Settings, or herdr-core (https://herdr.dev/core/)"))
    rc, out = run(h, "python3 --version")
    rows.append((OK, _last(out)) if rc == 0 else (MISSING, "python3 is missing — the app's helpers run with it"))
    others = [o["name"] for o in config.hosts if o is not h]
    if name == config.background and not has_hc:
        if others:
            rows.append((WARN, f"without hc here you get no alerts from {', '.join(others)} while the app is closed"))
    elif name == config.background:
        rc, _ = run(h, "command -v jq")
        rows.append((OK, "jq") if rc == 0 else (MISSING, "jq is missing — the background machine filters events with it (apt install jq)"))
        rc, out = run(h, f"{HC} machine ls --json")
        listed = {m["name"] for m in _machines_in(out)} if rc == 0 else set()
        for other in others:
            rows.append((OK, f"hc here knows {other}") if other in listed else
                        (MISSING, f"hc here does not know {other} — on this machine: hc machine add {other} (the name must match pair.json)"))
    rc, _ = run(h, '"$SHELL" -lic "command -v claude" >/dev/null 2>&1')
    rows.append((OK, "Claude Code") if rc == 0 else (WARN, "Claude Code not found — the conversation view needs it"))
    return rows


def _last(said: str) -> str:
    """The last line, for this terminal: what a login's own scripts print stands before it."""
    return plain((said.strip().splitlines() or [""])[-1])


def _addresses(h: dict, survey: Survey, said: dict, own: list[net.Own], answers) -> list[tuple[str, str]]:
    rows = []
    for a in h["addresses"]:
        if a in answers:
            rows.append((OK, f"sshd answers on {a}"))
        elif any(said["answers"].get(i) and a.port == said["port"] for i in survey.ips(a)):
            rows.append((OK, f"sshd answers on {a}, as {h['name']} itself says; this PC does not get there"))
        elif a.kind in (net.PUBLIC, net.NAME):
            rows.append((WARN, f"nothing answers on {a} from here — many routers don't let you use that from inside, so try it with the phone on mobile data"))
        else:
            rows.append((MISSING, f"nothing answers on {a} — is it still an address of {h['name']}"
                                  f"{', is Tailscale up there,' if a.kind in (net.VPN, net.VPN_NAME) else ''} and is the SSH server running?"))
    listed = {i for a in h["addresses"] for i in survey.ips(a)}
    more = [] if survey.forwarded(h, said) else [o for o in own if o.address not in listed and o.kind in (net.VPN, net.PRIVATE) and not o.providers]
    if more:
        rows.append((SAID, f"also has {', '.join(str(net.Address(o.address, said['port'])) for o in more)} — add it to pair.json if the phone should try that too"))
    return rows


def fingerprint(key: str) -> str:
    """Of "type base64", as ssh-keygen -lf and the app show it."""
    blob = base64.b64decode(key.split()[1])
    return "SHA256:" + base64.b64encode(hashlib.sha256(blob).digest()).decode().rstrip("=")


def check(config: Config, survey: Survey, run, greets, passwords) -> tuple[bool, str]:
    asked: list[str] = []
    key_lines = net.KeyLines(survey.machines, config.also, yes=lambda q: bool(asked.append(q)))
    everywhere = side_by_side({a: lambda a=a: greets(a.host, a.port) for h in config.hosts for a in h["addresses"]})
    answers = {a for a, greeted in everywhere.items() if greeted is True}
    report, good = [], True
    for h in config.hosts:
        rows = check_host(h, config, survey, key_lines, run, answers, passwords)
        report.append(f"{h['name']} ({net.show(h['addresses'])})" + ("  — background" if h["name"] == config.background else ""))
        report += [f"  {mark} {text}" for mark, text in rows]
        good &= all(mark != MISSING for mark, _ in rows)
    report += [f"! {n}" for n in key_lines.notes]
    report += [f"! Pairing will ask: {q}" for q in asked]
    report.append("All set: run python3 tools/yorahm_pair.py and pair from the app." if good else "Fix the ✗ lines, then check again.")
    return good, "\n".join(report)


def run_on(host: dict, command: str) -> tuple[int, str]:
    """The command on that machine: over its ssh alias, or here when it has none (this PC)."""
    cmd = ["sh", "-c", command]
    if host.get("ssh"):
        cmd = [*SSH, "--", host["ssh"], "sh -c " + shlex.quote(command)]
    try:
        return told(cmd)[:2]
    except Trouble:   # as `timeout` says it
        return 124, ""


def takes_passwords(host: dict, said: dict) -> bool:
    """As far as the machine itself can tell: it asks its own sshd."""
    try:
        ways = ask(host, {"do": "logins", "address": said["came"][2] if said["came"] else host["addresses"][0].host, "port": said["port"]})["logins"]
    except Trouble:
        return False
    return "password" in ways or "keyboard-interactive" in ways
