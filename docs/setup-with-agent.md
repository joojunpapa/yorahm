# Setting up Yorahm with a coding agent

This file is for a coding agent (Claude Code or similar) that a person asked to set up Yorahm. Work from this
checkout of the repository, follow the steps in order, and stop where a step says to hand over to the person.

Yorahm is an Android app that shows the person's `hc` (herdr-core) sessions. The phone talks SSH to each of the
person's machines inside their Tailscale network (tailnet). There is no server to install: the app sends its small
helpers over SSH when it needs them. The setup is done from one *PC*: the machine you are running on, which can
already reach every other machine with SSH.

## Rules

- Ask before installing anything or running `sudo`, and show the exact command first.
- Install software the way its own documentation says. Read an install script before running it; never pipe a
  download straight into a shell.
- Never edit `~/.ssh/authorized_keys` on any machine. Pairing adds the phone's key itself, with its restrictions.
- Never answer the pairing prompt (`Same number? (y/N)`). The person compares the number on the phone with the one
  on the PC; that comparison is what proves the phone talks to this PC. Give them the command to run in their own
  terminal instead.
- Keep everything inside the tailnet: do not open SSH to the internet or change firewall or router settings.

## Tell the person first

They will do these themselves:

1. Install Tailscale on the phone and on every machine, logged in to the same tailnet (logging in opens a browser).
2. Install the app on the phone (Android 14 or later): the APK from this repository's Releases page. Compare its
   SHA-256 with the one given there.
3. At the end: type a code into the app and compare a two-digit number.

## Steps

1. **The PC.** Check `python3 --version` (3.10 or later here) and `tailscale ip -4` (a `100.x` address). Make sure
   the PC can run commands on each other machine with key login, e.g. `ssh <alias> true` for an alias in
   `~/.ssh/config`.

2. **Each machine.** It needs:
   - Tailscale up (`tailscale ip -4` shows a `100.x` address) and an SSH server reachable on that address;
   - `hc` at `~/.local/bin/hc` — install herdr-core as https://herdr.dev/core/ describes. The app looks only at that
     path: if the installer puts `hc` elsewhere, link it there (`ln -s <where it is> ~/.local/bin/hc`);
   - `python3`;
   - Claude Code, [Codex CLI](https://developers.openai.com/codex/cli/) or Antigravity CLI (`agy`) on machines where the
     person wants the conversation view. Check `claude --version`, `codex --version` or `agy --version` for the agent
     they chose and let them sign in on that machine. Terminal viewing works independently of these installs.

3. **Draft the machine list.** Run `python3 tools/sct_pair.py --init`. It writes `~/.config/sct/pair.json` and prints
   what to look at. Go through it with the person: names, `100.x` addresses, users, and `backgroundHost`. If the file
   is there already, `--init` leaves it alone and says so: go through that file with the person instead.

4. **The background machine** is `backgroundHost` in that file: pick, with the person, one machine that is always on.
   The app keeps its connection to it while the app is closed, for alerts. That machine also needs `jq`, and its `hc`
   must know every other machine: on the background machine, `hc machine add <name>` for each, with the names in
   `pair.json`.

5. **Check.** Run `python3 tools/sct_pair.py --check`. It changes nothing; it looks at every machine the way the app
   will and says, for each `✗` line, how to fix it. Fix them (asking first, as above) and run it again until it prints
   `All set`. If it asks for a host key (`ssh <user>@<address> true`), let the person confirm the prompt.

6. **Hand over to the person** with these steps:
   1. On the phone, with Tailscale on: open the app → Settings → *Pair with a PC (easy)*.
   2. In a terminal on the PC, at the top of this repository: `python3 tools/sct_pair.py`. It shows a six-digit code and the PC's
      address for two minutes.
   3. Type the address and the code into the app and press *Pair*.
   4. If the phone and the PC show the same two-digit number, answer `y` on the PC. Otherwise answer `n`.

   The app warns if Tailscale is off on the phone; if the two minutes run out, run the command again.

7. **After pairing.** The app lists the sessions of every machine. In Settings → *5. Claude skills* the person can let
   Claude Code open panes and show files in the app. For Codex, choose **New session → Codex** in Yorahm or run
   `codex --no-daemon` from the project directory inside an `hc` terminal. Either way, the conversation view can send
   messages. For an existing Codex session on the shared server, use **Link Codex conversation** to read it and
   **Terminal view** to send messages. For Antigravity CLI, choose **New session → Antigravity** or run `agy` inside an
   `hc` terminal; per-session model and effort flags are set at launch so global `settings.json` stays untouched.
