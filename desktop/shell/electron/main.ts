// Llama Chat in Electron. The main process runs the core (src/core.ts: settings, chats, answers streaming in
// from the server) and the small server its window talks to (src/server.ts). All the Electron code is in this
// folder; the rest of the app doesn't know it's there. As in llamatop's shell/electron/main.ts.
//
//   --dev        print a link that opens the window's page in a normal browser (for testing)
//   --no-window  start without opening the window (testing; stop it with Ctrl+C)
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
import { createWriteStream, mkdirSync, statSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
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

/** The application's files: the checkout, or the package (this file is dist/app/electron.mjs in both). */
const APP_DIR = fileURLToPath(new URL("../../", import.meta.url));
const DEV = process.argv.includes("--dev");
const NO_WINDOW = process.argv.includes("--no-window");
const ICON = join(APP_DIR, "app", "icon.png");

if (process.env.LLAMACHAT_USERDATA) app.setPath("userData", process.env.LLAMACHAT_USERDATA);
registerPageScheme();
// Chromium's own log lines: only fatal ones in the package (on GNOME's Wayland it writes one every few frames)
if (app.isPackaged) app.commandLine.appendSwitch("log-level", "3");

let mainWindow: BrowserWindow | null = null;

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
        if (!mainWindow) mainWindow = createWindow();
        if (mainWindow.isMinimized()) mainWindow.restore();
        mainWindow.show();
        mainWindow.focus();
        if (chat) core.show(chat);
      });
      n.show();
    },
    installUpdate: installNow,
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
  });
  for (const signal of ["SIGINT", "SIGTERM"] as const) process.on(signal, () => app.quit());

  const createWindow = () => {
    const win = openWindow(served.origin, ICON);
    win.on("closed", () => {
      mainWindow = null;
      // the model's browser stays out of sight, a window still: it doesn't keep the app running
      if (!NO_WINDOW && !othersOpen()) app.quit();
    });
    return win;
  };
  app.on("second-instance", (_e, _argv, _cwd, data) => {
    if ((data as { restarted?: boolean } | null)?.restarted) return; // the new version, waiting for this one to close
    if (!mainWindow) mainWindow = createWindow();
    if (mainWindow.isMinimized()) mainWindow.restore();
    mainWindow.show();
    mainWindow.focus();
  });
  if (DEV) console.log(`Llama Chat: ${served.origin}/?k=${served.secret}`);
  if (!NO_WINDOW) mainWindow = createWindow();
  // only a released package looks: offered in the window ("Restart to update", or for a .rpm or .deb "is out")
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
    if (app.requestSingleInstanceLock({ restarted })) return true;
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
      if (!NO_WINDOW) app.quit();
    });
    return app.whenReady().then(main);
  })
  .catch((e: Error) => {
    console.error(e);
    dialog.showErrorBox("Llama Chat", `Llama Chat could not start: ${e.message}`);
    app.exit(1);
  });
