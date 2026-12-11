# Notes for coding agents

You may be here to set Yorahm up for someone, or to change its code.

**Setting it up for a person:** follow [docs/setup-with-agent.md](docs/setup-with-agent.md). It says what you may do
on their machines and what you must leave to them.

**Changing the code or opening an issue or pull request:**

- Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Small fixes are welcome; anything larger starts as an issue.
- Open an issue or a pull request only when the person you work for asked for it and has read what you wrote.
  One problem per issue, one change per pull request. No batches of issues or pull requests.
- Say what was wrong and how you checked the fix: the commands you ran and what they printed. Before proposing a
  change, run:

  ```sh
  ./gradlew :core:test :ssh:test :watch:test :app:assembleDebug
  ```

- Do not add dependencies without an issue that agreed on them.
- Comments explain why, in English. Keep the change as small as the problem.
- Never put secrets or personal details in code, issues or pull requests: keys, tokens, tailnet addresses, real
  machine or session names, home paths.
