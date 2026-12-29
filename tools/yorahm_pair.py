#!/usr/bin/env python3
"""Pair the phone with the machines (D94 A, D180): six digits typed into the app, then two digits compared on both screens.

Run on the PC:  python3 tools/yorahm_pair.py           (reads ~/.config/yorahm/pair.json — machines, outside the repo)
                python3 tools/yorahm_pair.py --dry-run  (does everything except touching authorized_keys)
                python3 tools/yorahm_pair.py --init     (drafts pair.json from this PC and the machines its hc knows; never overwrites)
                python3 tools/yorahm_pair.py --check    (is every machine ready? reads only)
                python3 tools/yorahm_pair.py --forget   (which phones may log in; with a phone's name or fingerprint: takes its key from every machine in pair.json)

1. Every machine is asked for its own addresses and its host key (tools/pair_setup.py). From that comes from where the phone may log in
   (tools/pair_networks.py): with Tailscale addresses only, from="100.64.0.0/10" as ever.
2. A 6-digit code is shown, and this PC listens for 2 minutes on its own addresses, never on a public one unless told to. One pairing, three tries.
3. Phone and PC show each other that they know the code, without giving it away to anybody on the way (tools/pair_exchange.py). Only then does the phone
   say its name and its key.
4. Both screens show the same 2-digit number. The person confirms here.
5. Each machine's ~/.ssh/authorized_keys is copied, and the phone's line takes the place of an older one. restrict leaves it commands and SFTP, no
   forwarding and no pty; from= names the networks it may come from. Then the phone gets the list of machines with their keys.

A phone's key still runs commands: for a lost phone, --forget. Standard library only.
"""

import sys

if sys.version_info < (3, 10):   # ahead of the other files, which an older one cannot even read
    print("Python 3.10 or later is needed on the PC", file=sys.stderr)
    sys.exit(2)

import argparse
import base64
import errno
import json
import os
import re
import select
import socket
import termios
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pair_exchange as exchange  # noqa: E402
import pair_networks as net  # noqa: E402
import pair_setup as setup  # noqa: E402

PORT = 47622
ANSWER_SEC = 120
CONFIG = Path.home() / ".config/yorahm/pair.json"
# D249: where it was until 0.2.1 (the tool was sct_pair.py) — still read when the new one is not there.
OLD_CONFIG = Path.home() / ".config/sct/pair.json"


def config_file() -> Path:
    return OLD_CONFIG if not CONFIG.exists() and OLD_CONFIG.exists() else CONFIG


def config() -> setup.Config:
    if not config_file().is_file():
        raise setup.Trouble(f"{CONFIG} is missing — draft it with: python3 tools/yorahm_pair.py --init")
    try:
        return setup.Config(config_file().read_text(encoding="utf-8"))
    except setup.Trouble as e:
        raise setup.Trouble(f"{config_file()}: {e}") from None


# ── the person ───────────────────────────────────────────────────────────────────────────────────────────────────
YES, NO = ("y", "yes", "ㅛ"), ("n", "no", "ㅜ")   # with the keys of a Korean keyboard, whichever way it is switched


def yes(question: str, seconds: float | None = None, phone: exchange.Caller | None = None) -> bool | None:
    """The person's answer, from this terminal and nowhere else. What was typed before the question stood there does not count: a second y at an earlier
    one would say that two numbers are the same which nobody has seen. None = no answer in time, or the phone has hung up."""
    here = sys.stdin.fileno()
    end = None if seconds is None else time.monotonic() + seconds
    termios.tcflush(here, termios.TCIFLUSH)
    print(question, "(y/n) ", end="", flush=True)
    while True:
        patience = None if end is None else max(0.0, end - time.monotonic())
        ready = select.select([here, phone] if phone else [here], [], [], patience)[0]
        if not ready or phone in ready and phone.gone():
            print()
            return None
        if here in ready:
            typed = os.read(here, 1024)
            word = typed.decode(errors="replace").strip().lower()
            if word in YES or word in NO or not typed:
                return word in YES
            print("y or n? ", end="", flush=True)


def terminal(why: str) -> None:
    if not sys.stdin.isatty():
        raise setup.Trouble(f"This {why}, so it has to run in a terminal of your own.")


def listed(names: list[str]) -> str:
    return names[0] if len(names) == 1 else ", ".join(names[:-1]) + " and " + names[-1]


# ── before the code ──────────────────────────────────────────────────────────────────────────────────────────────
def asked(hosts: list[dict], answers: bool = False) -> setup.Survey:
    """As a rule within a second. A machine that is off takes a while to be missed, and then the person should know what for."""
    slow = threading.Timer(2, lambda: print("Asking the machines for their addresses…", flush=True))
    slow.start()
    try:
        return setup.Survey(hosts, answers)
    finally:
        slow.cancel()


def usable(survey: setup.Survey, c: setup.Config) -> bool:
    """Whether there is a list of machines to give to a phone. One that is off now does not hold up the others: this PC knows its key."""
    for h in c.hosts:
        name, why, said = h["name"], survey.trouble.get(h["name"]), survey.said.get(h["name"])
        if why:
            print(f"{name}: {why}" + (". The phone will know it, but can't be registered there now." if survey.keys[name] else ""))
        elif not survey.forwarded(h, said):
            has = [o.address for o in net.own_addresses(said)]
            for a in h["addresses"]:
                if a.kind in (net.VPN, net.PRIVATE) and "." in a.host and a.host not in has + said["tailscale"]:
                    print(f"{name}: {a} in pair.json is not one of its addresses now; it has {listed(has) if has else 'none'}.")
    return all(survey.keys[h["name"]] for h in c.hosts)


def agreed(lines: net.KeyLines, survey: setup.Survey, c: setup.Config) -> bool:
    """A machine whose key line can name no networks is a way in for whoever gets hold of the phone's key, from anywhere, and on to the others."""
    for n in lines.notes:
        print(n)
    for h in c.hosts:
        name, why, said = h["name"], lines.open.get(h["name"]), survey.said.get(h["name"])
        if not why:
            continue
        others = [o["name"] for o in c.hosts if o is not h]
        print(f"{why}. So its key line can't say where this phone may come from: whoever gets hold of the phone's key could use it from anywhere"
              + (f", and go on from {name} to {listed(others)}." if others else "."))
        if said and setup.takes_passwords(h, said):
            print(f"Its SSH server takes passwords too, and anybody who can reach it may try some. Set PasswordAuthentication no and KbdInteractiveAuthentication no in sshd_config on {name} first.")
        if not yes("Go on?"):
            print("Nothing was done. Without that address in pair.json the limit stays.")
            return False
    return True


def where(survey: setup.Survey, c: setup.Config) -> list[str]:
    """This PC's own addresses at which the phone will find it later too. One that nobody lists would only be another door for these two minutes."""
    own, own6 = ([o for o in some if o.kind in (net.VPN, net.PRIVATE) and not o.providers] for some in (survey.here, survey.here6))
    mine = [a for h in c.hosts if not h["ssh"] for a in h["addresses"]]
    ips = [i for a in mine for i in survey.ips(a)]
    found = [o.address for o in own + own6 if net.bare(o.address) in ips]
    if found:
        return found
    if mine and all(a.kind in (net.VPN, net.PRIVATE) for a in mine):
        has = " — is Tailscale up here?" if any(a.kind == net.VPN for a in mine) else f"; it has {listed([o.address for o in own]) if own else 'none'}."
        raise setup.Trouble(f"{net.show(mine)} in pair.json is not an address of this PC now{has} (Another address to listen on: --listen.)")
    kinds = {net.kind(i) for h in c.hosts for a in h["addresses"] for i in survey.ips(a)}
    return [o.address for o in own if o.kind in kinds] or [o.address for o in own]


def called(addresses: list[str], survey: setup.Survey) -> str:
    """For the person who types one of them. Where there is a choice, what it depends on."""
    tunnel = {o.address: o.tunnel for o in survey.here + survey.here6}
    if len(addresses) == 1 or len({tunnel.get(a) for a in addresses}) == 1:
        return " or ".join(addresses)
    return " or ".join(a + (" with the VPN on" if tunnel.get(a) else " on the same network") for a in addresses)


def listening(addresses: list[str], port: int) -> list[socket.socket]:
    found = []
    for a in addresses:
        try:
            s = socket.create_server((a, port), family=socket.AF_INET6 if ":" in a else socket.AF_INET)
        except OSError as e:
            print(f"Can't listen on {a}, port {port}: {e.strerror or e}." + (" Is this tool running in another window?" if e.errno == errno.EADDRINUSE else ""))
            continue
        s.setblocking(False)   # a caller may be gone by the time it is let in
        found.append(s)
    if not found:
        raise setup.Trouble("There is no address here that a phone could call. (To name one: --listen.)")
    return found


# ── the phone ────────────────────────────────────────────────────────────────────────────────────────────────────
def public_key(text: str) -> str | None:
    """`type base64`, or None. It goes onto this terminal and into authorized_keys, so it is an ed25519 key and nothing else (D187)."""
    kind, _, rest = text.partition(" ")
    word = rest.split(" ")[0]
    try:
        blob = base64.b64decode(word, validate=True)
    except ValueError:
        return None
    return f"{kind} {word}" if kind == "ssh-ed25519" and len(blob) == 51 and blob.startswith(b"\0\0\0\x0bssh-ed25519\0\0\0\x20") else None


class Meeting:
    """What the PC does with a phone that knows the code; exchange.serve calls it."""

    def __init__(self, c: setup.Config, survey: setup.Survey, lines: net.KeyLines, register):
        self._config, self._survey, self._lines, self._register = c, survey, lines, register
        self.done: dict = {}   # machine -> what it said to the new line, or the Trouble

    def __call__(self, phone: exchange.Phone) -> tuple[str, dict]:
        no = {"declined": True}
        # The name goes the same way as the key: no line break, escape code or space may come through (2026-12-05).
        device, key = re.sub(r"[^A-Za-z0-9._-]", "_", phone.device)[:64] or "phone", public_key(phone.key)
        if key is None:
            print("The phone sent something that is no ssh-ed25519 key.")
            return "declined", no
        new = self._lines.phone(phone.caller.peer, phone.caller.dialled, self._survey.machines)
        print(f"\nPhone: {device}\nKey: {setup.fingerprint(key)}")
        if self._lines.doors and not self._lines.only_vpn:
            print("It may log in from:\n  " + "\n  ".join(self._lines.shown()))
        if new:
            print(f"It calls from {phone.caller.peer}, a network that none of the machines is in; that is why {new} is there too.")
        print(f"Press y only if the phone shows {phone.number:02d} right now.")
        said = yes("Same number?", ANSWER_SEC, phone.caller)
        if phone.caller.gone():
            return exchange.LEFT, no
        if not said:
            print("" if said is False else f"No answer within {ANSWER_SEC // 60} minutes. ", end="")
            return "declined", no
        self.done = self._register(self._config, self._lines, key, device)
        machines = [{"name": h["name"], "user": h["user"], "addresses": [str(a) for a in h["addresses"]], "hostKey": self._survey.keys[h["name"]]}
                    for h in self._config.hosts]
        registered = {n: not isinstance(r, setup.Trouble) for n, r in self.done.items()}
        return "paired", {"machines": machines, "backgroundHost": self._config.background, "registered": registered}


def register(c: setup.Config, lines: net.KeyLines, key: str, device: str) -> dict:
    """On all machines at once, half a minute for each."""
    def line(h: dict) -> str:
        return f"{lines.options(h['name'])} {key} yorahm-{device}"
    return setup.side_by_side({h["name"]: lambda h=h: setup.ask(h, {"do": "add", "line": line(h)}) for h in c.hosts})


def pair(args) -> int:
    c = config()
    terminal("asks a question that only you can answer")
    survey = asked(c.hosts)
    if not usable(survey, c):
        return 1
    try:
        addresses = [a.host for a in net.read(args.listen)] if args.listen else where(survey, c)
    except net.Unreadable:
        raise setup.Trouble(f"--listen {args.listen}: that is no address of this PC") from None
    lines = net.KeyLines(survey.machines, c.also, yes)
    if not agreed(lines, survey, c):
        return 1
    meeting = Meeting(c, survey, lines, (lambda c, *_: {h["name"]: {} for h in c.hosts}) if args.dry_run else register)
    sockets = listening(addresses, args.port)
    code, shown = exchange.new_code(), called([s.getsockname()[0] for s in sockets], survey)
    print(f"Pairing code: {code[:3]} {code[3:]}   (for {exchange.WINDOW // 60} minutes)\nIn the app: Settings → Pair with a PC (easy) · address {shown}", flush=True)
    why = exchange.serve(sockets, code, meeting)
    for name, said in meeting.done.items():
        print(f"  {name}: " + (f"failed — {said}" if isinstance(said, setup.Trouble) else "registered"))
    print({exchange.TIME: "Time is up. Run it again.\n",
           exchange.NO_TRIES: "Those were the three tries for this code; stopping. Run it again for a new one.\n",
           exchange.OLD: "The app on that phone is too old for this tool, and it has given the code away. Update the app, then run this again.\n",
           exchange.LEFT: "The phone has hung up" + (" before it got the list of machines. Pair it again.\n" if meeting.done else "; nothing was registered.\n"),
           "declined": "Nothing was registered.\n"}.get(why, ""), end="")
    for h in c.hosts:
        said = meeting.done.get(h["name"], {})
        for other in [] if isinstance(said, setup.Trouble) else said.get("looser", []):
            _take_out_looser(h, other)
    return 0 if why == "paired" and not any(isinstance(r, setup.Trouble) for r in meeting.done.values()) else 1


def _take_out_looser(h: dict, line: dict) -> None:
    """sshd takes any line that fits, so another one with this key and other limits stays in force beside the new one."""
    called = f"“{line['comment']}”" if line["comment"] and line["comment"].isprintable() else "without a name"
    limits = setup.plain(line["options"]) or "without any limit"
    if yes(f"{h['name']} has another line with this phone's key, {called}, and that one allows more than the new one ({limits}). Take it out?"):
        said = setup.side_by_side({"": lambda: setup.ask(h, {"do": "remove", "lines": [line["text"]]})})[""]
        print(f"  {h['name']}: " + _taken(said))


def _taken(said) -> str:
    return f"failed — {said}" if isinstance(said, setup.Trouble) else "taken out" if said.get("gone") else "it was not there any more; look at ~/.ssh/authorized_keys"


# ── the other commands ───────────────────────────────────────────────────────────────────────────────────────────
def init() -> int:
    """D114: a first pair.json for the person to look over — written only where there is none."""
    if config_file().exists():
        raise setup.Trouble(f"{config_file()} is there already — not touched. Edit it, or move it away to draft a new one.")
    here = socket.gethostname().split(".")[0]
    drafted, notes = setup.draft(here, setup.hc_machines(), lambda hosts: asked(hosts, answers=True), setup.tailscale_devices)
    CONFIG.parent.mkdir(parents=True, exist_ok=True)
    CONFIG.write_text(json.dumps(drafted, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {CONFIG}:\n{json.dumps(drafted, indent=2)}")
    print("\n".join(f"- {n}" for n in notes))
    print("Look it over, then: python3 tools/yorahm_pair.py --check")
    return 0


def check() -> int:
    c = config()
    good, report = setup.check(c, asked(c.hosts, answers=True), setup.run_on, setup.greets, setup.takes_passwords)
    print(report)
    return 0 if good else 1


def _key_lines(hosts: list[dict], fingerprints: list[str]) -> tuple[dict, dict]:
    """The lines of phones on every machine, and whatever they are called those of the keys with these fingerprints: fingerprint -> (what it is called, machine ->
    its lines there). And the machines that could not be asked, with the reason."""
    said = setup.side_by_side({h["name"]: lambda h=h: setup.ask(h, {"do": "phones", "fingerprints": fingerprints}) for h in hosts})
    away = {n: s for n, s in said.items() if isinstance(s, setup.Trouble)}
    keys: dict[str, tuple[list, dict]] = {}
    for name in [n for n in said if n not in away]:
        for line in said[name]["phones"]:
            names, on = keys.setdefault(setup.plain(line["fingerprint"]), ([], {}))
            called = setup.plain(line["comment"]) or "without a name"
            names += [called] if called not in names else []
            on.setdefault(name, []).append(line["text"])
    return keys, away


def forget(who: str) -> int:
    """Takes one phone's key away from every machine in pair.json; without a name it tells which phones there are. A phone is called what its line ends in.
    The name leads to the key, and the key to all its lines, also to one that the person has called otherwise: sshd takes any line that fits, so with one of
    them left the phone would still get in. Several keys may have one name, and then each is asked about by itself: one that the person needs may have got
    the name from a machine that is in other hands."""
    c = config()
    keys, away = _key_lines(c.hosts, [who])
    # The fingerprint first. What a key is called each machine says as it likes, and one that called another key by this fingerprint kept the phone in everywhere.
    found = {who: keys[who]} if who and who in keys else {f: k for f, k in keys.items() if who in k[0]}
    if found and who not in found:
        keys, away = _key_lines(c.hosts, list(found))
        found = {f: k for f, k in keys.items() if f in found}
    for name, why in away.items():
        print(f"{name}: {why}")
    if len(found) != 1:
        print(f"{len(found)} keys are called {who}:" if found else f"No phone's key here is called {who}." if who else "Phones that may log in:" if keys else "No phone was found.")
        for f, (names, on) in (found or keys).items():
            print(f"  {', '.join(names)}  {f}  on {listed(list(on))}")
    if not found:
        if not who:
            print("These are the lines called yorahm-… or sct-…, as pairing and the app write them. A key under another name is found by its fingerprint.")
        return 1 if who or away else 0
    if len(found) > 1:
        print("The app has a new key each time it is installed anew, and two phones of the same model have one name. If you can't tell which key is the lost phone's, "
              "take them all away, but for one that is also called like another device of yours: a phone that you still have is paired again in a minute.")
    terminal("asks before it takes anything away")
    still, declined = {}, False   # fingerprint -> the machines that may let it in all the same
    # First what has no other name, then what is on most machines: whatever one machine makes up comes last.
    for shown, (names, on) in sorted(found.items(), key=lambda k: (k[1][0] != [who], -len(k[1][1]))):
        if not yes(f"Take the key of {', '.join(names)}, {shown}, away from {listed(list(on))}?"):
            declined = True
            continue
        there = [h for h in c.hosts if h["name"] in on]
        done = setup.side_by_side({h["name"]: lambda h=h: setup.ask(h, {"do": "remove", "lines": on[h["name"]]}) for h in there})
        # Looked at once more, however many lines went: somebody else may have changed the file meanwhile, and one machine may be listed twice.
        now, silent = _key_lines(there, [shown])
        left = now.get(shown, ([], {}))[1]
        for name, s in done.items():
            print(f"  {name}: " + (f"failed — {s}" if isinstance(s, setup.Trouble) else "the key is still there; look at ~/.ssh/authorized_keys" if name in left
                                   else f"not sure — {silent[name]}" if name in silent else "taken out"))
        still[shown] = [*away, *(n for n, s in done.items() if n in left or n in silent or isinstance(s, setup.Trouble))]
    if still:
        print("Only the machines in pair.json were asked. One that was taken out of it may still let the phone in.")
    if any(still.values()):
        # By its name it may not be found then: the lines that had it are gone.
        print(f"The key may still be on {listed(list(dict.fromkeys(n for names in still.values() for n in names)))}. Once that is put right, run this again with the fingerprint:")
        for shown in [f for f, names in still.items() if names]:
            print(f"  python3 tools/yorahm_pair.py --forget {shown}")
    return 1 if declined or any(still.values()) else 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--dry-run", action="store_true", help="do not touch authorized_keys")
    ap.add_argument("--listen", metavar="ADDRESS", help="default = this PC's own addresses in a VPN or at home")
    ap.add_argument("--port", type=int, default=PORT, help="for tests: the app always calls the default one")
    ap.add_argument("--init", action="store_true", help=f"draft {CONFIG} from this PC and the machines its hc knows (never overwrites)")
    ap.add_argument("--check", action="store_true", help="check every machine is ready for the app (reads only)")
    ap.add_argument("--forget", nargs="?", const="", metavar="PHONE", help="list the phones that may log in, or take one's key away from every machine in pair.json")
    args = ap.parse_args()
    try:
        return init() if args.init else check() if args.check else forget(args.forget) if args.forget is not None else pair(args)
    except setup.Trouble as e:
        print(e, file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print("\nStopped.")
        return 130


if __name__ == "__main__":
    sys.exit(main())
