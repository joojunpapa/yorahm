# Setting up Yorahm with a coding agent

This file is for a coding agent (Claude Code or similar) that a person asked to set up Yorahm. Work from this
checkout of the repository, follow the steps in order, and stop where a step says to hand over to the person.

Yorahm is an Android app that shows the person's agent sessions, kept by `hc` (herdr-core) or by Yorahm's own small
program. The phone talks SSH to each of the person's machines, at an address it can reach: in a VPN such as Tailscale, or at home on the same Wi-Fi. To a machine
that it can't reach itself it goes through one that it can, the *background machine* (step 4). There is no server to
install: the app sends its small helpers over SSH when it needs them. The setup is done from one *PC*: the machine you
are running on, which can already reach every other machine with SSH.

## Rules

- Ask before installing anything or running `sudo`, and show the exact command first.
- Install software the way its own documentation says. Read an install script before running it; never pipe a
  download straight into a shell.
- Never edit `~/.ssh/authorized_keys` on any machine. Pairing adds the phone's key itself, with its restrictions.
- Never answer the pairing tool's questions (`Same number?`, `Go on?`). The person compares the number on the phone
  with the one on the PC; that comparison is what proves the phone talks to this PC. Give them the command to run in
  their own terminal instead; the tool refuses to run anywhere else.
- Do not open SSH to the internet and do not change firewall or router settings, also when it would make the phone reach
  a machine. The app and its tools never do either. If the person has opened a port themselves or is about to, tell them
  to turn off password logins on that machine first (`PasswordAuthentication no` and `KbdInteractiveAuthentication no`),
  and that a stolen phone key then works there from anywhere.

## Tell the person first

They will do these themselves:

1. Decide how the phone reaches the machines. Recommend Tailscale on the phone and on every machine, logged in to the
   same tailnet (logging in opens a browser): it works everywhere. A VPN that they already have does as well. Without
   one, the phone reaches the machines on the same Wi-Fi only. The other ways, and what each costs, are in
   [the guide](guide.md#how-the-phone-reaches-them); let the person choose. Whatever they choose has to work for the
   background machine; the others can be left out, because the phone goes through that one to them.
2. Install the app on the phone (Android 14 or later): the APK from this repository's Releases page. Compare its
   SHA-256 with the one given there.
3. At the end: type a code into the app and compare a two-digit number.

## Steps

1. **The PC.** Check `python3 --version` (3.10 or later here). Make sure the PC can run commands on each other machine
   with key login and without any question, e.g. `ssh -o BatchMode=yes <alias> true` for an alias in `~/.ssh/config`.

2. **Each machine.** It needs:
   - an SSH server, and an address that the phone can reach, or at least the background machine. With Tailscale:
     `tailscale ip -4` shows a `100.x` address;
   - a program that keeps the sessions. Ask the person which one. Either `hc` at `~/.local/bin/hc`: install herdr-core
     as https://herdr.dev/core/ describes. The app looks only at that path: if the installer puts `hc` elsewhere, link
     it there (`ln -s <where it is> ~/.local/bin/hc`). Or Yorahm's own: nothing to do now, the person installs it from
     the app's Settings after the pairing;
   - `python3`;
   - Claude Code, [Codex CLI](https://developers.openai.com/codex/cli/) or Antigravity CLI (`agy`) on machines where the
     person wants the conversation view. Check `claude --version`, `codex --version` or `agy --version` for the agent
     they chose and let them sign in on that machine. Terminal viewing works independently of these installs.

3. **Draft the machine list.** Run `python3 tools/yorahm_pair.py --init`. It asks every machine for its own addresses,
   writes `~/.config/yorahm/pair.json` and prints what to look at. Without `hc` on this PC it knows only the PC itself:
   add the other machines to that file by hand. Go through it with the person: names, users,
   `backgroundHost`, and `addresses`, which the phone tries in that order. Take out addresses of a VPN that neither the
   phone nor the background machine is in. Keep each machine's address at home: the background machine uses it when the
   phone is away. If the file is there already, `--init` leaves it alone and says so: go through that file with the
   person instead.

4. **The background machine** is `backgroundHost` in that file: pick, with the person, one machine that is always on.
   The app keeps its connection to it while the app is closed, for alerts, and goes through it to machines that the
   phone can't reach itself. If it runs `hc`, it also needs `jq`. Alerts from another machine come through it only
   for sessions in `hc` there, and its `hc` must know that machine: on the background machine, `hc machine add <name>`
   for each, with the names in `pair.json`.

5. **Check.** Run `python3 tools/yorahm_pair.py --check`. It changes nothing; it looks at every machine the way the
   app will and says, for each `✗` line, how to fix it. Fix them (asking first, as above) and run it again until it
   prints `All set`. If the PC doesn't know a machine's host key, let the person run `ssh <alias>` and confirm the
   prompt. Lines with `!` are for the person to read, above all one that says a machine can be reached from the
   internet.

6. **Hand over to the person** with these steps:
   1. On the phone, with the VPN on or on the same Wi-Fi: open the app → Settings → *Pair with a PC (easy)*.
   2. In a terminal on the PC, at the top of this repository: `python3 tools/yorahm_pair.py`. It shows a six-digit code and the PC's
      address for two minutes.
   3. Type the address and the code into the app and press *Pair*.
   4. If the phone and the PC show the same two-digit number, answer `y` on the PC. Otherwise answer `n`.

   If the app gets no answer, the PC's firewall may block port 47622: show the person how to let it in from their own
   network for the time of pairing. If the two minutes run out, run the command again.

7. **After pairing.** On a machine without a session program the person first taps *Install* in Settings → *5. Session
   runner*. Then the app lists the sessions of every machine. In Settings → *6. Claude skills* the person can let
   Claude Code open panes and show files in the app. For Codex, choose **New session → Codex** in Yorahm or run
   `codex --no-daemon` from the project directory inside an `hc` terminal. Either way, the conversation view can send
   messages. For an existing Codex session on the shared server, use **Link Codex conversation** to read it and
   **Terminal view** to send messages. For Antigravity CLI, choose **New session → Antigravity** or run `agy` inside an
   `hc` terminal; per-session model and effort flags are set at launch so global `settings.json` stays untouched.
