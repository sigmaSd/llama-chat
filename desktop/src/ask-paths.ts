// Where `llama-chat ask` finds the running app: a private socket in the app's data folder. Worked out the same
// way by the app (shell/electron/main.ts, which knows its folder from Electron) and by the command (src/cli.ts,
// on plain Node), so there's nothing to look up: no port, no key. Only the user can open it (mode 0600).

import { createHash } from "node:crypto";
import { homedir } from "node:os";
import { join } from "node:path";

/** Electron's userData for this app (package.json's productName), unless LLAMACHAT_USERDATA moved it. */
export function userData(env = process.env, platform = process.platform, home = homedir()): string {
  if (env.LLAMACHAT_USERDATA) return env.LLAMACHAT_USERDATA;
  const name = "Llama Chat";
  if (platform === "win32") return join(env.APPDATA || join(home, "AppData", "Roaming"), name);
  if (platform === "darwin") return join(home, "Library", "Application Support", name);
  return join(env.XDG_CONFIG_HOME || join(home, ".config"), name);
}

/**
 * The socket of the app whose data is in [data]. A socket's path is at most 107 bytes long (103 on macOS): a
 * longer folder's is in the user's home instead, by a short name. On Windows, a named pipe.
 */
export function socketPath(data: string, platform = process.platform, home = homedir()): string {
  const short = createHash("sha256").update(data).digest("hex").slice(0, 16);
  if (platform === "win32") return `\\\\.\\pipe\\llama-chat-${short}`;
  const path = join(data, "ask.sock");
  return Buffer.byteLength(path) <= 100 ? path : join(home, ".llama-chat", `${short}.sock`);
}
