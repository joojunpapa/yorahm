# Yorahm guide

[한국어](guide.ko.md) · [Back to README](../README.md)

## Screens

<table>
  <tr>
    <td align="center" width="50%"><img src="images/photo-sent.png" width="280" alt="A reference picture sent from the phone to Claude Code"><br><sub>Send a picture or file to the agent. It is uploaded to <code>~/yorahm-files</code> on that machine</sub></td>
    <td align="center" width="50%"><img src="images/photo-received.png" width="280" alt="An image from Claude Code shown as a preview on the phone"><br><sub>Pictures the agent makes show up right in the conversation</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="images/model-effort.png" width="280" alt="Model and effort settings for the current session"><br><sub>Model, effort and Ultracode for this session only</sub></td>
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

With the skills from Settings → *6. Claude skills* installed, you can ask Claude Code to open a session in the
pane beside it ("open a child session in a pane on the right") or to show you a file.

Usage bars show Claude's weekly limit, Codex's limits and Antigravity CLI's official quota groups. Claude's 5-hour limit and Fable usage are not shown yet.

## Permissions

When an agent asks for permission and the app can read the window, its card has the same choices as the terminal, in the
terminal's own words: once, not again for commands like this one, or no. A choice that says *don't ask again* or *always
allow* is kept by the agent itself, just as if you had picked it in the terminal. A command that the terminal cuts off
is shown whole where the agent's own record has it. If the app can't read a window, it shows the terminal's text with
arrow keys.

Before it sends, the app checks the agent, the conversation and the input box again. If somebody has begun to write in
the terminal, it sends nothing and says so, and your message comes back into its own box.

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
- **Startup:** Sign-in and folder-trust prompts open in **Terminal view**.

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

Each machine needs an SSH server, `python3` (3.6 or newer) and a program that runs sessions: `hc` at `~/.local/bin/hc`,
or Yorahm's own session runner (installed from Settings → *5. Session runner* on a machine that has neither `hc` nor Herdr).
Install and sign in to Claude Code, [Codex CLI](https://developers.openai.com/codex/cli/) or Antigravity CLI (`agy`) where
you use them. [setup-with-agent.md](setup-with-agent.md) is the same list, written for an agent.

One machine that is always on serves as the *background machine*:

- It keeps alerts coming while the app is closed. If it runs `hc`, it also needs `jq`. Alerts from another machine come
  through it only for sessions in `hc` there, and only if this machine's `hc` knows that machine.
- It is the way in to the others. When the phone can't reach a machine itself, the app goes through the background
  machine, and the list says so: "desk · via server".

### Yorahm's own session runner

On a machine that has neither `hc` nor Herdr, open Settings → *5. Session runner* and tap *Install*.

- **What is placed on the machine:** one Python file at `~/.yorahm/yorahm.py` and a symlink at `~/.local/bin/yorahm`
  (when `~/.local/bin` exists and the name is free). Each session runs as a small process (about 6 MB) with a socket and
  note inside `~/.yorahm/`. No port is opened, no administrator rights are needed and nothing starts by itself.
- **With many sessions:** thirty of them took about 185 MB in our test. `hc` keeps all sessions in one program, some
  20 MB for nine, so it is the lighter choice if you keep many open.
- **Sessions that agents open:** an agent may open other sessions with the `yorahm` command, but can't add options
  that skip permission checks. Settings that you made for the agent yourself apply there as usual. In Settings you can
  allow that for one machine. Such a session runs any command without asking you, so leave it off unless you need it.
- **After a restart:** sessions do not start automatically. Cut-off sessions appear at the top of the list with *Open
  again* and *Remove*. *Open again* goes on with the conversation if the session has noted which one it was, and
  otherwise opens a shell in its folder.
- **Removing:** tap *Remove* in Settings. That ends the sessions of this machine and takes away only what the app has put
  there, also where several machines share a home folder. If the app turned on lingering for you, so that sessions
  survive a logout, the same window offers to turn it off again. Agent conversations and `~/yorahm-files` are kept.

### How the phone reaches them

- **[Tailscale](https://tailscale.com/) on the phone and the machines.** The recommended way: it works at home and away
  from home, and nothing has to be opened. You need an account. Tailscale's servers know your devices and their
  addresses, but not what they say to each other. Android runs one VPN at a time, and this is it.
- **Your own VPN, such as WireGuard.** Works at home and away from home, with no company in between. You set it up
  yourself: the keys, one open UDP port on your router, and a name for your home if its address changes. WireGuard gives
  strangers no answer. It takes Android's one VPN as well.
- **The same Wi-Fi.** Nothing to set up, but away from home nothing can be reached and alerts pause. Let your router
  reserve the machine's address: when it changes, the phone can't find the machine any more.
- **An SSH port that you open on your router.** Works everywhere without a VPN, but everybody on the internet can try to
  log in there. Turn off password logins first (`PasswordAuthentication no` and `KbdInteractiveAuthentication no` in
  that machine's `sshd_config`) and keep its SSH server up to date. The phone's key then works there from anywhere, also
  in the wrong hands.

Neither the app nor its tools change your router or firewall. The pairing tool listens on the PC for two minutes while
you pair.

It is enough when the phone reaches the background machine. The others then need neither the VPN nor an open port, only
an address that the background machine reaches, such as the one they have at home.

A machine may have several addresses. The app tries them in order and only talks to one that shows the machine's own
host key, so another device at the same address is told nothing. Put the VPN's address first: a connection over it
survives leaving the house.

### Through the background machine

The app starts a small relay command there and, through it, a second SSH connection to the other machine. That one is
encrypted between the phone and the other machine, and the app checks that machine's own host key. The background
machine learns which machine is called, when and how much is said. It can delay that or cut it off, but neither read nor
change it. The relay ends with the connection, or within five minutes when the phone vanishes without a word, so nothing
stays behind.

As soon as the phone reaches the other machine itself again, the app moves over. A file that is on its way ends where it
began.

## Pairing

The easy way pairs the phone with all your machines at once from a PC that can already reach them over SSH.

1. On the PC, run `python3 tools/yorahm_pair.py --init`. It takes the machines from `hc machine ls`, asks each of them
   over SSH for its own addresses, drafts `~/.config/yorahm/pair.json` and says what to look over. Without `hc` on the PC
   the draft has only the PC itself: add the other machines by hand. It never overwrites
   a file that is there. The file looks like this:

   ```json
   {
     "hosts": [
       {"name": "desk", "user": "you", "addresses": ["100.x.y.z", "192.168.0.10"]},
       {"name": "server", "user": "you", "addresses": ["100.x.y.z", "192.168.0.11:2222"], "ssh": "server"}
     ],
     "backgroundHost": "server"
   }
   ```

   `ssh` is the PC's SSH alias for that machine; leave it out for the PC itself. `addresses` are what the phone tries,
   with a port when it isn't 22. (A file with one `"address"` still works.) `backgroundHost` should be a machine that
   is always on. The PC must know each machine's host key, that is, `ssh server` must work without a question: the
   phone receives those keys, so nobody has to compare fingerprints by eye.
2. Run `python3 tools/yorahm_pair.py --check`. It looks at every machine the way the app will use it (each address,
   the host key, `hc` or Yorahm's own session program, `python3`; where the background machine has `hc`, also `jq` and
   the other machines in that `hc`) and prints how to fix each missing item. Lines with `!` don't stop you from pairing.
   One of them says that a machine has no session program yet: the app installs one from Settings, after the pairing. It only reads. Repeat until it says *All set*.
3. Run `python3 tools/yorahm_pair.py` in a terminal on the PC. It shows a 6-digit code for 2 minutes. If a machine can
   be reached from the internet, it says so first and asks.
4. In the app, open Settings → *Pair with a PC (easy)*, enter the PC's address and the code, and press *Pair*. If the
   phone and the PC show the same 2-digit number, answer `y` on the PC; if not, `n`.

If the app gets no answer, the PC's firewall may block port 47622. It only has to be open while you pair.

After you change `pair.json`, pair again. The phone's old line on each machine is replaced.

**A lost phone.** `python3 tools/yorahm_pair.py --forget` lists the phones that may log in, and `--forget
yorahm-<phone>` takes that phone's key away from every machine in `pair.json`, whatever the key is called there. Its
fingerprint, as the list shows it, does the same: `--forget SHA256:…`. The app has a new key each time it is installed
anew, and two phones of the same model have the same name, so several keys can be called that. You are then asked
about each; if you can't tell which one is the lost phone's, take them all away and pair the phone that you still have
again. A machine that you have taken out of `pair.json` keeps the key: put it back in first, or delete the line there
by hand. If the phone was in your VPN, remove it there too; with Tailscale, on the *Machines* page of the admin
console.

Do that soon. The key lies encrypted on the phone, but whoever gets at it can run commands and copy files on each of
your machines, just as the app does, and go on from there to everything those machines reach. The line in
`authorized_keys` turns port forwarding off, and that doesn't change this: a command can pass a connection on as well.
What does limit the key is that it works only from your own networks. A machine behind an opened port doesn't have that
limit, and it is a way in to the others.

Or by hand in Settings: add the machines, copy the phone's key line (it starts with `restrict`) into each
`authorized_keys`, and check each machine's fingerprint. That line lets the key in from everywhere. To allow only your
own networks, begin it with `restrict,from="192.168.0.0/24"`, and list the background machine's address too.

<p align="center">
  <img src="images/settings.png" width="280" alt="Settings: pairing with a PC">
  <img src="images/settings-by-hand.png" width="280" alt="Settings by hand: the phone's key line and each machine's fingerprint">
  <br><sub>Pairing with a PC · by hand: the phone's key line, then each machine's fingerprint</sub>
</p>

## How it works

```
phone ── SSH ──► machine: hc, plus small Python helpers the app sends over SSH
```

- On machines that use `hc`, nothing is installed for the app: it sends its small helpers over SSH when it needs them.
  On machines where you choose Yorahm's own session runner in Settings, the app installs `~/.yorahm/yorahm.py` and links
  `~/.local/bin/yorahm` for your account only (see *Yorahm's own session runner* above).
- The SSH key is created on the phone and never leaves it. Pairing adds its public key to each machine's
  `authorized_keys` as `restrict,from="…"`: with no port forwarding and no terminal (pty), and accepted only from the
  networks that your machines are in, so that a phone that comes through one of them is accepted too. With Tailscale
  addresses only, that is `100.64.0.0/10`. The key still runs commands and transfers files; see *A lost phone* above
  for what that means. Its lines end in `yorahm-<phone>` (`sct-<phone>` for a phone paired before 0.2.2).
- If the phone comes from another network, for example a Wi-Fi for guests, add that network to `pair.json` and pair
  again: `"alsoFrom": ["192.168.20.0/24"]`.
- Pairing works over any network. The code itself is never sent: phone and PC prove to each other that they know it
  (J-PAKE, RFC 8236), and what follows is encrypted. Somebody in between can only guess the code, and after three
  wrong ones it is no longer valid.
- While the app is open it connects to every machine, directly where it can and otherwise through the background
  machine. While it is closed it keeps one connection, to the background machine. That machine's `hc` must know your
  other machines (hc's remote machines), so their sessions still reach you.
- When the phone changes networks, a machine may not notice that the old connection is gone. As soon as the phone is
  connected again, the command that the old connection left running there is ended. The old SSH session goes about 15
  minutes later.
- The app does not include Google Play services and collects no analytics or crash reports.
- The network permission is used for the SSH connections and, while pairing, one connection to the PC; the
  network-state permission to see which network and VPN the phone is on. That decides when a machine is
  tried again, and what the app tells you when it can't be reached.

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
