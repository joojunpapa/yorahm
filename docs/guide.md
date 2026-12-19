# Yorahm guide

[한국어](guide.ko.md) · [Back to README](../README.md)

## Screens

<table>
  <tr>
    <td align="center" width="50%"><img src="images/photo-sent.png" width="280" alt="A reference picture sent from the phone to Claude Code"><br><sub>Send a picture or file to the agent. It is uploaded to <code>~/yorahm-files</code> on that machine</sub></td>
    <td align="center" width="50%"><img src="images/photo-received.png" width="280" alt="An image from Claude Code shown as a preview on the phone"><br><sub>Pictures the agent makes show up right in the conversation</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="images/model-effort.png" width="280" alt="Model and effort settings for the current session"><br><sub>Model and effort for this session only</sub></td>
    <td align="center"><img src="images/subagent.png" width="280" alt="A subagent conversation showing its task and result"><br><sub>Open a subagent to read its task and result</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="images/notifications.png" width="280" alt="Notifications for a session waiting for an answer and one that finished"><br><sub>Alerts when a session waits for you or finishes, even with the app closed</sub></td>
    <td align="center"><img src="images/new-session.png" width="280" alt="New agent session: command, machine and folder"><br><sub>Start a new agent session on any machine, in any folder</sub></td>
  </tr>
</table>

<p align="center">
  <img src="images/place-picker.png" alt="Choosing where a new session opens on a large screen">
  <br><sub>On a large screen, pick where the new session opens</sub>
</p>

With the skills from Settings → *5. Claude skills* installed, you can ask Claude Code to open a session in the
pane beside it ("open a child session in a pane on the right") or to show you a file.

Usage bars show Claude's weekly limit, Codex's limits and Antigravity CLI's official quota groups. Claude's 5-hour limit and Fable usage are not shown yet.

## Codex

Choose **New session → Codex** in Yorahm. The app adds `--no-daemon` so you can read the conversation and send messages
from the same screen. To start Codex yourself, run this from your project directory inside an `hc` terminal:

```sh
codex --no-daemon
```

For an existing Codex session that uses the shared server, choose **Link Codex conversation** to read it in the app.
Switch to **Terminal view** to send messages in that session.

## Antigravity CLI

Choose **New session → Antigravity** in Yorahm, or run `agy` inside an `hc` terminal. Each running `agy` process is
matched to its own conversation record by process file descriptor, so multiple sessions in the same folder stay
separate.

- **Models and effort:** To set them for one session only, pass `--model`, `--effort` and execution mode flags
  (`--mode auto`, `--mode accept-edits`, `--mode plan`, `--sandbox`, `--dangerously-skip-permissions`) when starting
  it. In an open session, tap the model chip in the header to pick a model and effort with buttons. `agy` saves a
  change made in an open session to the host's global `settings.json`, so new sessions start with it too; the picker
  says so.
- **Usage:** Yorahm reads `agy usage --json` while in the foreground and shows only the quota groups and windows the
  host returns, using the shared used/remaining setting.
- **Approvals and startup:** Command permission prompts approve once (`1`) or cancel (`Esc`) without persisting to
  `settings.json`. Sign-in and folder-trust prompts open in **Terminal view**.

## Keyboard shortcuts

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

## Machines

Each machine needs Tailscale, an SSH server reachable over the tailnet, `hc` at `~/.local/bin/hc` and `python3`.
Install and sign in to Claude Code, [Codex CLI](https://developers.openai.com/codex/cli/) or Antigravity CLI (`agy`) where you use them.
One machine that is always on serves as the *background machine*: it keeps alerts coming while the app is closed,
and it also needs `jq`. [setup-with-agent.md](setup-with-agent.md) is the same list, written for an agent.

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
4. In the app, open Settings → *Pair with a PC (easy)*, enter the PC's tailnet address and the code, and press
   *Pair*. If the phone and the PC show the same 2-digit number, answer `y` on the PC; if not, `n`.

Or by hand in Settings: add the machines, copy the phone's key line (it starts with `restrict`) into each
`authorized_keys`, and check each machine's fingerprint.

<p align="center">
  <img src="images/settings.png" width="280" alt="Settings: pairing with a PC">
  <img src="images/settings-by-hand.png" width="280" alt="Settings by hand: the phone's key line and each machine's fingerprint">
  <br><sub>Pairing with a PC · by hand: the phone's key line, then each machine's fingerprint</sub>
</p>

## How it works

```
phone ── SSH (Tailscale) ──► machine: hc, plus small Python helpers the app sends over SSH
```

- Nothing is installed on the machines for the app: it sends its small helpers over SSH when it needs them.
- The SSH key is created on the phone and never leaves it. Pairing adds its public key to each machine's
  `authorized_keys` as `restrict,from="100.64.0.0/10"`: accepted only from tailnet addresses, with no port
  forwarding and no terminal (pty), so a lost phone's key opens no tunnel. It still runs commands and transfers
  files. If you lose the phone, delete its line (ending in `sct-<phone>`) from each machine's `authorized_keys`.
- While the app is open it connects to every machine. While it is closed it keeps one connection, to the
  background machine. That machine's `hc` must know your other machines (hc's remote machines), so their sessions
  still reach you.
- The app does not include Google Play services and collects no analytics or crash reports.
- The network permission is used for the SSH connections and, while pairing, one connection to the PC inside your
  tailnet; the network-state permission only to see whether Tailscale is on.

## Reporting a problem

Claude Code changes its record format from time to time. When the app shows a message marked "format
changed", or lines it could not read, the dialog behind that badge has *Copy shape*. It copies field names, types, ids, times,
versions and tool names, never the text. Look it over, then paste it into an issue.

Security problems: please report them privately under the repository's *Security* tab (*Report a vulnerability*),
not in an issue.

Pull requests: see [CONTRIBUTING](../CONTRIBUTING.md) for how they are handled.

## Build from source

JDK 17 or newer and the Android SDK with Platform 37 (`ANDROID_HOME` or `local.properties`), then, at the top of
the repository:

```sh
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test :ssh:test :watch:test
```

A debug build is signed with your own debug key and has the same app ID as the release APK, so Android will not
install one over the other: uninstall the one on the phone first (its settings and pairing go with it).

A release build needs your own signing key in a PKCS#12 store whose key password is the store password:
`SCT_RELEASE_STORE_FILE`, `SCT_RELEASE_KEY_ALIAS` and `SCT_RELEASE_STORE_PASSWORD` in `~/.gradle/gradle.properties`.

Comments in the source cite entries such as `D90`: numbers in the developer's own decision record, which is not
published.
