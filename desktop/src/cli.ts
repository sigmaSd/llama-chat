// The `llama-chat` command's verbs: ask a model of the user's from a terminal, a script or another AI, through the
// running app (src/ask-server.ts), which is started in the background when it's closed. Plain Node: no Electron,
// nothing of the app's core, so it starts at once and works over SSH. The answer goes to stdout, everything else
// to stderr, the id first: an agent's shell often cuts a command off after 2 minutes, and `wait <id>` takes it up
// again (the answer doesn't stop with the command).
//
// app/cli.ts runs it. In the package the app's own binary hands these verbs over (shell/electron/main.ts); from
// the checkout, the launcher does (tools/install-dev.ts). LLAMACHAT_APP is what starts the app.

import { spawn, spawnSync } from "node:child_process";
import { existsSync, readFileSync, readlinkSync } from "node:fs";
import { request as httpRequest } from "node:http";
import { join } from "node:path";
import { parseArgs } from "node:util";
import type { AskCode, AskRun, AskStep } from "./ask.ts";
import { socketPath, userData } from "./ask-paths.ts";
import type { AskEvent } from "./ask-server.ts";
import { install, SKILL } from "./ask-skill.ts";

export const VERBS = ["ask", "wait", "status", "cancel", "open", "models", "tools", "skill"];

/** Set for the agents Llama Chat runs itself (shell/electron/agents.ts): one asking Llama Chat could go round forever. */
export const INSIDE = "LLAMACHAT_INSIDE";

export const EXIT = {
  ok: 0,
  failed: 1,
  usage: 2,
  unreachable: 3,
  model: 4,
  cancelled: 5,
  running: 6,
} as const;

const CODES: Record<AskCode, number> = {
  off: EXIT.unreachable,
  unreachable: EXIT.unreachable,
  loop: EXIT.unreachable,
  usage: EXIT.usage,
  "not-allowed": EXIT.usage,
  "unknown-chat": EXIT.usage,
  "still-running": EXIT.running,
  "unknown-model": EXIT.model,
  "ambiguous-model": EXIT.model,
  "no-model": EXIT.model,
  failed: EXIT.failed,
};

const HELP = `Ask your models through Llama Chat.

  llama-chat ask [options] "question"
      --model <name>      opus, claude/opus, gemma… (default: the one picked in Settings)
      --tools <a,b>       web, browser, calculate (the default); files, clipboard, reminders if allowed
      --no-tools          answer from what it knows
      --effort <level>    how hard it thinks (llama-chat models lists the levels; default: Settings)
      --from <name>       who asks, shown in the app ("Claude Code")
      --chat <id>         go on in the chat of an earlier ask
      --stdin             read text from stdin, after the question
      --json              the answer with its id, status, model, sources and times
      --trace             with --json: each step it took
      --detach            print the id and don't wait
      --timeout <s>       stop waiting after so many seconds (the answer goes on)
      --show              bring Llama Chat up at the chat
  llama-chat wait <id> [--json] [--trace] [--timeout <s>]
  llama-chat status [<id>] [--json]
  llama-chat cancel <id>
  llama-chat open <id>
  llama-chat models [--json]
  llama-chat tools [--json]
  llama-chat skill [--install]    what tells other AIs how to use this

Exit codes: 0 answered, 1 failed, 2 wrong options, 3 off or not reachable, 4 no such model (or several),
5 cancelled, 6 still running.`;

export interface Io {
  out: (text: string) => void;
  err: (text: string) => void;
  stdin: () => Promise<string>;
  env: NodeJS.ProcessEnv;
}

class Fail extends Error {
  code: AskCode;
  constructor(code: AskCode, message: string) {
    super(message);
    this.code = code;
  }
}

/** One request to the app: its JSON, or each line of a stream as it comes. */
function call<T>(
  path: string,
  method: "GET" | "POST",
  route: string,
  body?: unknown,
  onLine?: (line: string) => void,
  signal?: AbortSignal,
): Promise<T> {
  return new Promise((done, reject) => {
    const req = httpRequest(
      { socketPath: path, method, path: route, headers: { "content-type": "application/json" }, signal },
      (res) => {
        let text = "";
        res.setEncoding("utf8");
        res.on("data", (c: string) => {
          text += c;
          if (!onLine || res.statusCode !== 200) return;
          const lines = text.split("\n");
          text = lines.pop()!;
          for (const l of lines) if (l) onLine(l);
        });
        res.on("error", reject);
        res.on("end", () => {
          if (onLine && res.statusCode === 200) return done(undefined as T);
          try {
            const j = JSON.parse(text) as T & { error?: { code: AskCode; message: string } };
            if (res.statusCode !== 200 && j.error) reject(new Fail(j.error.code, j.error.message));
            else done(j);
          } catch {
            reject(new Fail("failed", "Llama Chat's answer can't be read"));
          }
        });
      },
    );
    req.on("error", reject);
    req.end(body === undefined ? undefined : JSON.stringify(body));
  });
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** The app answers on its socket. */
const answers = (path: string) =>
  call(path, "GET", "/hello").then(
    () => true,
    () => false,
  );

/** An app has this data folder open: Chromium's lock there names its process (Linux and macOS). */
function appRuns(data: string): boolean {
  try {
    const pid = Number(/-(\d+)$/.exec(readlinkSync(join(data, "SingletonLock")))?.[1]);
    process.kill(pid, 0);
    return true;
  } catch (e) {
    return (e as NodeJS.ErrnoException).code === "EPERM";
  }
}

/** Off in the settings, as far as the file tells (the app writes it): no need to start the app to hear it. */
function isOff(data: string): boolean {
  const file = join(data, "state", "settings.json");
  if (!existsSync(file)) return true;
  try {
    return (JSON.parse(readFileSync(file, "utf8")) as { ask?: unknown }).ask !== true;
  } catch {
    return false; // being written: the app will say
  }
}

/**
 * What the app is started with: the caller's environment without what belongs to the agent calling (its session,
 * its keys, which the app's own agents would take for theirs), and with the desktop's display when there is none
 * (over SSH, or from a service).
 */
export function appEnv(env: NodeJS.ProcessEnv, desktop: () => Record<string, string>): NodeJS.ProcessEnv {
  const out: NodeJS.ProcessEnv = {};
  const theirs =
    /^(CLAUDECODE$|CLAUDE_CODE_|CLAUDE_AGENT|ANTHROPIC_|CODEX_(?!HOME$)|OPENCODE|ELECTRON_RUN_AS_NODE$|NODE_OPTIONS$)/;
  for (const [k, v] of Object.entries(env)) if (!theirs.test(k)) out[k] = v;
  if (process.platform === "linux" && !out.DISPLAY && !out.WAYLAND_DISPLAY) Object.assign(out, desktop());
  // a terminal's own session is "tty": Electron would look for X11 only
  if (out.WAYLAND_DISPLAY && !/^(wayland|x11)$/.test(out.XDG_SESSION_TYPE ?? ""))
    out.XDG_SESSION_TYPE = "wayland";
  return out;
}

/** The user's desktop session, as systemd knows it: its display, and what the keyring and notifications need. */
function desktopSession(): Record<string, string> {
  const r = spawnSync("systemctl", ["--user", "show-environment"], { encoding: "utf8", timeout: 5000 });
  const out: Record<string, string> = {};
  for (const line of (r.stdout ?? "").split("\n")) {
    const at = line.indexOf("=");
    const name = line.slice(0, at);
    // not XDG_CONFIG_HOME and the like: where the app's data is, is the caller's to say
    if (
      /^(DISPLAY|WAYLAND_DISPLAY|XAUTHORITY|DBUS_SESSION_BUS_ADDRESS|XDG_(RUNTIME_DIR|SESSION_TYPE|SESSION_DESKTOP|CURRENT_DESKTOP|DATA_DIRS))$/.test(
        name,
      )
    )
      out[name] = line.slice(at + 1);
  }
  return out;
}

/** The running app's socket; starts the app in the background when it's closed. */
async function reach(io: Io): Promise<string> {
  const data = userData(io.env);
  const path = socketPath(data);
  if (await answers(path)) return path;
  if (isOff(data))
    throw new Fail(
      "off",
      "Llama Chat doesn't take requests from other programs: the user can turn it on in Llama Chat (Settings → Other AIs)",
    );
  const wait = async (ms: number, gone?: () => boolean) => {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      await sleep(200);
      if (await answers(path)) return true;
      if (gone?.()) return false;
    }
    return false;
  };
  // it may just be starting; one from before this command never answers
  if (appRuns(data)) {
    if (await wait(20_000)) return path;
    throw new Fail(
      "unreachable",
      "Llama Chat is open but doesn't answer: an older version, maybe. Close it and open it again",
    );
  }
  const app = io.env.LLAMACHAT_APP;
  if (!app) throw new Fail("unreachable", "Llama Chat isn't open: open it first");
  const env = appEnv(io.env, desktopSession);
  if (process.platform === "linux" && !env.DISPLAY && !env.WAYLAND_DISPLAY)
    throw new Fail(
      "unreachable",
      "Llama Chat isn't open, and there's no desktop to open it on: sign in on that computer first",
    );
  io.err("Starting Llama Chat in the background…");
  let failed = "";
  const child = spawn(app, ["--background"], { detached: true, stdio: "ignore", env });
  child.on("error", (e) => (failed = e.message));
  child.on("exit", (code) => {
    if (code) failed = `it ended with code ${code}`;
  });
  child.unref();
  // from the checkout, it may be built first
  if (await wait(90_000, () => failed !== "")) return path;
  throw new Fail("unreachable", `Llama Chat didn't start${failed ? `: ${failed}` : " in time"}`);
}

/** The answer, or what became of it, and the exit code that says so. */
function finish(run: AskRun & { steps?: AskStep[] }, json: boolean, io: Io): number {
  if (json) io.out(JSON.stringify(run, null, 2));
  else if (run.status === "done") io.out(run.answer);
  else if (run.answer && run.status !== "queued" && run.status !== "running") io.out(run.answer);
  switch (run.status) {
    case "done":
      return EXIT.ok;
    case "cancelled":
      io.err("Cancelled, here or in Llama Chat: what was written so far, if anything, is above.");
      return EXIT.cancelled;
    case "queued":
    case "running":
      io.err(`Still running: llama-chat wait ${run.id}`);
      return EXIT.running;
    default:
      io.err(`Failed: ${run.error ?? run.status}`);
      return EXIT.failed;
  }
}

/** Waits for a request's end, its steps on stderr meanwhile. */
async function follow(
  path: string,
  id: string,
  o: { json: boolean; trace: boolean; timeout: number | null },
  io: Io,
): Promise<number> {
  const q = `id=${encodeURIComponent(id)}`;
  let ended = false;
  const stop = new AbortController();
  const timer = o.timeout === null ? undefined : setTimeout(() => stop.abort(), o.timeout * 1000);
  let cut: unknown;
  try {
    await call(
      path,
      "GET",
      `/watch?${q}`,
      undefined,
      (line) => {
        const e = JSON.parse(line) as AskEvent;
        if (e.type === "end") ended = true;
        else io.err(`· ${e.text}`);
      },
      stop.signal,
    );
  } catch (e) {
    if (e instanceof Fail) throw e;
    cut = e;
  } finally {
    clearTimeout(timer);
  }
  if (!ended && !stop.signal.aborted) {
    if (!(await answers(path)))
      throw new Fail("unreachable", `Llama Chat was closed before the answer was done (${id})`);
    if (cut) throw cut instanceof Error ? cut : new Error("The connection to Llama Chat was cut");
  }
  return finish(await call<AskRun>(path, "GET", `/run?${q}${o.trace ? "&trace" : ""}`), o.json, io);
}

/** Who's asking, when they don't say: the agents leave their mark in the environment. */
const caller = (env: NodeJS.ProcessEnv) =>
  env.CLAUDECODE
    ? "Claude Code"
    : env.CODEX_THREAD_ID || env.CODEX_SANDBOX
      ? "Codex"
      : env.OPENCODE
        ? "opencode"
        : "Terminal";

const minutes = (ms: number) =>
  ms < 90_000 ? `${Math.round(ms / 1000)} s` : `${Math.round(ms / 60_000)} min`;

async function verb(argv: string[], io: Io): Promise<number> {
  const name = argv[0] ?? "";
  let parsed;
  try {
    parsed = parseArgs({
      args: argv.slice(1),
      allowPositionals: true,
      options: {
        model: { type: "string", short: "m" },
        tools: { type: "string" },
        "no-tools": { type: "boolean" },
        effort: { type: "string" },
        from: { type: "string" },
        chat: { type: "string" },
        stdin: { type: "boolean" },
        json: { type: "boolean" },
        trace: { type: "boolean" },
        detach: { type: "boolean" },
        timeout: { type: "string" },
        show: { type: "boolean" },
        install: { type: "boolean" },
        help: { type: "boolean", short: "h" },
      },
    });
  } catch (e) {
    throw new Fail("usage", `${e instanceof Error ? e.message : String(e)}\n(llama-chat ask --help)`);
  }
  const { values: v, positionals: words } = parsed;
  if (v.help || !VERBS.includes(name)) {
    io.out(HELP);
    return VERBS.includes(name) || v.help ? EXIT.ok : EXIT.usage;
  }
  if (name === "skill") {
    if (!v.install) io.out(SKILL);
    else io.out(`Added:\n${install().join("\n")}`);
    return EXIT.ok;
  }
  if (io.env[INSIDE])
    throw new Fail("loop", "This AI is already running inside Llama Chat: it can't ask Llama Chat again");
  const timeout = v.timeout === undefined ? null : Number(v.timeout);
  if (timeout !== null && !(timeout > 0)) throw new Fail("usage", "--timeout takes a number of seconds");
  const how = { json: v.json === true, trace: v.trace === true, timeout };
  const id = () => {
    if (words.length !== 1) throw new Fail("usage", `Give one id: llama-chat ${name} <id>`);
    return words[0]!;
  };
  const q = (i: string) => `id=${encodeURIComponent(i)}`;

  switch (name) {
    case "ask": {
      if (v.tools !== undefined && v["no-tools"])
        throw new Fail("usage", "--tools and --no-tools don't go together");
      const piped = v.stdin ? await io.stdin() : "";
      const prompt = [words.join(" "), piped].filter((t) => t.trim()).join("\n\n");
      if (!prompt) throw new Fail("usage", 'Say what to ask: llama-chat ask "…" (or --stdin)');
      const path = await reach(io);
      const run = await call<AskRun>(path, "POST", "/ask", {
        prompt,
        model: v.model,
        tools: v["no-tools"] ? [] : v.tools?.split(","),
        effort: v.effort,
        from: v.from ?? caller(io.env),
        chat: v.chat,
        show: v.show === true,
      });
      if (v.detach) {
        if (how.json) io.out(JSON.stringify(run, null, 2));
        else io.out(run.id);
        io.err(`${who(run)} is on it: llama-chat wait ${run.id}`);
        return EXIT.ok;
      }
      io.err(`${run.id} · ${who(run)} (if this is cut off: llama-chat wait ${run.id})`);
      return follow(path, run.id, how, io);
    }
    case "wait": {
      const i = id();
      return follow(await reach(io), i, how, io);
    }
    case "status": {
      if (words.length) {
        const i = id();
        const run = await call<AskRun>(await reach(io), "GET", `/run?${q(i)}${how.trace ? "&trace" : ""}`);
        if (how.json) io.out(JSON.stringify(run, null, 2));
        else io.out(line(run));
        return EXIT.ok;
      }
      const runs = await call<AskRun[]>(await reach(io), "GET", "/runs");
      if (how.json) io.out(JSON.stringify(runs, null, 2));
      else io.out(runs.map(line).join("\n") || "Nothing was asked yet.");
      return EXIT.ok;
    }
    case "cancel": {
      const i = id();
      const path = await reach(io);
      const before = await call<AskRun>(path, "GET", `/run?${q(i)}`);
      if (before.status !== "running" && before.status !== "queued") {
        io.err(`${before.id} was already over: ${before.status}`);
        return EXIT.ok;
      }
      await call(path, "POST", `/cancel?${q(i)}`);
      io.err(`Cancelled ${before.id}`);
      return EXIT.ok;
    }
    case "open": {
      const i = id();
      await call(await reach(io), "POST", `/open?${q(i)}`);
      return EXIT.ok;
    }
    case "models": {
      const models = await call<
        {
          id: string;
          title: string;
          server: string;
          cloud: string | null;
          efforts: string[];
          default: boolean;
        }[]
      >(await reach(io), "GET", "/models");
      if (how.json) io.out(JSON.stringify(models, null, 2));
      else
        io.out(
          models
            .map((m) =>
              [
                `${m.default ? "* " : "  "}${m.id}`,
                m.title && m.title.toLowerCase() !== m.id.toLowerCase() ? m.title : "",
                m.cloud ? `${m.server}, ${m.cloud}'s cloud` : m.server,
                m.efforts.length ? `effort: ${m.efforts.join(" ")}` : "",
              ]
                .filter(Boolean)
                .join(" · "),
            )
            .join("\n") || "No server lists a model right now.",
        );
      return EXIT.ok;
    }
    default: {
      const tools = await call<{ name: string; what: string; allowed: boolean; default: boolean }[]>(
        await reach(io),
        "GET",
        "/tools",
      );
      if (how.json) io.out(JSON.stringify(tools, null, 2));
      else
        io.out(
          tools
            .map(
              (t) =>
                `${t.name}: ${t.what} (${t.default ? "on unless you choose others" : t.allowed ? "ask for it with --tools" : "not allowed: Settings → Other AIs"})`,
            )
            .join("\n"),
        );
      return EXIT.ok;
    }
  }
}

/** The model, with the effort asked for. */
const who = (r: AskRun) => (r.effort ? `${r.model}, effort ${r.effort}` : r.model);

const line = (r: AskRun) =>
  `${r.id} ${r.status} · ${who(r)} · ${r.toolCalls} step${r.toolCalls === 1 ? "" : "s"}, ${minutes(r.durationMs)} · from ${r.from}${r.error ? ` · ${r.error}` : ""}`;

/** Runs the command; its exit code. */
export async function main(argv: string[], io: Io): Promise<number> {
  try {
    return await verb(argv, io);
  } catch (e) {
    const code: AskCode = e instanceof Fail ? e.code : "failed";
    const message = e instanceof Error ? e.message : String(e);
    // for a program: on stdout, as the answer would have been
    if (argv.includes("--json")) io.out(JSON.stringify({ error: { code, message } }, null, 2));
    io.err(message);
    return CODES[code] ?? EXIT.failed;
  }
}
