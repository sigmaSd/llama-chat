// Install the built app for the current user, on Linux (`vp run install-app` builds the AppImage, then runs
// this):
//   ~/.local/share/llama-chat/app/llama-chat.AppImage        the app (it updates itself in place, once a source is set)
//   ~/.local/bin/llama-chat                                a script that starts it, and runs `llama-chat ask`
//                                                          (src/cli.ts) on Node, without starting Electron
//   ~/.local/share/applications/llama-chat.desktop         the menu entry (its window belongs to it)
//   ~/.local/share/icons/hicolor/scalable/apps/llama-chat.svg
// The app's own files (settings, chats) are elsewhere (~/.config/Llama Chat) and are not touched.

import { spawn } from "node:child_process";
import { chmod, copyFile, mkdir, readdir, rm, stat, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { VERBS } from "../src/cli.ts";

/** Does this program run? (false when it is missing) */
const works = (cmd: string, args: string[]) =>
  new Promise<boolean>((resolve) => {
    const child = spawn(cmd, args, { stdio: "ignore" });
    child.on("error", () => resolve(false));
    child.on("close", (code) => resolve(code === 0));
  });

const home = process.env.HOME!;
const packages = fileURLToPath(new URL("../dist/packages/", import.meta.url));
const dest = `${process.env.XDG_DATA_HOME ?? `${home}/.local/share`}/llama-chat/app`;
const appImage = `${dest}/llama-chat.AppImage`;
const bin = `${home}/.local/bin/llama-chat`;
const desktop = `${home}/.local/share/applications/llama-chat.desktop`;
const iconDir = `${home}/.local/share/icons/hicolor/scalable/apps`;

const built = (await readdir(packages).catch(() => []))
  .filter((f) => /^llama-chat-.+\.AppImage$/.test(f))
  .sort();
if (!built.length) {
  console.error("No AppImage in dist/packages: run `vp run install-app`, which builds it first.");
  process.exit(1);
}
const source = join(packages, built.at(-1)!);

await rm(dest, { recursive: true }).catch(() => {}); // the previous build
await mkdir(dest, { recursive: true });
await copyFile(source, appImage);
await chmod(appImage, 0o755);

await mkdir(`${home}/.local/bin`, { recursive: true });
await rm(bin).catch(() => {}); // the previous one, or the checkout's launcher (tools/install-dev.ts)
await writeFile(
  bin,
  `#!/bin/sh
# Llama Chat (written by its tools/install.ts). The command's verbs run on Node when it's there, from the copy the
# app keeps in its data folder (src/command-copy.ts): the AppImage does them too, starting Electron for each.
case "$1" in
${VERBS.join(" | ")})
  cli="\${LLAMACHAT_USERDATA:-\${XDG_CONFIG_HOME:-$HOME/.config}/Llama Chat}/command/cli.mjs"
  if [ -f "$cli" ] && node -e 'process.exit(parseInt(process.versions.node) >= 24 ? 0 : 1)' 2>/dev/null; then
    export LLAMACHAT_APP="${appImage}"
    exec node "$cli" "$@"
  fi
  ;;
esac
exec "${appImage}" "$@"
`,
);
await chmod(bin, 0o755);

await mkdir(iconDir, { recursive: true });
await copyFile(fileURLToPath(new URL("../app/icon.svg", import.meta.url)), `${iconDir}/llama-chat.svg`);
// only refresh an existing cache: creating one could hide icons other apps install later
const hicolor = `${home}/.local/share/icons/hicolor`;
if (
  await stat(`${hicolor}/icon-theme.cache`).then(
    () => true,
    () => false,
  )
) {
  await works("gtk-update-icon-cache", ["-f", "-t", hicolor]);
}

await mkdir(`${home}/.local/share/applications`, { recursive: true });
await writeFile(
  desktop,
  `[Desktop Entry]
Type=Application
Name=Llama Chat
Comment=Chat with your own AI models
Exec=${appImage} %U
Icon=llama-chat
Terminal=false
StartupWMClass=llama-chat
Categories=Utility;
`,
);
console.log(
  `Installed (${built.at(-1)}):\n  ${appImage}\n  ${bin}\n  ${desktop}\n  ${iconDir}/llama-chat.svg`,
);
// the AppImage mounts itself with FUSE (its runtime has libfuse 3 inside, but needs the system's fusermount3);
// without it, it quits at once — from the menu, without a word
if (!(await works("fusermount3", ["-V"])))
  console.warn(
    "Llama Chat will not open yet: the AppImage needs fusermount3, missing here.\n  sudo dnf install fuse3",
  );
