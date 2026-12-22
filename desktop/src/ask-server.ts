// The app's side of `llama-chat ask` (src/ask.ts): a small HTTP server on a private Unix socket (a named pipe on
// Windows), in the app's data folder and open to this user alone. Apart from the window's server (src/server.ts),
// which only the window may use. JSON in and out; an error is {error: {code, message}}, its code one of
// AskCode. GET /watch streams a line of JSON per step, then the request as it ended: a command waits on it for
// minutes, and one that's killed meanwhile changes nothing.

import { chmodSync, mkdirSync, rmSync } from "node:fs";
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { dirname } from "node:path";
import { AskError, type AskRequest, type AskRun, stepsOf, toolsList } from "./ask.ts";
import { cloudOf } from "./cloud.ts";
import type { Core } from "./core.ts";
import { choices } from "./thinking.ts";

/** A line of GET /watch. */
export type AskEvent =
  | { type: "status"; text: string }
  | { type: "step"; text: string }
  | { type: "end"; run: AskRun };

const LIMIT = 4 << 20;

async function body(req: IncomingMessage): Promise<Record<string, unknown>> {
  const chunks: Buffer[] = [];
  let n = 0;
  for await (const c of req as AsyncIterable<Buffer>) {
    n += c.length;
    if (n > LIMIT) throw new AskError("usage", "The request is longer than 4 MB");
    chunks.push(c);
  }
  try {
    const b = JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}") as unknown;
    if (b && typeof b === "object" && !Array.isArray(b)) return b as Record<string, unknown>;
  } catch {
    /* said below */
  }
  throw new AskError("usage", "The request isn't JSON");
}

const str = (v: unknown) => (typeof v === "string" ? v : undefined);

export interface AskServer {
  path: string;
  close: () => void;
}

/** Listens on [path] (src/ask-paths.ts). One app has the data folder, so a socket left there is a dead one's. */
export async function serveAsks(core: Core, path: string): Promise<AskServer> {
  const asks = core.asks;
  const open = new Set<ServerResponse>();

  /** Streams the request's steps until it's over, or the command goes. */
  const watch = (res: ServerResponse, id: string) => {
    const chat = asks.find(id);
    const send = (e: AskEvent) => res.write(`${JSON.stringify(e)}\n`);
    res.writeHead(200, { "content-type": "application/x-ndjson" });
    let steps = 0;
    let status = "";
    const look = () => {
      if (res.writableEnded) return;
      const run = asks.run(chat);
      const over = run.status !== "queued" && run.status !== "running";
      if (!over) {
        const calls = stepsOf(chat).filter((s) => s.state !== "Streaming" && s.state !== "Waiting");
        for (const s of calls.slice(steps)) send({ type: "step", text: s.label });
        steps = Math.max(steps, calls.length);
        const now =
          run.status === "queued" ? "Waiting for another request to finish…" : (core.statusOf(chat.id) ?? "");
        if (now && now !== status) send({ type: "status", text: now });
        status = now;
        return;
      }
      off();
      clearInterval(beat);
      send({ type: "end", run });
      res.end();
    };
    const off = core.onChange((c) => {
      if (c.what === "chat" && c.id === chat.id) look();
    });
    // a deleted chat says nothing more: looked at now and then too
    const beat = setInterval(look, 2000);
    res.on("close", () => {
      off();
      clearInterval(beat);
    });
    look();
  };

  const answer = async (req: IncomingMessage, res: ServerResponse): Promise<unknown> => {
    const url = new URL(req.url ?? "/", "http://x");
    const id = url.searchParams.get("id") ?? "";
    const what = `${req.method} ${url.pathname}`;
    // nothing is said of the chats, not even that they're there, while the user has it off
    if (what !== "GET /hello") asks.allowed();
    switch (what) {
      case "GET /hello":
        return { version: core.appVersion, on: core.settings.ask };
      case "POST /ask": {
        const b = await body(req);
        const r: AskRequest = {
          prompt: str(b.prompt) ?? "",
          model: str(b.model),
          tools: Array.isArray(b.tools) ? b.tools.map(String) : undefined,
          effort: str(b.effort),
          from: str(b.from),
          chat: str(b.chat),
          show: b.show === true,
        };
        return asks.start(r);
      }
      case "GET /run": {
        const chat = asks.find(id);
        return { ...asks.run(chat), ...(url.searchParams.has("trace") ? { steps: asks.steps(chat) } : {}) };
      }
      case "GET /runs":
        return asks.recent();
      case "GET /watch":
        return watch(res, id);
      case "POST /cancel":
        return asks.cancel(id);
      case "POST /open": {
        const chat = asks.find(id);
        core.shell.front?.(chat.id);
        return asks.run(chat);
      }
      case "GET /models": {
        const models = await core.listedModels();
        const usual = core.askModel();
        if (!models.some((m) => m.kind !== "transcribe") && core.missing())
          throw new AskError("no-model", `No server lists a model right now. ${core.missing()}`);
        return models
          .filter((m) => m.kind !== "transcribe")
          .map((m) => ({
            id: m.id,
            title: m.title,
            server: m.where,
            cloud: cloudOf(m) || null,
            ready: m.ready,
            efforts: choices(m).filter(Boolean),
            default: m === usual,
          }));
      }
      case "GET /tools":
        return toolsList(core.settings.askFiles);
      default:
        throw new AskError("usage", `There is no ${what}`);
    }
  };

  const server = createServer((req, res) => {
    open.add(res);
    res.on("close", () => open.delete(res));
    answer(req, res).then(
      (out) => {
        if (out === undefined || res.headersSent) return;
        res.writeHead(200, { "content-type": "application/json" });
        res.end(JSON.stringify(out));
      },
      (e: unknown) => {
        if (!(e instanceof AskError)) console.error(e);
        if (res.headersSent) return res.destroy();
        const error =
          e instanceof AskError
            ? { code: e.code, message: e.message }
            : { code: "failed", message: e instanceof Error ? e.message : String(e) };
        res.writeHead(400, { "content-type": "application/json" });
        res.end(JSON.stringify({ error }));
      },
    );
  });

  const pipe = path.startsWith("\\\\");
  if (!pipe) {
    mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
    rmSync(path, { force: true });
  }
  await new Promise<void>((done, reject) => {
    server.once("error", reject);
    // private from the moment it's there
    const umask = pipe ? 0 : process.umask(0o177);
    server.listen(path, done);
    if (!pipe) process.umask(umask);
  });
  if (!pipe) chmodSync(path, 0o600);
  return {
    path,
    close() {
      for (const res of open) res.destroy();
      server.close();
    },
  };
}
