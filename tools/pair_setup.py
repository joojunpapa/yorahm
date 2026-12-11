"""D114: what a new setup needs before pairing, for tools/sct_pair.py --init and --check. Standard library only.

--init drafts ~/.config/sct/pair.json from this PC and the machines its hc knows (hc machine ls), addresses from
ssh's own settings (ssh -G) or Tailscale's peer list. It never overwrites a file that is there.
--check reads every machine the way the app will use it and says, for anything missing, how to fix it. It only reads.
"""

import ipaddress
import json
import os
import shlex
import socket
import subprocess

HC = '"$HOME/.local/bin/hc"'  # where the app looks for it (core HcCommands.HC)
TAILNET = ipaddress.ip_network("100.64.0.0/10")


# ── --init ───────────────────────────────────────────────────────────────────────────────────────────────────────
def tailnet_address(host: str, peers: list) -> str | None:
    """A 100.x address for what ssh connects to: the address itself, or the Tailscale peer of that name."""
    try:
        if ipaddress.ip_address(host) in TAILNET:
            return host
    except ValueError:
        pass
    name = host.lower().rstrip(".")
    for p in peers:
        names = {str(p.get("HostName", "")).lower(), str(p.get("DNSName", "")).lower().rstrip(".")}
        names |= {n.split(".")[0] for n in names if n}
        if name in names:
            return next((ip for ip in p.get("TailscaleIPs", []) if "." in ip), None)
    return None


def draft(pc: dict, machines: list, ssh_settings, peers: list) -> tuple[dict, list[str]]:
    """The pair.json to start from and what the person must look at. ssh_settings(target) -> {"hostname", "user"}."""
    hosts, notes = [dict(pc)], []
    if not machines:
        notes.append("hc on this PC lists no other machines — add them with hc machine add, or write them in by hand")
    for m in machines:
        settings = ssh_settings(m["target"])
        address = tailnet_address(settings.get("hostname", m["host"]), peers)
        if address is None:
            address = settings.get("hostname", m["host"])
            notes.append(f"{m['name']}: no Tailscale address found for {address!r} — put its 100.x address in")
        hosts.append({"name": m["name"], "address": address, "user": settings.get("user", ""), "ssh": m["target"]})
    always_on = [m["name"] for m in machines if m.get("keeps_running_after_logout")]
    background = always_on[0] if always_on else pc["name"]
    notes.append(f"backgroundHost = {background}: it keeps the connection while the app is closed — pick one that is always on")
    return {"hosts": hosts, "backgroundHost": background}, notes


def ssh_settings(target: str) -> dict:
    out = subprocess.run(["ssh", "-G", target], capture_output=True, text=True, timeout=10).stdout
    pairs = (line.split(" ", 1) for line in out.splitlines() if " " in line)
    return {k: v for k, v in pairs if k in ("hostname", "user")}


def gather() -> tuple[dict, list, list]:
    """This PC, the machines its hc knows, Tailscale's peers."""
    address = subprocess.run(["tailscale", "ip", "-4"], capture_output=True, text=True, check=True).stdout.split()[0]
    pc = {"name": socket.gethostname().split(".")[0], "address": address, "user": os.environ.get("USER", "")}
    hc = subprocess.run(["sh", "-c", f"{HC} machine ls --json"], capture_output=True, text=True)
    machines = json.loads(hc.stdout).get("machines", []) if hc.returncode == 0 else []
    status = subprocess.run(["tailscale", "status", "--json"], capture_output=True, text=True)
    peers = list((json.loads(status.stdout).get("Peer") or {}).values()) if status.returncode == 0 else []
    return pc, machines, peers


# ── --check ──────────────────────────────────────────────────────────────────────────────────────────────────────
OK, MISSING, WARN = "ok", "missing", "warn"


def check_host(host: dict, background: bool, others: list[str], run, known, answers) -> list[tuple[str, str]]:
    """(result, line) per item for one machine. run(host, command) -> (exit code, output); known(address) -> bool;
    answers(address) -> bool, whether sshd answers there."""
    a = host["address"]
    rows = [(OK, f"sshd answers on {a}:22") if answers(a) else
            (MISSING, f"nothing answers on {a}:22 — is Tailscale up there, and the SSH server running?")]
    rc, _ = run(host, "true")
    if rc != 0:
        how = f"ssh {host['ssh']}" if host.get("ssh") else "a local shell"
        return rows + [(MISSING, f"cannot run commands through {how} — add its key to this PC's ssh setup first")]
    rows.append((OK, f"host key in this PC's known_hosts") if known(a) else
                (MISSING, f"no ssh-ed25519 key for {a} in this PC's known_hosts — run: ssh {host['user']}@{a} true"))
    rc, out = run(host, f"{HC} --version")
    rows.append((OK, out.strip()) if rc == 0 else
                (MISSING, "hc is not in ~/.local/bin — install herdr-core there (https://herdr.dev/core/)"))
    rc, out = run(host, "python3 --version")
    rows.append((OK, out.strip()) if rc == 0 else (MISSING, "python3 is missing — the app's helpers run with it"))
    if background:
        rc, _ = run(host, "command -v jq")
        rows.append((OK, "jq") if rc == 0 else
                    (MISSING, "jq is missing — the background machine filters events with it (apt install jq)"))
        rc, out = run(host, f"{HC} machine ls --json")
        listed = {m.get("name") for m in json.loads(out).get("machines", [])} if rc == 0 and out.strip() else set()
        for name in others:
            rows.append((OK, f"hc here knows {name}") if name in listed else
                        (MISSING, f"hc here does not know {name} — on this machine: hc machine add {name} "
                                  f"(the name must match pair.json)"))
    rc, _ = run(host, '"$SHELL" -lic "command -v claude" >/dev/null 2>&1')
    rows.append((OK, "Claude Code") if rc == 0 else (WARN, "Claude Code not found — the conversation view needs it"))
    return rows


def check(config: dict, run, known, answers) -> tuple[bool, str]:
    background = config.get("backgroundHost") or config["hosts"][0]["name"]
    names = [h["name"] for h in config["hosts"]]
    lines, good = [], True
    for h in config["hosts"]:
        rows = check_host(h, h["name"] == background, [n for n in names if n != background], run, known, answers)
        lines.append(f"{h['name']} ({h['address']})" + ("  — background" if h["name"] == background else ""))
        lines += [f"  {'✓' if r == OK else '✗' if r == MISSING else '!'} {text}" for r, text in rows]
        good &= all(r != MISSING for r, _ in rows)
    lines.append("All set: run python3 tools/sct_pair.py and pair from the app." if good else "Fix the ✗ lines, then check again.")
    return good, "\n".join(lines)


def run_on(host: dict, command: str) -> tuple[int, str]:
    """The command on that machine: over its ssh alias, or here when it has none (this PC)."""
    cmd = ["sh", "-c", command]
    if host.get("ssh"):
        cmd = ["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=5", host["ssh"], "sh -c " + shlex.quote(command)]
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    except subprocess.TimeoutExpired:
        return 124, ""
    return r.returncode, r.stdout


def known_here(address: str) -> bool:
    out = subprocess.run(["ssh-keygen", "-F", address], capture_output=True, text=True).stdout
    return any(len(l.split()) >= 3 and l.split()[1] == "ssh-ed25519" for l in out.splitlines())


def sshd_answers(address: str) -> bool:
    try:
        with socket.create_connection((address, 22), timeout=3) as s:
            return s.recv(4).startswith(b"SSH")
    except OSError:
        return False
