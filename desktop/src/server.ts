// The window's way in: a small HTTP server on 127.0.0.1 serving the built page (app/ui/dist), a JSON API and
// a stream of change notices. Only Llama Chat's own window can use it: it carries a secret cookie that the
// shell sets (src/guard.ts; --dev prints a link that sets it in a normal browser). Changes come only as POSTs
// with an X-Llamachat header from the same origin, so no web page can make them. As in llamatop's server.
//
// The port is kept from one launch to the next (<data>/port): the page's own storage belongs to its origin,
// port included, and a new port each launch would silently forget it.

import { createReadStream, existsSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { createServer as createNetServer } from "node:net";
import { extname, join, normalize, resolve, sep } from "node:path";
import { readAttached } from "./attach.ts";
import type { BrowserPlace } from "./browser.ts";
import { type Core, UserError } from "./core.ts";
import { CSP, guard, newSecret } from "./guard.ts";

const TYPES: Record<string, string> = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".mjs": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".json": "application/json",
  ".woff2": "font/woff2",
};

export interface Served {
  origin: string;
  secret: string;
  close: () => void;
}

function readBody(req: IncomingMessage, limit = 32 << 20): Promise<Buffer> {
  return new Promise((done, reject) => {
    const chunks: Buffer[] = [];
    let n = 0;
    req.on("data", (c: Buffer) => {
      n += c.length;
      if (n > limit) {
        reject(new Error("too large"));
        req.destroy();
      } else chunks.push(c);
    });
    req.on("end", () => done(Buffer.concat(chunks)));
    req.on("error", reject);
  });
}

/** What the window may ask, by name: POST /api/<name> with a JSON body. */
function actions(core: Core): Record<string, (b: Record<string, unknown>) => unknown> {
  const str = (v: unknown) => (typeof v === "string" ? v : "");
  /** Where the browser panel's page goes, in the window's CSS pixels; null while something covers it. */
  const place = (v: unknown): BrowserPlace => {
    const o = v as Record<string, unknown> | null;
    const n = (k: string) => (typeof o?.[k] === "number" && Number.isFinite(o[k]) ? Math.max(0, o[k]) : 0);
    return o && typeof o === "object"
      ? { x: n("x"), y: n("y"), width: n("width"), height: n("height") }
      : null;
  };
  return {
    settings: (b) => core.setSettings(b),
    models: () => core.refreshModels(),
    "server-save": (b) => core.saveServer(b),
    "server-remove": (b) => core.removeServer(str(b.baseUrl)),
    effort: (b) => core.setEffort(str(b.model), str(b.effort)),
    send: (b) =>
      core.send(
        str(b.chat) || null,
        str(b.text),
        readAttached(b.attached),
        Number.isInteger(b.from) ? (b.from as number) : undefined,
      ),
    stop: (b) => core.stop(str(b.chat)),
    "tool-decide": (b) => core.decide(str(b.chat), str(b.call), b.yes === true),
    retry: (b) => core.retry(str(b.chat)),
    "go-on": (b) => core.goOn(str(b.chat)),
    "chat-delete": (b) => core.deleteChat(str(b.chat)),
    "chat-rename": (b) => core.renameChat(str(b.chat), str(b.name)),
    "chat-search": (b) => core.history.search(str(b.query)),
    files: () => core.filesState(),
    "file-read": (b) => core.readFile(str(b.path)),
    "file-delete": (b) => core.deleteFile(str(b.path)),
    "skill-install": (b) => core.installSkill(str(b.data)),
    "skill-manual": (b) => core.setSkillManual(str(b.name), b.manual === true),
    transcribe: async (b) => ({ text: await core.transcribe(Buffer.from(str(b.audio), "base64")) }),
    schedules: () => core.schedulesState(),
    artifacts: () => core.artifactsState(),
    "browser-show": (b) => core.showBrowser(str(b.chat), b.url ? str(b.url) : undefined),
    "browser-view": (b) => core.browserView(str(b.chat)),
    "browser-tab-new": () => core.browserDo("newTab"),
    "browser-tab-pick": (b) => core.browserTab("pickTab", Number(b.tab)),
    "browser-tab-close": (b) => core.browserTab("closeTab", Number(b.tab)),
    "browser-place": (b) => core.browserPlace(place(b.at)),
    "browser-go": (b) => core.browserGo(str(b.input)),
    "browser-close": () => core.browserDo("close"),
    "browser-back": () => core.browserDo("back"),
    "browser-forward": () => core.browserDo("forward"),
    "browser-reload": () => core.browserDo("reload"),
    "browser-external": () => core.browserDo("external"),
    "page-open": (b) => core.openPage(b.artifact ? { artifact: str(b.artifact) } : { path: str(b.path) }),
    "artifact-delete": (b) => core.artifacts.delete(str(b.id)),
    "artifact-use": (b) => core.artifacts.use(str(b.id), Number(b.version)),
    "schedule-enable": (b) => core.schedules.setEnabled(str(b.id), b.enabled === true),
    // not awaited: the answer comes as a notification, and the chat shows it as it's written
    "schedule-run": (b) => void core.schedules.run(str(b.id)),
    "schedule-delete": (b) => core.schedules.remove(str(b.id)),
    "reminder-delete": (b) => core.schedules.dismiss(Array.isArray(b.ids) ? b.ids.map(String) : []),
    "chat-move": (b) => core.moveChat(str(b.chat), b.pinned === true, b.before ? str(b.before) : null),
    agents: (b) => core.setAgents(b),
    // not awaited: the download takes a while, its progress comes with the state
    "agents-install": () => void core.installAdapters().catch(() => {}),
    "ask-skill": () => core.addAskSkill(),
    update: () => core.takeUpdate(),
  };
}

const free = (port: number) =>
  new Promise<boolean>((done) => {
    const probe = createNetServer();
    probe.once("error", () => done(false));
    probe.listen(port, "127.0.0.1", () => probe.close(() => done(true)));
  });

/** The port saved last time while it's still free; else a new free one in 20000–31999 (under every system's ephemeral range), saved. */
export async function keptPort(file: string): Promise<number> {
  const saved = Number(existsSync(file) ? readFileSync(file, "utf8").trim() : 0);
  if (saved && (await free(saved))) return saved;
  for (;;) {
    const p = 20000 + Math.floor(Math.random() * 12000);
    if (await free(p)) {
      writeFileSync(file, String(p));
      return p;
    }
  }
}

export async function serve(core: Core, uiDir: string, wantPort = 0): Promise<Served> {
  const secret = newSecret();
  let port = 0;
  const api = actions(core);
  const streams = new Set<ServerResponse>();

  const send = (res: ServerResponse, code: number, body: unknown, type = "application/json") => {
    res.writeHead(code, { "content-type": type, "cache-control": "no-store" });
    res.end(typeof body === "string" ? body : body === undefined ? "{}" : JSON.stringify(body));
  };

  const off = core.onChange((c) => {
    for (const res of streams) res.write(`data: ${JSON.stringify(c)}\n\n`);
  });
  const beat = setInterval(() => {
    for (const res of streams) res.write(": still here\n\n");
  }, 25_000);
  beat.unref?.();

  const server = createServer((req, res) => {
    void (async () => {
      const refused = guard(req, secret, port);
      if (refused) {
        res.writeHead(refused.status, refused.headers);
        return res.end(refused.body);
      }
      const url = new URL(req.url ?? "/", "http://x");
      const path = decodeURIComponent(url.pathname);

      if (path.startsWith("/api/")) {
        const name = path.slice(5);
        if (req.method === "GET") {
          if (name === "state") return send(res, 200, core.state());
          if (name === "chat") return send(res, 200, core.chat(url.searchParams.get("id") ?? ""));
          if (name === "browser") return send(res, 200, core.browserState());
          if (name === "events") {
            res.writeHead(200, {
              "content-type": "text/event-stream",
              "cache-control": "no-store",
              connection: "keep-alive",
            });
            res.write(`data: ${JSON.stringify({ what: "state" })}\n\n`);
            streams.add(res);
            req.on("close", () => streams.delete(res));
            return;
          }
          return send(res, 404, { error: "not found" });
        }
        const run = api[name];
        if (req.method !== "POST" || !run) return send(res, 404, { error: "not found" });
        if (req.headers["x-llamachat"] !== "1") return send(res, 403, { error: "refused" });
        const text = (await readBody(req)).toString("utf8");
        const body = text ? (JSON.parse(text) as Record<string, unknown>) : {};
        return send(res, 200, (await run(body)) ?? {});
      }

      if (req.method !== "GET" && req.method !== "HEAD") return send(res, 405, { error: "not allowed" });
      const root = resolve(uiDir);
      const file = normalize(join(root, path === "/" ? "index.html" : path));
      if (file !== root && !file.startsWith(root + sep)) return send(res, 403, { error: "refused" });
      if (!existsSync(file) || !statSync(file).isFile()) return send(res, 404, "Not found", "text/plain");
      res.writeHead(200, {
        "content-type": TYPES[extname(file)] ?? "application/octet-stream",
        "content-security-policy": CSP,
        "x-content-type-options": "nosniff",
        // the page's scripts have their content in their name: kept; the page itself is always read again
        "cache-control": path.startsWith("/assets/") ? "max-age=31536000, immutable" : "no-store",
      });
      createReadStream(file).pipe(res);
    })().catch((e: Error) => {
      if (res.headersSent) return res.destroy();
      const mine = e instanceof UserError;
      if (!mine) console.error(e);
      send(res, mine ? 400 : 500, { error: e.message });
    });
  });

  await new Promise<void>((done, reject) => {
    server.once("error", reject);
    server.listen(wantPort, "127.0.0.1", done);
  });
  const addr = server.address();
  port = typeof addr === "object" && addr ? addr.port : wantPort;
  return {
    origin: `http://127.0.0.1:${port}`,
    secret,
    close() {
      off();
      clearInterval(beat);
      for (const res of streams) res.end();
      server.close();
      server.closeAllConnections();
    },
  };
}
