import { TMP, scratch } from "./_env.ts";
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, expect, test } from "vite-plus/test";
import {
  AskError,
  type AskRequest,
  type AskRun,
  AT_ONCE,
  groupsOf,
  pickModel,
  shortId,
  sourcesOf,
  toolsOf,
} from "../src/ask.ts";
import { socketPath, userData } from "../src/ask-paths.ts";
import { type AskServer, serveAsks } from "../src/ask-server.ts";
import { install, installed, SKILL } from "../src/ask-skill.ts";
import type { ChatBrowser } from "../src/browser.ts";
import { appEnv, EXIT, main } from "../src/cli.ts";
import { copyCommand } from "../src/command-copy.ts";
import { Core, type Listed } from "../src/core.ts";
import { DEFINITIONS, run as runTool } from "../src/tools.ts";
import { message } from "../src/history.ts";
import { type Fake, type FakeOptions, fakeServer } from "./_server.ts";

let fake: Fake | undefined;
let server: AskServer | undefined;
afterEach(() => {
  server?.close();
  fake?.close();
  server = fake = undefined;
});

async function until(check: () => boolean, ms = 8000) {
  const end = Date.now() + ms;
  while (!check()) {
    if (Date.now() > end) throw new Error("timed out");
    await new Promise((r) => setTimeout(r, 15));
  }
}

const listed = (id: string, more: Partial<Listed> = {}): Listed => ({
  id,
  ready: true,
  context: 0,
  kind: "chat",
  efforts: [],
  thinkingSwitch: false,
  owner: "",
  title: "",
  description: "",
  agent: "",
  opens: "",
  server: "http://pc/v1",
  where: "pc",
  ...more,
});

/** What an AskError thrown says. */
function fault(f: () => unknown): [string, string] {
  try {
    f();
  } catch (e) {
    if (e instanceof AskError) return [e.code, e.message];
    throw e;
  }
  throw new Error("nothing was thrown");
}

const failed = async (p: Promise<unknown>) =>
  p.then(
    () => "nothing",
    (e: AskError) => e.code,
  );

/** The app's core with requests on, its data in a folder a socket's path fits in. */
async function core(name: string, o: FakeOptions = {}, settings: Record<string, unknown> = { ask: true }) {
  fake = await fakeServer(o);
  const data = scratch(name);
  const c = new Core(join(data, "state"));
  await c.init();
  await c.saveServer({ baseUrl: fake.url, name: "pc" });
  await until(() => c.models.length > 0);
  await c.setSettings(settings);
  return { c, data };
}

const over = async (c: Core, id: string): Promise<AskRun> => {
  await until(() => !["queued", "running"].includes(c.asks.run(c.asks.find(id)).status));
  return c.asks.run(c.asks.find(id));
};
const asked = () => fake!.requests.filter((r) => r.path.endsWith("/chat/completions"));
const toolNames = (r: { body: Record<string, unknown> }) =>
  ((r.body.tools ?? []) as { function: { name: string } }[]).map((t) => t.function.name);

test("ask: a model by its id, its last part, its title or a part of it, and never a guess", () => {
  const all = [
    listed("claude", { title: "Opus 5.6" }),
    listed("claude/opus", { title: "Opus" }),
    listed("claude/claude-opus-4-8"),
    listed("opencode/anthropic/opus"),
    listed("codex/gpt-6-luna", { title: "GPT-6 Luna" }),
    listed("gemma"),
    listed("Qwen4-35B-A3B"),
    listed("Qwen4-9B"),
    listed("whisper", { kind: "transcribe" }),
  ];
  const id = (name: string) => pickModel(name, all).id;
  expect(id("claude/opus")).toBe("claude/opus");
  // an agent's own before opencode's longer id
  expect(id("opus")).toBe("claude/opus");
  expect(id("Claude")).toBe("claude");
  expect(id("gpt-6 luna")).toBe("codex/gpt-6-luna");
  expect(id("luna")).toBe("codex/gpt-6-luna");
  expect(id("35b")).toBe("Qwen4-35B-A3B");
  expect(fault(() => id("qwen4"))).toEqual([
    "ambiguous-model",
    "“qwen4” could be Qwen4-35B-A3B, Qwen4-9B: give one of these",
  ]);
  expect(fault(() => id("whisper"))[0]).toBe("unknown-model");
  expect(fault(() => id("llama"))[0]).toBe("unknown-model");
  expect(fault(() => id(""))[0]).toBe("unknown-model");
  expect(fault(() => pickModel("gemma", []))[1]).toMatch(/no server lists any/);
  expect(fault(() => pickModel("opus", [listed("gemma")], "pc didn't answer"))[1]).toMatch(
    /pc didn't answer$/,
  );
  // the same id on two servers: which one is said with @
  const two = [listed("gemma"), listed("gemma", { server: "http://laptop/v1", where: "laptop" })];
  expect(fault(() => pickModel("gemma", two))[1]).toContain("gemma@pc, gemma@laptop");
  expect(pickModel("gemma@laptop", two).where).toBe("laptop");
});

test("ask: the tools are the web, the browser and the calculator; the user's own only once they allow it", () => {
  expect(groupsOf(undefined, true)).toEqual(["web", "browser", "calculate"]);
  expect(groupsOf([], false)).toEqual([]);
  expect(groupsOf([" Web", "web", ""], false)).toEqual(["web"]);
  expect(fault(() => groupsOf(["shell"], true))[0]).toBe("usage");
  expect(fault(() => groupsOf(["web", "files", "clipboard"], false))).toEqual([
    "not-allowed",
    expect.stringContaining("files, clipboard"),
  ]);
  expect(groupsOf(["files"], true)).toEqual(["files"]);
  expect([...toolsOf(["web", "files"], true)]).toEqual([
    "web_search",
    "read_page",
    "read_file",
    "write_file",
    "edit_file",
  ]);
  // a cloud model that mayn't have the files doesn't get them this way either
  expect([...toolsOf(["web", "files", "reminders"], false)]).toEqual([
    "web_search",
    "read_page",
    "remind",
    "schedule_task",
  ]);
  // every tool named exists, and none that waits for the user's OK is among them
  const all = toolsOf(["web", "browser", "calculate", "files", "clipboard", "reminders"], true);
  const names = DEFINITIONS.map((d) => d.function.name);
  for (const t of all) expect(names).toContain(t);
  for (const t of ["open_url", "delete_file", "install_skill", "delete_scheduled_task", "delete_reminders"])
    expect(all.has(t), t).toBe(false);
});

test("ask: a tool the request doesn't have doesn't run, whatever the model calls", async () => {
  let copied = "";
  const call = {
    id: "c",
    name: "copy_text",
    arguments: '{"text":"x"}',
    state: "Waiting" as const,
    result: "",
    browser: false,
    page: null,
  };
  const env = { searxng: "", confirm: async () => true, copy: (t: string) => void (copied = t) };
  expect(await runTool(call, { ...env, allow: toolsOf(["web"], true) })).toBe(
    "Failed: copy_text isn't one of the tools of this request.",
  );
  expect(copied).toBe("");
  await runTool({ ...call }, { ...env, allow: toolsOf(["clipboard"], true) });
  expect(copied).toBe("x");
});

test("ask: a request runs in a chat of its own, with its model and tools, and leaves the window's as they are", async () => {
  const { c } = await core("ask-run", {
    words: ["Four."],
    toolCalls: [
      { name: "calculate", arguments: '{"code":"2+2"}' },
      { name: "write_file", arguments: '{"path":"x.md","content":"hi"}' },
    ],
  });
  await c.setSettings({ model: "qwen", server: fake!.url });
  const { id } = await c.asks.start({ prompt: "2+2?", model: "gemma", from: "Claude Code" });
  expect(id).toMatch(/^[0-9a-f]{8}$/);
  expect(c.busy).toBe(true);
  const run = await over(c, id);
  expect(run).toMatchObject({
    status: "done",
    from: "Claude Code",
    model: "gemma",
    answer: "Four.",
    error: null,
    toolCalls: 2,
    sources: [],
  });
  expect(c.settings.model).toBe("qwen");
  expect(c.files.text("x.md")).toBeNull();
  expect(asked().map((r) => r.body.model)).toEqual(["gemma", "gemma"]); // no third one for a title
  expect(toolNames(asked()[0]!)).toEqual([
    "web_search",
    "read_page",
    "browse",
    "browser_click",
    "browser_type",
    "browser_screenshot",
    "browser_tabs",
    "calculate",
  ]);
  const system = JSON.stringify((asked()[0]!.body.messages as unknown[])[0]);
  expect(system).toContain("another program, Claude Code");
  expect(system).not.toContain("SKILL.md");
  // in the list, with who asked
  const chat = c.asks.find(id);
  expect(c.state().chats[0]).toMatchObject({ id: chat.id, title: "2+2?", from: "Claude Code" });
  expect(c.asks.steps(chat).map((s) => [s.tool, s.state])).toEqual([
    ["calculate", "Done"],
    ["write_file", "Failed"],
  ]);
  await until(() => !c.busy);
});

test("ask: without the browser's tools, a page that needs one isn't opened in it", async () => {
  const { c } = await core("ask-no-browser", {
    words: ["Can't."],
    toolCalls: [{ name: "read_page", arguments: '{"url":"https://spa.example/"}' }],
  });
  const opened: string[] = [];
  const b = {
    open: async (url: string) => (opened.push(url), { url, title: "", text: "", check: false }),
    tabs: () => [],
  } as unknown as ChatBrowser;
  c.shell.browser = { of: () => b };
  const real = globalThis.fetch;
  globalThis.fetch = (async (url: string, o: RequestInit) =>
    String(url).startsWith("https://spa.example")
      ? new Response('<html><body><div id="root"></div><script src="/a.js"></script></body></html>', {
          headers: { "content-type": "text/html" },
        })
      : real(url, o)) as typeof fetch;
  try {
    await over(c, (await c.asks.start({ prompt: "Read it", tools: ["web"] })).id);
    expect(opened).toEqual([]);
    await over(c, (await c.asks.start({ prompt: "Read it", tools: ["web", "browser"] })).id);
    expect(opened).toEqual(["https://spa.example/"]);
  } finally {
    globalThis.fetch = real;
  }
});

test("ask: off until the user turns it on, and only the chats requests made are reached", async () => {
  const { c } = await core("ask-reach", {}, {});
  expect(await failed(c.asks.start({ prompt: "Hi" }))).toBe("off");
  await c.setSettings({ ask: true });
  const own = c.send(null, "My own secret");
  await until(() => !c.chat(own.id).running);
  expect(fault(() => c.asks.find(own.id.slice(0, 8)))[0]).toBe("unknown-chat");
  expect(fault(() => c.asks.find(""))[0]).toBe("unknown-chat");
  expect(await failed(c.asks.start({ prompt: "Hi", chat: own.id }))).toBe("unknown-chat");
  expect(await failed(c.asks.start({ prompt: "  " }))).toBe("usage");
  expect(await failed(c.asks.start({ prompt: "Hi", model: "nope" }))).toBe("unknown-model");
  expect(await failed(c.asks.start({ prompt: "Hi", effort: "huge" }))).toBe("usage");
  expect(await failed(c.asks.start({ prompt: "Hi", tools: ["files"] }))).toBe("not-allowed");
  expect(c.asks.recent()).toEqual([]);
  // a chat a request made: it goes on in it, until the user does
  const { id } = await c.asks.start({ prompt: "First", model: "qwen", tools: ["web"] });
  await over(c, id);
  const again = await c.asks.start({ prompt: "Second", chat: id });
  expect([again.id, again.model, again.tools]).toEqual([id, "qwen", ["web"]]);
  await over(c, id);
  const chat = c.asks.find(id);
  expect(chat.messages.filter((m) => m.role === "User").map((m) => m.shown)).toEqual(["First", "Second"]);
  c.send(chat.id, "And my own question");
  await until(() => !c.chat(chat.id).running);
  // the user's turn had all the tools, and their model
  expect(
    asked()
      .slice(2)
      .some((r) => toolNames(r).includes("write_file")),
  ).toBe(true);
  expect(await failed(c.asks.start({ prompt: "Third", chat: id }))).toBe("unknown-chat");
  // what it answered before is still there for the program, what came after isn't
  expect(c.asks.run(chat)).toMatchObject({ status: "done", answer: "Hello there!" });
  expect(c.asks.steps(chat)).toEqual([]);
});

test("ask: a few at once, the rest wait; cancelled by the program or the user; cut off by a restart", async () => {
  const words = Array.from({ length: 300 }, (_, i) => `w${i} `);
  const { c, data } = await core("ask-many", { words, delay: 10 });
  const runs: AskRun[] = [];
  for (let i = 0; i < AT_ONCE + 2; i++) runs.push(await c.asks.start({ prompt: `Count ${i}` }));
  const status = () => runs.map((r) => c.asks.run(c.asks.find(r.id)).status);
  await until(() => c.state().running.length === AT_ONCE);
  expect(status()).toEqual(["running", "running", "running", "queued", "queued"]);
  expect(await failed(c.asks.start({ prompt: "More", chat: runs[0]!.id }))).toBe("still-running");
  // one that waits never runs; one that runs keeps what it wrote
  expect(c.asks.cancel(runs[4]!.id).status).toBe("cancelled");
  await until(() => c.asks.find(runs[0]!.id).messages[1]!.content.length > 0);
  c.asks.cancel(runs[0]!.id);
  const first = await over(c, runs[0]!.id);
  expect(first.status).toBe("cancelled");
  expect(first.answer).toMatch(/^w0/);
  // the user's Stop, in the window
  c.stop(c.asks.find(runs[1]!.id).id);
  expect((await over(c, runs[1]!.id)).status).toBe("cancelled");
  await until(() => status()[3] === "running");
  // deleted in the window: gone, and not written back when its answer ends
  const gone = c.asks.find(runs[2]!.id).id;
  c.deleteChat(gone);
  await until(() => !c.state().running.includes(gone));
  await new Promise((r) => setTimeout(r, 100));
  expect(existsSync(join(data, "state", "chats", `${gone}.json`))).toBe(false);
  // the app dies with one running: another finds it cut off
  const later = new Core(join(data, "state"));
  expect(later.asks.run(later.asks.find(runs[3]!.id))).toMatchObject({
    status: "interrupted",
    error: "Llama Chat was closed before it was done",
  });
  c.asks.cancel(runs[3]!.id);
  await until(() => !c.busy);
});

test("ask: Retry asks it again as it was; a failure says why", async () => {
  const { c } = await core("ask-retry");
  const { id } = await c.asks.start({ prompt: "Hi", model: "gemma", tools: [] });
  await over(c, id);
  expect(asked()[0]!.body.tools).toBeUndefined();
  const chat = c.asks.find(id);
  c.retry(chat.id);
  expect(["queued", "running"]).toContain(c.asks.run(chat).status);
  expect((await over(c, id)).status).toBe("done");
  expect(chat.ask?.taken).toBeUndefined();
  expect(asked().at(-1)!.body.tools).toBeUndefined();
  fake!.close();
  const bad = await c.asks.start({ prompt: "Again", chat: id });
  expect(await over(c, bad.id)).toMatchObject({ status: "failed", error: expect.stringContaining("reach") });
});

test("ask: the sources are the pages read, once each, with their titles", () => {
  const call = (name: string, args: object, result: string, page: string | null = null, state = "Done") => ({
    id: "c",
    name,
    arguments: JSON.stringify(args),
    state: state as "Done",
    result,
    browser: page !== null,
    page,
  });
  const chat = {
    id: "x",
    task: "Chat",
    name: null,
    mailed: false,
    messages: [
      message("User", "old"),
      message("Assistant", "", {
        toolCalls: [call("read_page", { url: "https://old.example/" }, "Title: Old")],
      }),
      message("User", "new"),
      message("Assistant", "", {
        toolCalls: [
          call("web_search", { query: "x" }, "Address: https://not-read.example/"),
          call("read_page", { url: "https://a.example/" }, "Plain text of the page"),
          call("browse", {}, "Title: News\nAddress: https://b.example/x\n\nText", "https://b.example/x"),
          call(
            "browser_click",
            {},
            "Title: News\nAddress: https://b.example/x\n\nMore",
            "https://b.example/x",
          ),
          call("read_page", { url: "https://c.example/" }, "Failed: 404", null, "Failed"),
        ],
      }),
    ],
  };
  expect(sourcesOf(chat)).toEqual([
    { title: "", url: "https://a.example/" },
    { title: "News", url: "https://b.example/x" },
  ]);
  expect(shortId({ id: "12345678-9abc" })).toBe("12345678");
});

test("ask: the socket is where both sides look, short enough, and the user's alone", async () => {
  expect(userData({ LLAMACHAT_USERDATA: "/x" })).toBe("/x");
  expect(userData({}, "linux", "/home/a")).toBe(join("/home/a", ".config", "Llama Chat"));
  expect(userData({ APPDATA: "C:\\R" }, "win32", "C:\\u")).toContain("Llama Chat");
  expect(socketPath("/d", "linux", "/home/a")).toBe(join("/d", "ask.sock"));
  const long = `/${"x".repeat(120)}`;
  const short = socketPath(long, "linux", "/home/a");
  expect(short.length).toBeLessThan(60);
  expect(socketPath(long, "linux", "/home/a")).toBe(short);
  expect(socketPath("C:\\d", "win32")).toMatch(/^\\\\\.\\pipe\\llama-chat-[0-9a-f]{16}$/);
});

/** The command, run in this process against [data]'s socket. */
async function cli(data: string, args: string[], more: { env?: NodeJS.ProcessEnv; stdin?: string } = {}) {
  const out: string[] = [];
  const err: string[] = [];
  const code = await main(args, {
    out: (t) => void out.push(t),
    err: (t) => void err.push(t),
    stdin: async () => more.stdin ?? "",
    env: { LLAMACHAT_USERDATA: data, ...more.env },
  });
  return { code, out: out.join("\n"), err: err.join("\n") };
}

test("command: the answer on stdout, the id and the steps on stderr, the exit code says how it went", async () => {
  const { c, data } = await core("cli", {
    words: ["It is ", "four."],
    toolCalls: [{ name: "calculate", arguments: '{"code":"2+2"}' }],
  });
  server = await serveAsks(c, socketPath(data));
  if (process.platform !== "win32") expect(statSync(server.path).mode & 0o777).toBe(0o600);
  const r = await cli(data, ["ask", "--model", "gemma", "What is", "2+2?"], { env: { CLAUDECODE: "1" } });
  expect([r.code, r.out]).toEqual([EXIT.ok, "It is four."]);
  const id = /^([0-9a-f]{8}) · gemma \(if this is cut off: llama-chat wait \1\)/.exec(r.err)?.[1];
  expect(id).toBeTruthy();
  expect(r.err).toContain("· Calculate");
  expect(c.asks.find(id!).messages[0]!.shown).toBe("What is 2+2?");
  expect(c.asks.find(id!).ask!.from).toBe("Claude Code");

  const json = await cli(data, ["ask", "--json", "--trace", "--stdin", "--from", "Me", "Sum up"], {
    stdin: "A long text\n",
  });
  const run = JSON.parse(json.out) as AskRun & { steps: unknown[] };
  expect(run).toMatchObject({ status: "done", from: "Me", answer: "It is four.", toolCalls: 1 });
  expect(run.steps).toEqual([{ tool: "calculate", label: "Calculate", state: "Done", result: "4" }]);
  expect(c.asks.find(run.id).messages[0]!.shown).toBe("Sum up\n\nA long text\n".trim());

  const wait = await cli(data, ["wait", id!]);
  expect([wait.code, wait.out]).toEqual([EXIT.ok, "It is four."]);
  expect((await cli(data, ["status", id!])).out).toMatch(
    new RegExp(`^${id} done · gemma · 1 step, \\d+ s · from Claude Code$`),
  );
  expect((await cli(data, ["status"])).out.split("\n")).toHaveLength(2);
  expect((await cli(data, ["models"])).out).toBe("  qwen · pc\n* gemma · pc");
  expect((await cli(data, ["tools"])).out).toContain("files: the user's notes");

  // what's wrong, in words for people and a code for programs
  const no = await cli(data, ["ask", "--json", "--model", "nope", "Hi"]);
  expect(no.code).toBe(EXIT.model);
  expect(JSON.parse(no.out)).toEqual({ error: { code: "unknown-model", message: no.err } });
  expect((await cli(data, ["ask", "--tools", "files", "Hi"])).code).toBe(EXIT.usage);
  expect((await cli(data, ["ask", "--wat", "Hi"])).code).toBe(EXIT.usage);
  expect((await cli(data, ["ask"])).code).toBe(EXIT.usage);
  expect((await cli(data, ["ask", "--timeout", "soon", "Hi"])).code).toBe(EXIT.usage);
  expect((await cli(data, ["wait", "00000000"])).code).toBe(EXIT.usage);
  expect((await cli(data, ["dance"])).code).toBe(EXIT.usage);
  expect((await cli(data, ["ask", "Hi"], { env: { LLAMACHAT_INSIDE: "1" } })).code).toBe(EXIT.unreachable);
  await c.setSettings({ ask: false });
  const off = await cli(data, ["status", id!]);
  expect([off.code, off.err]).toEqual([EXIT.unreachable, expect.stringContaining("Settings → Other AIs")]);
});

test("command: one that stops waiting doesn't stop the answer; detach, wait, cancel", async () => {
  const words = Array.from({ length: 60 }, (_, i) => `w${i} `);
  const { c, data } = await core("cli-long", { words, delay: 25 });
  server = await serveAsks(c, socketPath(data));
  const short = await cli(data, ["ask", "--timeout", "0.3", "Count"]);
  expect([short.code, short.out]).toEqual([EXIT.running, ""]);
  const id = /still running: llama-chat wait (\w+)/i.exec(short.err)![1]!;
  const done = await cli(data, ["wait", id]);
  expect([done.code, done.out.endsWith("w59")]).toEqual([EXIT.ok, true]);

  const detached = await cli(data, ["ask", "--detach", "Count"]);
  expect([detached.code, detached.out]).toEqual([EXIT.ok, expect.stringMatching(/^[0-9a-f]{8}$/)]);
  const waiting = cli(data, ["wait", "--json", detached.out]);
  await until(() => c.state().running.length === 1);
  expect((await cli(data, ["cancel", detached.out])).code).toBe(EXIT.ok);
  const cut = await waiting;
  expect(cut.code).toBe(EXIT.cancelled);
  expect(JSON.parse(cut.out)).toMatchObject({ id: detached.out, status: "cancelled" });
  expect((await cli(data, ["cancel", detached.out])).err).toContain("already over");
});

test("command: with the app closed, it says so, or why it can't start it", async () => {
  const data = scratch("cli-closed");
  expect((await cli(data, ["ask", "Hi"])).err).toContain("Settings → Other AIs");
  mkdirSync(join(data, "state"));
  writeFileSync(join(data, "state", "settings.json"), '{"ask":true}');
  const closed = await cli(data, ["ask", "Hi"]);
  expect([closed.code, closed.err]).toEqual([EXIT.unreachable, "Llama Chat isn't open: open it first"]);
  if (process.platform === "win32") return;
  // Node itself, for an app that ends at once: it has no --background, and says so with code 9
  const bad = await cli(data, ["ask", "Hi"], { env: { LLAMACHAT_APP: process.execPath, DISPLAY: ":9" } });
  expect([bad.code, bad.err]).toEqual([
    EXIT.unreachable,
    expect.stringContaining("didn't start: it ended with code 9"),
  ]);
});

test("command: the app it starts doesn't take the calling agent's session or keys for its own", () => {
  const env = appEnv(
    {
      PATH: "/bin",
      CLAUDECODE: "1",
      CLAUDE_CODE_ENTRYPOINT: "cli",
      ANTHROPIC_API_KEY: "k",
      CLAUDE_CONFIG_DIR: "/c",
      CODEX_HOME: "/h",
      CODEX_SANDBOX: "x",
      ELECTRON_RUN_AS_NODE: "1",
    },
    () => ({ WAYLAND_DISPLAY: "wayland-0" }),
  );
  const display =
    process.platform === "linux" ? { WAYLAND_DISPLAY: "wayland-0", XDG_SESSION_TYPE: "wayland" } : {};
  expect(env).toEqual({ PATH: "/bin", CLAUDE_CONFIG_DIR: "/c", CODEX_HOME: "/h", ...display });
  expect(appEnv({ DISPLAY: ":1" }, () => ({ DISPLAY: ":0" })).DISPLAY).toBe(":1");
});

test("command: as its own program, on plain Node, from the source", async () => {
  const child = spawn(
    process.execPath,
    [fileURLToPath(new URL("../app/cli.ts", import.meta.url)), "ask", "Hi"],
    {
      env: { ...process.env, LLAMACHAT_USERDATA: join(TMP, "nowhere") },
    },
  );
  let err = "";
  child.stderr.on("data", (b: Buffer) => (err += b.toString()));
  const code = await new Promise((done) => child.on("close", done));
  expect([code, err.trim()]).toEqual([EXIT.unreachable, expect.stringContaining("Settings → Other AIs")]);
});

test("command: its copy has every file it imports, and drops the old ones", () => {
  const dir = scratch("copy");
  const from = join(dir, "from");
  const to = join(dir, "to");
  mkdirSync(from);
  mkdirSync(to);
  writeFileSync(join(from, "cli.mjs"), 'import { a } from "./a-1.mjs";\nimport "node:fs";');
  writeFileSync(join(from, "a-1.mjs"), 'import"./b-2.mjs";export const a = 1;');
  writeFileSync(join(from, "b-2.mjs"), "");
  writeFileSync(join(from, "electron.mjs"), "");
  writeFileSync(join(to, "a-0.mjs"), "old");
  copyCommand(from, to);
  const has = (f: string) => existsSync(join(to, f));
  expect(["cli.mjs", "a-1.mjs", "b-2.mjs", "a-0.mjs", "electron.mjs"].map(has)).toEqual([
    true,
    true,
    true,
    false,
    false,
  ]);
});

test("skill: added for Claude Code and the others, never over someone else's", () => {
  const home = scratch("skill-home");
  expect(installed(home)).toBe(false);
  install(home);
  expect(installed(home)).toBe(true);
  const claude = join(home, ".claude", "skills", "llama-chat", "SKILL.md");
  expect(readFileSync(claude, "utf8")).toBe(SKILL);
  expect(SKILL).toMatch(/^---\nname: llama-chat\ndescription: \S/);
  // an older version of ours is replaced
  writeFileSync(
    join(home, ".agents", "skills", "llama-chat", "SKILL.md"),
    SKILL.replace("One command", "It"),
  );
  expect(installed(home)).toBe(false);
  install(home);
  expect(installed(home)).toBe(true);
  const other = scratch("skill-other");
  const theirs = join(other, ".claude", "skills", "llama-chat");
  mkdirSync(theirs, { recursive: true });
  writeFileSync(join(theirs, "SKILL.md"), "mine");
  expect(() => install(other)).toThrow("another skill called llama-chat");
  expect(readFileSync(join(theirs, "SKILL.md"), "utf8")).toBe("mine");
});

// (types only: what the socket takes)
export type { AskRequest };

test("ask: the effort said, else the chat's own, else the one set for the model in Settings", async () => {
  const thinker = { ready: true, efforts: ["low", "medium", "high"] };
  const { c, data } = await core("ask-effort", {
    models: [
      { id: "gemma", meta: thinker },
      { id: "qwen", meta: thinker },
    ],
  });
  const sent = async (r: Partial<AskRequest>) => {
    const { id } = await c.asks.start({ prompt: "Hi", ...r });
    const { effort } = await over(c, id);
    return [id, effort, asked().at(-1)!.body.reasoning_effort];
  };
  await c.setSettings({ askModel: "gemma", askServer: fake!.url });
  await c.setEffort("gemma", "low");
  expect((await sent({})).slice(1)).toEqual(["", "low"]); // as in the window
  await c.setSettings({ askEffort: "high" });
  const [id, ...usual] = await sent({});
  expect(usual).toEqual(["high", "high"]);
  expect((await sent({ model: "gemma", effort: "Medium" })).slice(1)).toEqual(["medium", "medium"]);
  // it's that model's: another keeps its own
  expect((await sent({ model: "qwen" })).slice(1)).toEqual(["", undefined]);
  // the window's own choice stays
  expect(c.settings.efforts.gemma).toBe("low");
  // going on in a chat thinks as before, whatever the settings say now
  await c.setSettings({ askEffort: "low" });
  expect((await sent({ chat: id as string })).slice(1)).toEqual(["high", "high"]);
  server = await serveAsks(c, socketPath(data));
  const r = await cli(data, ["ask", "--effort", "high", "Hi"]);
  expect(r.err).toMatch(/^[0-9a-f]{8} · gemma, effort high \(if/);
  expect((await cli(data, ["ask", "--effort", "huge", "Hi"])).err).toContain("low, medium, high");
  // another model: its effort isn't the last one's
  await c.setSettings({ askModel: "qwen", askServer: fake!.url });
  expect(c.settings.askEffort).toBe("");
});
