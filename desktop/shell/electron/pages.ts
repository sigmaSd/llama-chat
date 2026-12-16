// The model's pages and the user's artifacts in Electron, as Android's browser and ArtifactActivity show them.
// They're the model's code, so they never run where the app's own page does: a session of their own
// (partition "pages": no cookie of the app's, their own storage), served by a protocol of their own,
// llamachat-page://, at a host per kind so each has its own origin —
//   files/<path>   a page of the model's storage (src/files.ts)
//   a-<id>/<path>  an artifact's version in use (src/artifacts.ts): its localStorage is its own
//   frame/?…       our window chrome around either (a title bar, as every window of the app has)
// Each page gets `window.llamachat` (src/pages.ts), answered here through Core.pageCall. check() opens a page
// out of sight and reads it back for the model (open_page): its text, script errors and files that didn't load.

import { BrowserWindow, nativeTheme, protocol, session, shell } from "electron";
import { readFileSync } from "node:fs";
import type { Core } from "../../src/core.ts";
import { BRIDGE, mime, resolve, withShim } from "../../src/pages.ts";

const SCHEME = "llamachat-page";
const PARTITION = "persist:pages";
const BAR = 36;

/** Before the app is ready (Electron's rule): pages are standard, secure origins that may fetch. */
export function registerPageScheme() {
  protocol.registerSchemesAsPrivileged([
    { scheme: SCHEME, privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } },
  ]);
}

const colors = () =>
  nativeTheme.shouldUseDarkColors
    ? { bar: "#262a30", text: "#eceff4", bg: "#1b1d21", faint: "#9aa3ae" }
    : { bar: "#ebeff5", text: "#14171b", bg: "#f7f9fc", faint: "#5c6672" };

const escape = (s: string) =>
  s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);

/** Our title bar over the page: dragged to move the window, the page below in a frame at its own origin. */
function frame(src: string, title: string): string {
  const c = colors();
  return `<!doctype html><html><head><meta charset="utf-8"><title>${escape(title)}</title>
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; frame-src ${SCHEME}:">
<style>html,body{margin:0;height:100%;overflow:hidden;background:${c.bg};font:13px system-ui,sans-serif}
body{display:flex;flex-direction:column}
header{flex:none;height:${BAR}px;display:flex;align-items:center;padding:0 12px;background:${c.bar};color:${c.text};
-webkit-app-region:drag;user-select:none;padding-right:max(12px,calc(100vw - env(titlebar-area-x,0px) - env(titlebar-area-width,100vw) + 12px))}
header span{overflow:hidden;white-space:nowrap;text-overflow:ellipsis;font-weight:600}
iframe{flex:1;border:0;width:100%;background:#fff}</style></head>
<body><header><span>${escape(title)}</span></header><iframe src="${escape(src)}" allow="clipboard-write; fullscreen; autoplay"></iframe></body></html>`;
}

export interface Pages {
  /** Opens a page of the storage, or an artifact, in a window of its own. */
  open: (target: { path: string } | { artifact: string }) => void;
  /** Loads a page out of sight and reads it back for the model. */
  check: (path: string) => Promise<string>;
}

export function pages(core: Core, icon: string): Pages {
  const ses = session.fromPartition(PARTITION);
  ses.setPermissionRequestHandler((_wc, permission, done) =>
    done(permission === "clipboard-sanitized-write" || permission === "fullscreen"),
  );
  /** Addresses that answered 404 lately, for check() to report. */
  let missing: { url: string; at: number }[] = [];

  ses.protocol.handle(SCHEME, async (request) => {
    const url = new URL(request.url);
    const host = url.hostname;
    if (url.pathname.startsWith(BRIDGE) && request.method === "POST") {
      const artifact = host.startsWith("a-") ? core.artifacts.get(host.slice(2)) : undefined;
      try {
        const body = JSON.parse((await request.text()) || "{}") as Record<string, unknown>;
        const result = await core.pageCall(url.pathname.slice(BRIDGE.length), body, artifact?.name);
        return Response.json({ result });
      } catch (e) {
        return Response.json({ error: e instanceof Error ? e.message : String(e) });
      }
    }
    if (host === "frame") {
      const src = url.searchParams.get("src") ?? "";
      if (!src.startsWith(`${SCHEME}://`)) return new Response("Not found", { status: 404 });
      return new Response(frame(src, url.searchParams.get("title") ?? ""), {
        headers: { "content-type": "text/html; charset=utf-8" },
      });
    }
    let root: string | null = null;
    if (host === "files") root = core.files.root;
    else if (host.startsWith("a-")) {
      const a = core.artifacts.get(host.slice(2));
      if (a) root = core.artifacts.dir(a.id, a.version);
    }
    const file = root && resolve(root, url.pathname);
    if (!file) {
      missing = [...missing.slice(-50), { url: request.url, at: Date.now() }];
      return new Response("Not found", { status: 404 });
    }
    const type = mime(file);
    const headers = {
      "content-type": type.startsWith("text/") ? `${type}; charset=utf-8` : type,
      "cache-control": "no-store",
    };
    if (type === "text/html") return new Response(withShim(readFileSync(file, "utf8")), { headers });
    return new Response(readFileSync(file), { headers });
  });

  const lock = (win: BrowserWindow) => {
    const wc = win.webContents;
    // links to the web open in the user's browser; the page itself stays a page of ours
    wc.setWindowOpenHandler(({ url }) => {
      if (/^https?:\/\//.test(url)) void shell.openExternal(url);
      return { action: "deny" };
    });
    wc.on("will-navigate", (e, url) => {
      if (!url.startsWith(`${SCHEME}:`)) e.preventDefault();
    });
    wc.on("will-frame-navigate", (e) => {
      if (!e.url.startsWith(`${SCHEME}:`) && !e.url.startsWith("about:")) {
        e.preventDefault();
        if (/^https?:\/\//.test(e.url)) void shell.openExternal(e.url);
      }
    });
  };

  const fileUrl = (path: string) =>
    `${SCHEME}://files/${core.files.clean(path).split("/").map(encodeURIComponent).join("/")}`;

  return {
    open(target) {
      let src: string;
      let title: string;
      if ("artifact" in target) {
        const a = core.artifacts.get(target.artifact);
        if (!a) return;
        src = `${SCHEME}://a-${a.id}/${a.entry.split("/").map(encodeURIComponent).join("/")}`;
        title = `${a.icon ? `${a.icon} ` : ""}${a.name}`;
      } else {
        src = fileUrl(target.path);
        title = core.files.clean(target.path);
      }
      const c = colors();
      const win = new BrowserWindow({
        width: 960,
        height: 760,
        title,
        icon,
        show: false,
        backgroundColor: c.bg,
        autoHideMenuBar: true,
        titleBarStyle: "hidden",
        ...(process.platform === "darwin"
          ? {}
          : { titleBarOverlay: { color: c.bar, symbolColor: c.text, height: BAR } }),
        webPreferences: {
          partition: PARTITION,
          sandbox: true,
          contextIsolation: true,
          nodeIntegration: false,
        },
      });
      lock(win);
      win.once("ready-to-show", () => win.show());
      void win.loadURL(
        `${SCHEME}://frame/?src=${encodeURIComponent(src)}&title=${encodeURIComponent(title)}`,
      );
    },

    async check(path) {
      const url = fileUrl(path);
      const since = Date.now();
      const win = new BrowserWindow({
        show: false,
        width: 1000,
        height: 800,
        webPreferences: {
          partition: PARTITION,
          sandbox: true,
          contextIsolation: true,
          nodeIntegration: false,
        },
      });
      lock(win);
      const errors: string[] = [];
      win.webContents.on("console-message", (e: unknown, ...rest: unknown[]) => {
        // Electron 35+: one event with level "error"; before, (event, level 3, message, line, source)
        const ev = e as { level?: string | number; message?: string; lineNumber?: number };
        const level = typeof ev.level !== "undefined" ? ev.level : rest[0];
        const message = ev.message ?? String(rest[1] ?? "");
        if (level === "error" || level === 3) errors.push(message.slice(0, 300));
      });
      win.webContents.on("render-process-gone", () => errors.push("The page crashed."));
      try {
        await Promise.race([
          win.loadURL(url),
          new Promise((_, fail) =>
            setTimeout(() => fail(new Error("the page took over 15 s to load")), 15_000),
          ),
        ]);
        // its scripts draw the page after it loads
        await new Promise((r) => setTimeout(r, 1500));
        const read = (await win.webContents.executeJavaScript(
          "({title: document.title, text: document.body ? document.body.innerText : ''})",
        )) as { title: string; text: string };
        const lost = missing
          .filter((m) => m.at >= since)
          .map((m) => decodeURI(m.url.replace(`${SCHEME}://`, "")));
        const text = read.text.trim();
        return [
          read.title ? `Title: ${read.title}` : "",
          text
            ? text.slice(0, 12_000) + (text.length > 12_000 ? "\n[…the rest left out]" : "")
            : "(The page shows no text.)",
          errors.length ? `\n[Script errors:\n${[...new Set(errors)].slice(0, 10).join("\n")}]` : "",
          lost.length ? `\n[Files that didn't load: ${[...new Set(lost)].slice(0, 10).join(", ")}]` : "",
        ]
          .filter(Boolean)
          .join("\n");
      } finally {
        win.destroy();
      }
    },
  };
}
