// Make the Llama Chat in the menu, and the `llama-chat` command, run this checkout (`vp run install-dev`): always
// the code as it is now, on whatever branch is checked out. The launcher rebuilds only when something it is built
// from changed since the last build (this folder's src, shell, app and config, and acp-chat's source, bundled
// in: from npm, or a checkout linked while working on both), so an unchanged checkout starts at once. A build
// that fails (code mid-edit) is logged and the last good build starts.
//   ~/.local/bin/llama-chat                          the launcher (a shell script)
//   ~/.local/share/applications/llama-chat.desktop   the menu entry, pointing at it
// `llama-chat ask` and the other verbs (src/cli.ts) run from the source as it is, on Node: they never rebuild, so
// they don't change a running app's files.
// `vp run install-app` puts the AppImage back (tools/install.ts rewrites both). The app's files (~/.config/Llama
// Chat: settings, chats, the agents' adapters) are the same for both and not touched.

import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import { chmod, copyFile, mkdir, rm, writeFile } from "node:fs/promises";
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { VERBS } from "../src/cli.ts";

const home = process.env.HOME!;
const root = fileURLToPath(new URL("..", import.meta.url)).replace(/\/$/, "");
const bin = `${home}/.local/bin/llama-chat`;
const desktop = `${home}/.local/share/applications/llama-chat.desktop`;
const iconDir = `${home}/.local/share/icons/hicolor/scalable/apps`;

await mkdir(`${home}/.local/bin`, { recursive: true });
await rm(bin).catch(() => {}); // the AppImage's symlink
await writeFile(
  bin,
  `#!/bin/sh
# Llama Chat from the checkout at ${root} (written by its tools/install-dev.ts;
# \`vp run install-app\` there puts the AppImage back). Arguments go to the app (--dev, --no-window), or are the
# command's: llama-chat ask --help.
case "$1" in
${VERBS.join(" | ")})
  export LLAMACHAT_APP="${bin}"
  # over SSH, Node may not be on the PATH
  command -v node >/dev/null 2>&1 || PATH="$PATH:${dirname(process.execPath)}"
  exec node "${root}/app/cli.ts" "$@"
  ;;
esac
cd "${root}" || exit 1
command -v node >/dev/null 2>&1 || export PATH="$PATH:${dirname(process.execPath)}"
export TMPDIR="$HOME/dev/tmp" # never /tmp: it is memory on this machine
mkdir -p "$TMPDIR"
log="\${XDG_STATE_HOME:-$HOME/.local/state}/llama-chat-dev-build.log"
mkdir -p "$(dirname "$log")"
built=dist/app/electron.mjs
# acp-chat's source, bundled in (from npm, or a linked checkout)
acp="$(readlink -f node_modules/@sigmasd/acp-chat)/src"
[ -d "$acp" ] || acp=""
# one build at a time: two \`llama-chat ask\` may start it at once
exec 9>"$log.lock"
command -v flock >/dev/null 2>&1 && flock 9
# rebuilt when something it is built from is newer than the last build; else it starts at once
if [ ! -f "$built" ] || [ ! -f app/ui/dist/index.html ] ||
  [ -n "$(find src shell app $acp package.json vite.config.ts pnpm-lock.yaml -path app/ui/dist -prune -o -type f -newer "$built" -print -quit)" ]; then
  { echo "--- $(date -Is)"; node_modules/.bin/vp build && node_modules/.bin/vp pack; } >"$log" 2>&1 ||
    echo "build failed: starting the last build" >>"$log"
fi
exec 9>&-
exec node_modules/.bin/electron . "$@"
`,
);
await chmod(bin, 0o755);

await mkdir(iconDir, { recursive: true });
await copyFile(`${root}/app/icon.svg`, `${iconDir}/llama-chat.svg`);
// GNOME reads the icon theme's cache, not the folder: only an existing cache is refreshed (making one could
// hide icons other apps install later, as in tools/install.ts)
const hicolor = `${home}/.local/share/icons/hicolor`;
if (existsSync(`${hicolor}/icon-theme.cache`))
  spawnSync("gtk-update-icon-cache", ["-f", "-t", hicolor], { stdio: "ignore" });

await mkdir(`${home}/.local/share/applications`, { recursive: true });
await writeFile(
  desktop,
  `[Desktop Entry]
Type=Application
Name=Llama Chat
Comment=Chat with your own AI models
Exec=${bin} %U
Icon=llama-chat
Terminal=false
StartupWMClass=llama-chat
Categories=Utility;
`,
);
console.log(`Llama Chat in the menu now runs ${root}:\n  ${bin}\n  ${desktop}`);
