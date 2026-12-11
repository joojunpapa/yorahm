# Yorahm

[한국어](README.ko.md)

**Watch and drive your coding agents from your phone or Samsung DeX. Yorahm talks only to your own machines.**

Yorahm is an Android app for the Claude Code and Codex sessions running in [herdr-core](https://herdr.dev/core/)
(`hc`) terminals on your own machines. It connects to them directly over SSH inside your
[Tailscale](https://tailscale.com/) network, with no server in between.

<p align="center">
  <img src="docs/images/large-screen.png" alt="Yorahm on a large screen: the session list and five conversations in tab groups and split panes">
</p>
<p align="center">
  <img src="docs/images/list.png" width="300" alt="Session list: every session on every machine, grouped by what needs you">
  <img src="docs/images/conversation.png" width="300" alt="A Claude Code session as a conversation, waiting for a permission">
</p>

## Why Yorahm

- **No server in between.** There is no Yorahm server, relay or account. Notifications also arrive over the app's own
  SSH connection to your machine, so no Firebase or other push service is involved, and the app does not include
  Google Play services. Unlike apps that pass your sessions through a relay server, the data Yorahm handles stays on
  your devices. Your agents still talk to Anthropic or OpenAI as they normally do.
- **A conversation, not a terminal.** Sessions read like a chat. Tool steps fold into one line, permission prompts
  and questions get buttons, pictures and files go both ways, and you can open a subagent to see its work.
- **Made for big screens.** On a tablet or Samsung DeX you can have up to six tab groups and split each tab into up
  to four panes, all reachable from the keyboard.
- **Works with the sessions you already run.** Plain `claude` and `codex` in `hc` terminals, with no wrapper command
  to start them. Sessions from all your machines share one list, with the ones that need you at the top.
- **The key stays on the phone.** The SSH key is created on the phone and never leaves it. Each machine accepts it
  only from your tailnet, with port forwarding and terminal access turned off.
- **Open source** under Apache-2.0, in English and Korean, with no analytics or crash reporting.

## Limits today

- Android 14 or newer only; there is no iOS app.
- Needs `hc` on each machine, and Tailscale on the phone and on every machine.
- Agents: Claude Code and Codex CLI only.
- Tested on Linux machines only (versions under *Get started*).
- Pairing the easy way needs a PC that already reaches your machines over SSH.
- Early version: the developer's daily tool, published as is. It is not in a store yet; install the APK from
  [Releases](../../releases).
- A Codex session on the shared Codex server can be read in the conversation view; type into it from the terminal view.
- Usage bars show Claude's weekly limit and Codex's limits; Claude's 5-hour limit and Fable usage are not shown yet.
- **Under consideration:** ways to use Yorahm without self-hosting or without Tailscale, depending on interest.

## Get started

1. **Install the app.** Download the APK from [Releases](../../releases), check that its SHA-256 matches the one
   given there, and install it (Android 14 or newer).
2. **Prepare your machines.** Each one needs Tailscale, an SSH server reachable over the tailnet, `hc` at
   `~/.local/bin/hc` and `python3`. One machine that is always on serves as the *background machine*: it keeps
   alerts coming while the app is closed, and it also needs `jq`. Install and sign in to Claude Code or
   [Codex CLI](https://developers.openai.com/codex/cli/) where you use them.

   **The easy way:** in your checkout of this repository, tell Claude Code (or another agent)
   *"Follow docs/setup-with-agent.md to set up Yorahm on my machines."* It checks and prepares each machine and asks
   before installing anything. The Tailscale login, the phone and the pairing number are left to you.
3. **Pair the phone.** See [Pairing](#pairing) below; the easy way pairs it with all your machines at once.

Tested with hc 0.1.21–0.1.23, Claude Code 2.1.333–2.1.340, Codex CLI 0.174–0.175 and Python 3.10–3.14, on
Android 16 and 17. Other versions may work; Claude Code and Codex change their record formats now and then (see
[Reporting a problem](#reporting-a-problem)).

## Using it

<table>
  <tr>
    <td align="center" width="50%"><img src="docs/images/photo-sent.png" width="280" alt="A reference picture sent from the phone to Claude Code"><br><sub>Send a picture or file to the agent. It is uploaded to <code>~/sct-files</code> on that machine</sub></td>
    <td align="center" width="50%"><img src="docs/images/photo-received.png" width="280" alt="An image from Claude Code shown as a preview on the phone"><br><sub>Pictures the agent makes show up right in the conversation</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/images/model-effort.png" width="280" alt="Model and effort settings for the current session"><br><sub>Model and effort for this session only</sub></td>
    <td align="center"><img src="docs/images/subagent.png" width="280" alt="A subagent conversation showing its task and result"><br><sub>Open a subagent to read its task and result</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/images/notifications.png" width="280" alt="Notifications for a session waiting for an answer and one that finished"><br><sub>Alerts when a session waits for you or finishes, even with the app closed</sub></td>
    <td align="center"><img src="docs/images/new-session.png" width="280" alt="New agent session: command, machine and folder"><br><sub>Start a new agent session on any machine, in any folder</sub></td>
  </tr>
</table>

<p align="center">
  <img src="docs/images/place-picker.png" alt="Choosing where a new session opens on a large screen">
  <br><sub>On a large screen, pick where the new session opens</sub>
</p>

With the skills from Settings → *Claude skills* installed, you can ask an agent to open a session in the pane
beside it ("open a child session in a pane on the right") or to show you a file.

### Using Codex

Choose **New session → Codex** in Yorahm. The app adds `--no-daemon` so you can read the conversation and send messages
from the same screen. To start Codex yourself, run this from your project directory inside an `hc` terminal:

```sh
codex --no-daemon
```

For an existing Codex session that uses the shared server, choose **Link Codex conversation** to read it in the app.
Switch to **Terminal view** to send messages in that session.

### Keyboard shortcuts

On a tablet, Samsung DeX or with a Bluetooth keyboard. `Ctrl+/` shows them all in the app.

| Keys | What it does |
|---|---|
| `Enter` · `Shift+Enter` | Send · new line |
| `Ctrl+Shift+T` | New tab |
| `Ctrl+Shift+E` · `Ctrl+Shift+O` | Split the pane to the right · down |
| `Ctrl+Alt+E` · `Ctrl+Alt+O` | New tab group to the right · below |
| `Alt+H` `Alt+J` `Alt+K` `Alt+L` | Go to the pane on the left · below · above · right |
| `Ctrl+Shift+W` | Close the pane |
| `Ctrl+Shift+Enter` | Zoom the pane · restore |
| `Ctrl+Shift+=` | Make all sizes even |
| `Ctrl+Tab` · `Ctrl+Shift+Tab` | Next · previous tab (also `Ctrl+Shift+]` · `[` where DeX takes `Ctrl+Tab`) |
| `Alt+1`…`Alt+9` | Tab 1–9 |
| `Ctrl+1`…`Ctrl+9` | Workspace 1–9 |

Where a new session opens: `1`–`9` or the arrow keys and `Enter`; `Esc` to cancel.

## Pairing

The easy way pairs the phone with all your machines at once from a PC that can already reach them over SSH and whose
`hc` lists them as remote machines.

1. On the PC, run `python3 tools/sct_pair.py --init`. It drafts `~/.config/sct/pair.json` from `hc machine ls`,
   your SSH settings and Tailscale's peer list, and says what to look over. It never overwrites a file that is
   there. The file looks like this:

   ```json
   {
     "hosts": [
       {"name": "desk", "address": "100.x.y.z", "user": "you"},
       {"name": "server", "address": "100.x.y.z", "user": "you", "ssh": "server"}
     ],
     "backgroundHost": "server"
   }
   ```

   `ssh` is the PC's SSH alias for that machine; leave it out for the PC itself. Each address needs an
   `ssh-ed25519` entry in the PC's `known_hosts`: the phone receives those host keys, so nobody has to compare
   fingerprints by eye. `backgroundHost` should be a machine that is always on.
2. Run `python3 tools/sct_pair.py --check`. It looks at every machine the way the app will use it (SSH, the host
   key, `hc`, `python3`; on the background machine `jq` and the other machines in its `hc`; Claude Code as a
   warning) and prints how to fix each missing item. It only reads. Repeat until it says *All set*.
3. Run `python3 tools/sct_pair.py` on the PC. It shows a 6-digit code for 2 minutes.
4. In the app, open Settings → *Pair with a PC (easy)*, enter the PC's tailnet address and the code, and confirm the
   2-digit number on the PC.

Or by hand in Settings: add the machines, copy the phone's key line (it starts with `restrict`) into each
`authorized_keys`, and check each machine's fingerprint.

<p align="center">
  <img src="docs/images/settings.png" width="280" alt="Settings: pairing with a PC">
  <img src="docs/images/settings-by-hand.png" width="280" alt="Settings by hand: the phone's key line and each machine's fingerprint">
  <br><sub>Pairing with a PC · by hand: the phone's key line, then each machine's fingerprint</sub>
</p>

## How it works

```
phone ── SSH (Tailscale) ──► machine: hc, plus small Python helpers the app sends over SSH
```

- Nothing is installed on the machines for the app: it sends its small helpers over SSH when it needs them.
- Pairing adds the phone's public key to each machine's `authorized_keys` as `restrict,from="100.64.0.0/10"`:
  accepted only from tailnet addresses, with no port forwarding and no terminal (pty), so a lost phone's key opens
  no tunnel. It still runs commands and transfers files — if you lose the phone, delete its line (ending in
  `sct-<phone>`) from each machine's `authorized_keys`.
- While the app is open it connects to every machine. While it is closed it keeps one connection, to the
  background machine. That machine's `hc` must know your other machines (hc's remote machines), so their sessions
  still reach you.
- The network permission is used for the SSH connections and, while pairing, one connection to the PC inside your
  tailnet; the network-state permission only to see whether Tailscale is on.

## Reporting a problem

Claude Code changes its record format from time to time. When the app shows a message marked "format changed", or
lines it could not read, the dialog behind that badge has *Copy shape*: a report of field names, types and versions
with all the text left out. Paste it into an issue.

Security problems: please report them privately under the repository's *Security* tab (*Report a vulnerability*),
not in an issue.

Pull requests: see [CONTRIBUTING](CONTRIBUTING.md) for how they are handled.

## Build from source

JDK 17 or newer and the Android SDK (`ANDROID_HOME` or `local.properties`), then:

```sh
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test :ssh:test :watch:test
```

A release build needs your own signing key in a PKCS#12 store whose key password is the store password:
`SCT_RELEASE_STORE_FILE`, `SCT_RELEASE_KEY_ALIAS` and `SCT_RELEASE_STORE_PASSWORD` in `~/.gradle/gradle.properties`.

Comments in the source cite entries such as `D90`: numbers in the developer's own decision record, which is not
published.

## License

Copyright (C) 2026 the Yorahm authors. Licensed under the [Apache License 2.0 (Apache-2.0)](LICENSE).
The libraries it includes and their licenses are listed in the app under Settings → *Open-source licenses*.

Yorahm is an independent project, not affiliated with Herdr, Anthropic or OpenAI.
