// Llama Chat in Electron. The main process runs the core (src/core.ts: settings, chats, answers streaming in
// from the server) and the small server its window talks to (src/server.ts). All the Electron code is in this
// folder; the rest of the app doesn't know it's there. As in llamatop's shell/electron/main.ts.
//
//   --dev        print a link that opens the window's page in a normal browser (for testing)
//   --no-window  start without opening the window (testing; stop it with Ctrl+C)
//   --background start without a window for `llama-chat ask` (src/cli.ts), and quit a minute after the last answer
//   ask, wait, status, cancel, open, models, tools, skill: the command (src/cli.ts), on Electron's own Node
// LLAMACHAT_USERDATA moves the app's own files (testing: never the real settings, chats and window place).

import {
  app,
  BrowserWindow,
  clipboard,
  dialog,
  Menu,
  nativeTheme,
  Notification,
  safeStorage,
  session,
  shell,
} from "electron";
import { spawnSync } from "node:child_process";
import { createWriteStream, mkdirSync, statSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { socketPath } from "../../src/ask-paths.ts";
import { type AskServer, serveAsks } from "../../src/ask-server.ts";
import { VERBS } from "../../src/cli.ts";
import { copyCommand } from "../../src/command-copy.ts";
import { Core } from "../../src/core.ts";
import { cookieName } from "../../src/guard.ts";
import { keptPort, serve } from "../../src/server.ts";
import type { Theme } from "../../src/settings.ts";
import { agentsHost } from "./agents.ts";
import { appMenu } from "./menu.ts";
import { browser } from "./browser.ts";
import { pages, registerPageScheme } from "./pages.ts";
import { installNow, watchUpdates } from "./updates.ts";
import { openWindow } from "./windows.ts";

// `llama-chat ask …` through the package's own binary: the command, before anything of Electron's starts (no
// display is needed). It starts the app itself when it has to: an AppImage's by its file, not by where it's mounted.
const verbAt = app.isPackaged ? 1 : 2;
if (VERBS.includes(process.argv[verbAt] ?? "")) {
  const cli = join(dirname(fileURLToPath(import.meta.url)), "cli.mjs");
  const { status } = spawnSync(process.execPath, [cli, ...process.argv.slice(verbAt)], {
    stdio: "inherit",
    env: {
      LLAMACHAT_APP: process.env.APPIMAGE ?? process.execPath,
      ...process.env,
      ELECTRON_RUN_AS_NODE: "1",
    },
  });
  process.exit(status ?? 1);
}

/** The application's files: the checkout, or the package (this file is dist/app/electron.mjs in both). */
const APP_DIR = fileURLToPath(new URL("../../", import.meta.url));
const DEV = process.argv.includes("--dev");
const NO_WINDOW = process.argv.includes("--no-window");
const BACKGROUND = process.argv.includes("--background");
/** With no window and nothing to answer, a Llama Chat started for `llama-chat ask` goes after this long. */
const LINGER = 60_000;
const ICON = join(APP_DIR, "app", "icon.png");

if (process.env.LLAMACHAT_USERDATA) app.setPath("userData", process.env.LLAMACHAT_USERDATA);
registerPageScheme();
// Chromium's own log lines: only fatal ones in the package (on GNOME's Wayland it writes one every few frames)
if (app.isPackaged) app.commandLine.appendSwitch("log-level", "3");

let mainWindow: BrowserWindow | null = null;
/** Opens the window, or brings it forward; set once the app is ready. */
let show: (() => void) | null = null;
/** The user opened Llama Chat while it was still starting in the background. */
let wanted = false;
/** Another program's request keeps the app running with no window; then the clock in main() ends it. */
let stay = () => BACKGROUND;

/** A window of the user's besides the main one (an artifact's, or the browser on screen), minimized or not. */
const othersOpen = () =>
  BrowserWindow.getAllWindows().some(
    (w) => w !== mainWindow && !w.isDestroyed() && (w.isVisible() || w.isMinimized()),
  );

/**
 * The main process's output, kept for when something goes wrong (userData/journal.log, restarted past 5 MB):
 * a desktop app's stderr goes nowhere anyone looks. Still printed too, from a terminal.
 */
function journal() {
  const path = join(app.getPath("userData"), "journal.log");
  let big = false;
  try {
    big = statSync(path).size > 5_000_000;
  } catch {
    /* none yet */
  }
  mkdirSync(app.getPath("userData"), { recursive: true });
  const out = createWriteStream(path, { flags: big ? "w" : "a" });
  out.write(`\n--- ${new Date().toISOString()} Llama Chat ${app.getVersion()}\n`);
  for (const level of ["log", "warn", "error"] as const) {
    const print = console[level].bind(console);
    console[level] = (...args: unknown[]) => {
      out.write(`${args.map((a) => (a instanceof Error ? (a.stack ?? a.message) : String(a))).join(" ")}\n`);
      print(...args);
    };
  }
}

const themeSource = (theme: Theme) => (theme === "auto" ? "system" : theme);

async function main() {
  journal();
  Menu.setApplicationMenu(appMenu());
  const ses = session.defaultSession;
  const allowed = new Set(["clipboard-sanitized-write"]);
  // the microphone, for voice input (the composer's button); never the camera
  const microphone = (permission: string, details: { mediaTypes?: string[] }) =>
    permission === "media" && (details.mediaTypes ?? []).every((t) => t === "audio");
  ses.setPermissionRequestHandler((_wc, permission, done, details) =>
    done(allowed.has(permission) || microphone(permission, details as { mediaTypes?: string[] })),
  );
  ses.setPermissionCheckHandler(
    (_wc, permission, _origin, details) =>
      allowed.has(permission) ||
      (permission === "media" && (details as { mediaType?: string }).mediaType === "audio"),
  );

  const data = app.getPath("userData");
  const core = new Core(join(data, "state"));
  // Claude Code, Codex and opencode, while the user has them on (Settings → Agents): a process of their own
  const agents = agentsHost(join(data, "agents"));
  core.appVersion = app.getVersion();
  core.shell = {
    // the key in the system's keyring (GNOME Keyring, KWallet, Keychain, DPAPI); with none, in the file as it is
    protect: (await safeStorage.isAsyncEncryptionAvailable())
      ? {
          encrypt: async (text) => (await safeStorage.encryptStringAsync(text)).toString("base64"),
          decrypt: async (text) => (await safeStorage.decryptStringAsync(Buffer.from(text, "base64"))).result,
        }
      : undefined,
    setTheme: (theme) => (nativeTheme.themeSource = themeSource(theme)),
    // the model's copy_text and open_url (the core checked the address and the user allowed it)
    copy: (text) => clipboard.writeText(text),
    openExternal: (url) => void shell.openExternal(url),
    agents,
    // a scheduled task's answer or a reminder; a click brings the window forward, on the task's chat
    notify: ({ title, body, chat, urgent }) => {
      if (!Notification.isSupported()) return;
      const n = new Notification({
        title,
        body,
        icon: ICON,
        urgency: urgent ? "critical" : "normal",
        timeoutType: urgent ? "never" : "default",
      });
      n.on("click", () => {
        show?.();
        if (chat) core.show(chat);
      });
      n.show();
    },
    installUpdate: installNow,
    // `llama-chat open`, `ask --show`: a window just made shows the chat once its page listens
    front: (chat) => {
      const opening = !mainWindow;
      show?.();
      if (opening)
        mainWindow?.webContents.once("did-finish-load", () => setTimeout(() => core.show(chat), 300));
      else core.show(chat);
    },
  };
  core.shell.pages = pages(core, ICON);
  core.shell.browser = browser({
    icon: ICON,
    file: join(data, "state", "tabs.json"),
    main: () => mainWindow,
    alone: () => !NO_WINDOW && !mainWindow && !othersOpen(),
    answering: (chat) => core.answering(chat),
    changed: () => core.browserChanged(),
  });
  await core.init();
  // other programs' requests (`llama-chat ask`): refused, with why, until the user turns them on
  let asks: AskServer | null = null;
  try {
    asks = await serveAsks(core, socketPath(data));
  } catch (e) {
    console.error(e); // the app works without
  }
  if (app.isPackaged)
    try {
      copyCommand(dirname(fileURLToPath(import.meta.url)), join(data, "command"));
    } catch (e) {
      console.error(e); // the package's own binary runs the command then
    }

  // the same port every launch: the page's own storage belongs to its origin (src/server.ts)
  const served = await serve(core, join(APP_DIR, "app", "ui", "dist"), await keptPort(join(data, "port")));
  await ses.cookies.set({
    url: served.origin,
    name: cookieName(Number(new URL(served.origin).port)),
    value: served.secret,
    httpOnly: true,
    sameSite: "strict",
  });

  // the agents' gateway ends its agents' processes before Llama Chat goes (killed, they'd be left running)
  let agentsEnded = false;
  app.on("before-quit", (e) => {
    core.stopAll();
    if (!agentsEnded && agents.status().state !== "off") {
      e.preventDefault();
      agentsEnded = true;
      void agents.stop().finally(() => app.quit());
      return;
    }
    served.close();
    asks?.close();
  });
  for (const signal of ["SIGINT", "SIGTERM"] as const) process.on(signal, () => app.quit());

  const createWindow = () => {
    const win = openWindow(served.origin, ICON);
    win.on("closed", () => {
      mainWindow = null;
      // the model's browser stays out of sight, a window still: it doesn't keep the app running; another
      // program's request does, until it's answered
      if (!NO_WINDOW && !othersOpen() && !core.asks.busy) app.quit();
    });
    return win;
  };
  show = () => {
    if (!mainWindow) mainWindow = createWindow();
    if (mainWindow.isMinimized()) mainWindow.restore();
    mainWindow.show();
    mainWindow.focus();
  };
  stay = () => core.asks.busy;
  // no window left, for a request's sake: gone once there's been nothing to do for a while
  let idleSince = Date.now();
  if (!NO_WINDOW)
    setInterval(() => {
      if (mainWindow || othersOpen() || core.busy) idleSince = Date.now();
      else if (Date.now() - idleSince >= LINGER) app.quit();
    }, 2000);
  if (DEV) console.log(`Llama Chat: ${served.origin}/?k=${served.secret}`);
  if (wanted || !(NO_WINDOW || BACKGROUND)) mainWindow = createWindow();
  // only a released package looks: offered in the window ("Restart to update", or "is out" where it can't: updates.ts)
  watchUpdates(
    (version) => core.setUpdate({ version, ready: true, page: "" }),
    (version, page) => core.setUpdate({ version, ready: false, page }),
  );
}

/**
 * One Llama Chat: a second launch brings the first forward (two would write the same chats). The new version
 * that "Restart to update" starts is let in once the old one has closed: an AppImage's is started at once by
 * electron-updater (shell/electron/updates.ts), with APPIMAGE_SILENT_INSTALL set, so it waits up to 20 s.
 */
async function onlyOne(): Promise<boolean> {
  const restarted = process.env.APPIMAGE_SILENT_INSTALL === "true";
  delete process.env.APPIMAGE_SILENT_INSTALL;
  for (let i = 0; i < 100; i++) {
    if (app.requestSingleInstanceLock({ restarted, background: BACKGROUND })) return true;
    if (!restarted) return false;
    await new Promise((r) => setTimeout(r, 200));
  }
  return false;
}

// no top-level await here: Electron's ESM entry would never get ready
onlyOne()
  .then((one) => {
    if (!one) return app.quit();
    app.on("window-all-closed", () => {
      if (!NO_WINDOW && !stay()) app.quit();
    });
    // from the start: opened by the user while it starts for `llama-chat ask`, it opens its window once ready
    app.on("second-instance", (_e, _argv, _cwd, data) => {
      const from = data as { restarted?: boolean; background?: boolean } | null;
      // the new version, waiting for this one to close; or another `llama-chat ask` that started it too
      if (from?.restarted || from?.background) return;
      if (show) show();
      else wanted = true;
    });
    return app.whenReady().then(main);
  })
  .catch((e: Error) => {
    console.error(e);
    dialog.showErrorBox("Llama Chat", `Llama Chat could not start: ${e.message}`);
    app.exit(1);
  });
