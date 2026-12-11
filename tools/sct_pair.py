#!/usr/bin/env python3
"""Pair the phone with the machines (D94 A): a pairing code plus number matching, inside the tailnet only.

Run on the PC:  python3 tools/sct_pair.py           (reads ~/.config/sct/pair.json — machines, outside the repo)
                python3 tools/sct_pair.py --dry-run  (does everything except touching authorized_keys)
                python3 tools/sct_pair.py --init     (drafts pair.json from this PC's hc machines; never overwrites)
                python3 tools/sct_pair.py --check    (is every machine ready? reads only — tools/pair_setup.py)

1. Shows a 6-digit code and listens on the tailnet address for 2 minutes, one pairing only.
2. The phone sends its public key with an HMAC over it keyed by the code; three wrong codes end the session.
3. The reply carries the machine list and their host keys (from this PC's known_hosts), with an HMAC the phone checks —
   so the phone trusts the host keys without anyone comparing fingerprints by eye.
4. Both screens show the same 2-digit number, derived from the code and the key. The person confirms here.
5. Each machine's ~/.ssh/authorized_keys is backed up, the key is appended with restrict,from="100.64.0.0/10", and
   checked: usable only from the tailnet, and only for commands and SFTP (no forwarding, no pty), so a lost phone's
   key opens no tunnel into the network. It still runs commands: for a lost phone, delete its line on each machine.

Messages are one JSON object per line over a plain TCP socket: Tailscale already encrypts the path (WireGuard), and the
HMACs make both sides prove they know the code. Standard library only.
"""

import argparse
import datetime
import hashlib
import hmac
import json
import re
import secrets
import socket
import subprocess
import sys
from pathlib import Path

PORT = 47622
WINDOW_SEC = 120
MAX_TRIES = 3
MAX_LINE = 64 * 1024
KEY_OPTIONS = 'restrict,from="100.64.0.0/10"'
CONFIG = Path.home() / ".config/sct/pair.json"


# ── protocol (mirrored in ssh/src/main/kotlin/com/yorahm/ssh/Pairing.kt; test vectors in both test suites) ──
def mac(code: str, *parts: str) -> str:
    return hmac.new(code.encode(), "|".join(parts).encode(), hashlib.sha256).hexdigest()


def phone_mac(code: str, nonce: str, public_key: str) -> str:
    return mac(code, "phone", nonce, public_key)


def pc_mac(code: str, nonce: str, hosts_json: str) -> str:
    return mac(code, "pc", nonce, hosts_json)


def number(code: str, nonce: str, public_key: str) -> int:
    """The 2-digit number both screens show."""
    return int(mac(code, "number", nonce, public_key)[:8], 16) % 100


def canonical(obj) -> str:
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"), sort_keys=True)


def valid_public_key(line: str) -> bool:
    parts = line.split()
    return len(parts) >= 2 and parts[0] == "ssh-ed25519" and len(parts[1]) > 60 and "\n" not in line


# ── this PC's side ─────────────────────────────────────────────────────────────────────────────────────────────────
def host_key(address: str) -> str:
    """The ed25519 key this PC already trusts for the address (ssh-keygen -F reads hashed and plain entries)."""
    out = subprocess.run(["ssh-keygen", "-F", address], capture_output=True, text=True).stdout
    for line in out.splitlines():
        p = line.split()
        if len(p) >= 3 and p[1] == "ssh-ed25519":
            return f"{p[1]} {p[2]}"
    raise SystemExit(f"{address}: no ssh-ed25519 key in this PC's known_hosts")


def register(host: dict, line: str) -> bool:
    """Back up authorized_keys, append the line, check it is there. Local when host has no ssh alias."""
    stamp = datetime.date.today().strftime("%Y%m%d")
    # A machine reached without a key file (Tailscale SSH, certificates) has none yet: made here, 600 (2026-12-06).
    script = (f'set -e; umask 077; mkdir -p "$HOME/.ssh"; f="$HOME/.ssh/authorized_keys"; '
              f'if [ -f "$f" ]; then cp "$f" "$f.bak.{stamp}-sct-pair"; fi; '
              f'printf "%s\\n" "$1" >> "$f"; grep -cxF -- "$1" "$f"')
    cmd = ["bash", "-c", script, "_", line]
    if host.get("ssh"):
        cmd = ["ssh", host["ssh"], "bash -c " + _quote(script) + " _ " + _quote(line)]
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    return r.returncode == 0 and r.stdout.strip() == "1"


def _quote(s: str) -> str:
    return "'" + s.replace("'", "'\\''") + "'"


def tailnet_ip() -> str:
    return subprocess.run(["tailscale", "ip", "-4"], capture_output=True, text=True, check=True).stdout.split()[0]


def background_host(config: dict) -> str:
    """D171: the machine the config names for the background stream, or the first one when it names none or one it
    does not list (the phone does the same with what it is sent)."""
    names = [h["name"] for h in config["hosts"]]
    return config.get("backgroundHost") if config.get("backgroundHost") in names else names[0]


def serve(config: dict, code: str, confirm, registrar, listen: str, port: int, window: float = WINDOW_SEC) -> bool:
    """One pairing. Returns True when the key was registered everywhere."""
    hosts = [{"name": h["name"], "address": h["address"], "user": h["user"], "hostKey": host_key(h["address"])}
             for h in config["hosts"]]
    hosts_json = canonical({"hosts": hosts, "backgroundHost": background_host(config)})
    tries = 0
    with socket.create_server((listen, port)) as srv:
        srv.settimeout(window)
        while tries < MAX_TRIES:
            try:
                conn, _ = srv.accept()
            except socket.timeout:
                print("Time is up. Run it again.")
                return False
            with conn, conn.makefile("rw", encoding="utf-8", newline="\n") as f:
                conn.settimeout(window)
                req = request(f)
                key, nonce = str(req.get("publicKey", "")), str(req.get("nonce", ""))
                if not (valid_public_key(key) and len(nonce) >= 16
                        and hmac.compare_digest(str(req.get("mac", "")).encode(), phone_mac(code, nonce, key).encode())):
                    tries += 1
                    f.write(canonical({"ok": False, "error": "code"}) + "\n"); f.flush()
                    print(f"A request with the wrong code ({tries}/{MAX_TRIES})")
                    continue
                f.write(canonical({"ok": True, "config": hosts_json, "mac": pc_mac(code, nonce, hosts_json)}) + "\n"); f.flush()
                n = number(code, nonce, key)
                # The name ends up in authorized_keys and on this terminal: no line break, escape code or space may
                # come through, since a second line there would be a key without the tailnet restriction (2026-12-05).
                device = re.sub(r"[^A-Za-z0-9._-]", "_", str(req.get("device", "?")))[:64] or "?"
                if not confirm(device, key, n):
                    f.write(canonical({"registered": False, "reason": "declined"}) + "\n"); f.flush()
                    return False
                line = f"{KEY_OPTIONS} {key.split()[0]} {key.split()[1]} sct-{device}"
                done = {h["name"]: registrar(h, line) for h in config["hosts"]}
                f.write(canonical({"registered": all(done.values()), "hosts": done}) + "\n"); f.flush()
                for name, ok in done.items():
                    print(f"  {name}: {'registered' if ok else 'failed'}")
                return all(done.values())
    print("The code was wrong three times; stopping.")
    return False


def request(f) -> dict:
    """The phone's one line, or {} — which fails the code check and counts as a try. Anyone in the tailnet can reach
    the port for these two minutes: a long line, a line that is not a JSON object or bytes that are not text must not
    end the pairing (review 2026-12-05)."""
    try:
        req = json.loads(f.readline(MAX_LINE) or "{}")
    except (ValueError, UnicodeDecodeError, RecursionError):
        return {}
    return req if isinstance(req, dict) else {}


def ask(device: str, key: str, n: int) -> bool:
    print(f"\nPhone: {device}\nKey: {key[:40]}…\nPress y if the phone shows [{n:02d}].")
    return input("Same number? (y/N) ").strip().lower() == "y"


def init() -> int:
    """D114: a first pair.json for the person to look over — written only where there is none."""
    import pair_setup
    if CONFIG.exists():
        print(f"{CONFIG} is there already — not touched. Edit it, or move it away to draft a new one.", file=sys.stderr)
        return 2
    try:
        pc, machines, peers = pair_setup.gather()
    except (OSError, subprocess.CalledProcessError):
        print("tailscale ip -4 failed — install Tailscale on this PC and log in first", file=sys.stderr)
        return 2
    config, notes = pair_setup.draft(pc, machines, pair_setup.ssh_settings, peers)
    CONFIG.parent.mkdir(parents=True, exist_ok=True)
    CONFIG.write_text(json.dumps(config, indent=2) + "\n")
    print(f"Wrote {CONFIG}:\n{json.dumps(config, indent=2)}")
    print("\n".join(f"- {n}" for n in notes))
    print("Look it over, then: python3 tools/sct_pair.py --check")
    return 0


def main() -> int:
    # pair_setup's annotations (str | None) need 3.10: older versions would stop with a TypeError, not this line.
    if sys.version_info < (3, 10):
        print("Python 3.10 or later is needed on the PC", file=sys.stderr)
        return 2
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--dry-run", action="store_true", help="do not touch authorized_keys")
    ap.add_argument("--listen", help="default = this PC's tailnet address")
    ap.add_argument("--port", type=int, default=PORT)
    ap.add_argument("--init", action="store_true", help=f"draft {CONFIG} from this PC's hc machines (never overwrites)")
    ap.add_argument("--check", action="store_true", help="check every machine is ready for the app (reads only)")
    args = ap.parse_args()
    if args.init:
        return init()
    if not CONFIG.is_file():
        print(f"{CONFIG} is missing — draft it with: python3 tools/sct_pair.py --init", file=sys.stderr)
        return 2
    config = json.loads(CONFIG.read_text())
    if args.check:
        import pair_setup  # D114; here, not at the top: the tests load this file by path, without tools/ on sys.path
        good, report = pair_setup.check(config, pair_setup.run_on, pair_setup.known_here, pair_setup.sshd_answers)
        print(report)
        return 0 if good else 1
    listen = args.listen or tailnet_ip()
    code = f"{secrets.randbelow(10**6):06d}"
    print(f"Pairing code: {code[:3]} {code[3:]}   (in the app: Settings → Pair with a PC (easy) · address {listen} · {WINDOW_SEC // 60} min)")
    registrar = (lambda h, line: True) if args.dry_run else register
    return 0 if serve(config, code, ask, registrar, listen, args.port) else 1


if __name__ == "__main__":
    sys.exit(main())
