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
