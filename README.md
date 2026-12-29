# Yorahm

[한국어](README.ko.md)

![Android 14+](https://img.shields.io/badge/Android-14%2B-3DDC84)
![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue)

**Your Claude Code, Codex and Antigravity CLI sessions on your phone and Samsung DeX, connected straight to your own machines.**

<p align="center">
  <img src="docs/images/large-screen.png" alt="Yorahm on a large screen: the session list and five conversations in tab groups and split panes">
</p>
<p align="center">
  <img src="docs/images/list.png" width="300" alt="Session list: every session on every machine, grouped by what needs you">
  <img src="docs/images/conversation.png" width="300" alt="A Claude Code session as a conversation, waiting for a permission">
</p>

## Why Yorahm

- **No server in between.** We run no server or relay, and there is no account. Alerts come over the app's own SSH
  connection, not through Firebase or any other push service. Your agents still talk to Anthropic, OpenAI or Google as
  usual.
- **Reads like a chat.** Tool steps fold into one line, permission prompts and questions get buttons, and pictures
  and files go both ways.
- **Made for big screens.** On a tablet or DeX: up to six tab groups, up to four panes per tab, and keyboard
  shortcuts for all of it.
- **Your sessions as they are.** Plain `claude`, `codex` and `agy` in terminals that keep running, with no wrapper
  command. [herdr-core](https://herdr.dev/core/) (`hc`) keeps them, or Yorahm's own small program, which the app can
  install. Sessions from all your machines share one list, the ones waiting for you on top.
- **The key stays on the phone.** The SSH key is made on the phone and never leaves it. Pairing limits it to
  your own networks (Tailscale, another VPN, home) and warns you before it adds the key to a machine where it can't, such
  as one with an opened port. Port forwarding and SSH terminal (PTY) allocation are turned off for it.

## Limits

- Android 14 or newer. There is no iOS app.
- The phone has to reach at least one of your machines: in [Tailscale](https://tailscale.com/) or another VPN, or on the
  same Wi-Fi. Choose one that is always on: alerts while the app is closed come from it, and the app goes through it to
  machines that the phone can't reach itself. Alerts for sessions on the other machines need `hc` on it and on them.
- Yorahm works without `hc`: on a machine that has none, install its own session program from Settings. It takes about
  6 MB of memory for each session, so if you keep many sessions open, `hc` is the lighter choice. Where `hc` is
  installed, Yorahm uses it.
- Claude Code, Codex CLI and Antigravity CLI (`agy`) only. A Codex session already on the shared Codex server can be
  read in the conversation view; type into it from the terminal view ([Codex](docs/guide.md#codex)). In Antigravity
  CLI, per-session model and effort overrides are set when starting a new session ([Antigravity CLI](docs/guide.md#antigravity-cli)).
- New in this version: reaching your machines without Tailscale, and Yorahm's own session program. So far both were tried
  with the Android emulator, virtual machines and one Raspberry Pi, not in long everyday use.
- Tested on Linux only: hc 0.1.21–0.1.23, Claude Code 2.1.333–2.1.358, Codex CLI 0.174–0.179, Antigravity CLI 1.5.32–1.6.4,
  Python 3.10–3.14, Android 16 and 17.
- Early version, not in a store yet.
- Under consideration: ways to use it without self-hosting.

## Get started

**1. Install the app.** Download the APK from [Releases](../../releases/latest) and check it: `sha256sum` should
print the SHA-256 given in the release notes, and `apksigner verify --print-certs yorahm-<version>.apk` should show
this signing certificate:

```
certificate SHA-256 digest: e84fd48388ed46d1c780c25591838ebcf56cc94079565b9c4f2dfdbef87c23e4
```

Or [build it yourself](docs/guide.md#build-from-source) with `./gradlew :app:assembleDebug`.

**2. Set up your machines.** First make sure that the phone can reach them: put it and every machine on the same
Tailscale network, which also works away from home, or use the same Wi-Fi
([other ways, and what each costs](docs/guide.md#how-the-phone-reaches-them)). Sign in to Claude Code, Codex or
Antigravity CLI where you will use them. Then, on a PC that can already SSH into each machine with a key, run:

```sh
git clone https://github.com/joojunpapa/yorahm && cd yorahm
claude "Follow docs/setup-with-agent.md to set up Yorahm on my machines."
```

Codex works too: `codex "..."` with the same sentence. The agent checks each machine, asks before installing
anything, and ends by telling you how to pair.

**3. Pair the phone.** In the app, open Settings → *Pair with a PC (easy)*. On the PC, run
`python3 tools/yorahm_pair.py`, type the PC's address and the 6-digit code into the app and press *Pair*. If the phone
and the PC show the same 2-digit number, answer `y` on the PC; if not, `n`.

On a machine without a session program, tap *Install* in Settings → *5. Session runner*. The app then lists the sessions
of every machine. To do it all without an agent, see [Pairing](docs/guide.md#pairing).

## More

- [Guide](docs/guide.md): screens, Codex, Antigravity CLI, keyboard shortcuts, pairing, how it works, building from source
- [Reporting a problem](docs/guide.md#reporting-a-problem) · [Contributing](CONTRIBUTING.md)
- Security problems: report them privately under the *Security* tab (*Report a vulnerability*), not in an issue.

## License

Copyright (C) 2026 the Yorahm authors. Licensed under the [Apache License 2.0 (Apache-2.0)](LICENSE).
The libraries it includes and their licenses are listed in the app under Settings → *Open-source licenses*.

Yorahm is an independent project, not affiliated with Herdr, Anthropic, OpenAI or Google.
