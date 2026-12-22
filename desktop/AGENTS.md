Llama Chat's desktop app (Electron + TypeScript), beside the Android app at the repository's root. The two
share formats, not code: a chat file written by one is read by the other (src/history.ts mirrors History.kt).

- Don't format code (no `vp check --fix`, no `vp fmt`): the pre-commit hook does it. Check with `vp lint` and `vp test`.
- Heavy commands run capped, or the machine runs out of memory and everything is killed:
  `systemd-run --user --scope --quiet -p MemoryMax=3G -p MemorySwapMax=0 vp lint`.
- Test the app with its own files moved aside, never on the real ones:
  `node tools/dev.ts --state=<dir>` starts it without Electron and prints a link that opens the window's page in
  a browser; `LLAMACHAT_USERDATA=<dir> electron . --dev --no-window` does the same inside Electron. Tests keep
  their files in node_modules/.cache (tests/_env.ts) and talk to a fake server (tests/_server.ts).
- Never load models on the user's llamatop to test: use the fake server.
- Temporary files go in ~/dev/tmp, never /tmp.
- `src/` has no Electron in it (node:* and web standards only): everything Electron is in `shell/electron/`.
- A change to a format the Android app also reads (chats, settings it may import) changes both apps.
- Packages: `vp run install-app` builds the AppImage and installs it for the user (menu entry, `llama-chat`);
  `vp run dist` also builds the .rpm and .deb (shell/electron/builder.yml). Releases: `desktop-v<version>` tags
  beside the Android app's `v<version>`, never GitHub's "latest" (that's the Android app's), each with its
  hand-written docs/releases/v<version>.md; CI builds and uploads them, and the app updates from them
  (docs/packaging.md, shell/electron/updates.ts). Run the installed copy once on
  scratch data (`LLAMACHAT_USERDATA=<dir> llama-chat --dev --no-window`) after touching the build: the
  calculator's WebAssembly and pdf.js are bundled, and break only there.
- The user's menu entry and `llama-chat` run this checkout (`vp run install-dev`, since 2026-12-16): the
  launcher rebuilds when the sources (or acp-chat's) changed, so what they open is the code as it is now, on
  their real data. `vp run install-app` puts the AppImage back.
- Other AIs and scripts ask the user's models with `llama-chat ask` (src/ask.ts the rules and life of a request,
  src/ask-server.ts the socket, src/cli.ts the command, src/ask-skill.ts the skill; app/cli.ts runs it from the
  checkout). Off by default. A request gets only the tools of its groups, checked when offered and when called: a new
  tool belongs in a group of GROUPS only if it never waits for the user's Allow. Changing a verb or an option changes
  the skill's text too.
- The browser is one session for the app, its tabs per chat (src/tabs.ts, shell/electron/browser.ts). To test beside
  the user's running app, give the copy its own data (`LLAMACHAT_USERDATA`) and `LLAMACHAT_AGENTS_PORT`: theirs has
  the agents' port.
- The model's tools (src/tools.ts) keep the Android app's names and arguments; anything that reaches outside
  the app by itself (opening a link) waits for the user's Allow. read_page never reads this computer or the
  local network (src/web.ts checkUrl).
- The agents (Settings → Agents: Claude Code, Codex, opencode) are acp-chat's gateway, run in an Electron
  utility process (shell/electron/agents.ts, agents-host.ts) only while the user has them on; sharing on the
  tailnet is a second switch, both off by default. `@sigmasd/acp-chat` is pinned to an exact version
  (desktop/docs/packaging.md "acp-chat"). To try them, point
  XDG_DATA_HOME at a scratch folder too (the adapters go in it), and quit the app normally: the gateway ends
  the agents' processes on quit.
