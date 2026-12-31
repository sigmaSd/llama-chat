import { TMP, scratch } from "./_env.ts";
import { wav } from "../app/ui/voice.ts";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterEach, expect, test } from "vite-plus/test";
import type { AgentsHost, AgentsStatus } from "../src/agents.ts";
import { apiMessages, cleanTitle, Core, mend } from "../src/core.ts";
import type { ApiMessage } from "../src/gateway.ts";
import { History, type Message, message } from "../src/history.ts";
import { readSettings } from "../src/settings.ts";
import { ALONE, LAST_NOTE, NOT_RUN, PAUSE, Repeats, taken } from "../src/steps.ts";
import { type Fake, fakeServer } from "./_server.ts";

let fake: Fake | undefined;
let other: Fake | undefined;
afterEach(() => {
  fake?.close();
  other?.close();
  other = undefined;
});

async function until(check: () => boolean, ms = 5000) {
  const end = Date.now() + ms;
  while (!check()) {
    if (Date.now() > end) throw new Error("timed out");
    await new Promise((r) => setTimeout(r, 20));
  }
}

async function core(name: string, words?: string[], delay?: number) {
  fake = await fakeServer({ words, delay });
  const c = new Core(scratch(name));
  await c.init();
  await c.saveServer({ baseUrl: fake.url });
  await until(() => c.models.length > 0);
  return c;
}

test("core: a request gets its answer streamed, saved, and the chat a title from the model", async () => {
  const c = await core("send", ["Fajr", " times"]);
  const { id } = c.send(null, "When is fajr in Tunis?");
  await until(() => !c.chat(id).running && c.history.chats[0]?.title === "Fajr times");
  const chat = c.chat(id);
  expect(chat.messages.map((m) => [m.role, m.shown ?? m.content])).toEqual([
    ["User", "When is fajr in Tunis?"],
    ["Assistant", "Fajr times"],
  ]);
  // the model reads when it was asked
  expect(chat.messages[0].content).toMatch(
    /^\[\w{3} \d{1,2} \w{3} \d{4}, \d\d:\d\d\]\nWhen is fajr in Tunis\?$/,
  );
  expect(chat.messages[1].stats).toEqual([42.5, 10, 20, 3]);
  // the answer says which model wrote it, and that it stayed on this computer
  expect(chat.messages[1]).toMatchObject({ model: "gemma", cloud: false });
  // the first ready chat model was taken, and remembered
  expect(c.settings.model).toBe("gemma");
  // on disk, as the Android app writes it
  const file = JSON.parse(readFileSync(join(TMP, "send", "chats", `${id}.json`), "utf8")) as Record<
    string,
    unknown
  >;
  expect(file).toMatchObject({ id, task: "Chat", name: "Fajr times", mailed: false });
  // the chat's id with its request, the title asked on its own (acp-chat's gateway keeps sessions by them)
  const asked = fake!.requests.filter((r) => r.path.endsWith("/chat/completions"));
  expect(asked.map((r) => [r.conversation, r.oneShot])).toEqual([
    [id, undefined],
    [undefined, "1"],
  ]);
});

test("core: a chat renamed by the user keeps its name; the model's title doesn't replace it", async () => {
  const c = await core("rename", ["Model", " title"], 30);
  const { id } = c.send(null, "Hello there");
  // renamed while the answer is still written, before the model names it
  c.renameChat(id, "  My   greeting ");
  await until(() => !c.chat(id).running);
  await new Promise((r) => setTimeout(r, 300));
  expect(c.history.chats[0].title).toBe("My greeting");
  expect(c.chat(id)).toMatchObject({ name: "My greeting", named: true });
  expect(() => c.renameChat(id, "   ")).toThrow("Give the chat a name");
  c.moveChat(id, true, null);
  expect(c.state().chats).toEqual([expect.objectContaining({ id, pinned: true })]);
});

test("core: the transcribe model is not offered for chat", async () => {
  const c = await core("models");
  expect(c.state().models.map((m) => m.id)).toEqual(["qwen", "gemma"]);
});

test("core: voices and Lemonade's picture models are not offered for chat, its Whisper writes down speech", async () => {
  const lemonade = (id: string, ...labels: string[]) => ({ id, owned_by: "lemonade", labels });
  const c = await coreWith("kinds", {
    models: [
      { id: "gemma" },
      { id: "Kokoro", owned_by: "llamatop", meta: { kind: "speak" } },
      { id: "lone voice", owned_by: "llamacpp", architecture: { output_modalities: ["audio"] } },
      lemonade("Qwen3.5-4B-GGUF", "chat", "vision"),
      lemonade("older"),
      lemonade("SD-Turbo", "image"),
      lemonade("nomic-embed", "embeddings"),
      lemonade("Whisper-Tiny", "transcription"),
      lemonade("kokoro-v1", "tts"),
    ],
  });
  expect(c.state().models.map((m) => m.id)).toEqual(["gemma", "Qwen3.5-4B-GGUF", "older"]);
  expect(c.state().voice).toBe(true);
  c.stopAll();
});

test("core: stopping keeps what was written, without an error", async () => {
  const c = await core(
    "stop",
    Array.from({ length: 200 }, (_, i) => `w${i} `),
    10,
  );
  const { id } = c.send(null, "Count");
  await until(() => c.chat(id).messages[1]?.content.length > 0);
  c.stop(id);
  await until(() => !c.chat(id).running);
  const answer = c.chat(id).messages[1];
  expect(answer.content.startsWith("w0 ")).toBe(true);
  expect(answer.content.length).toBeLessThan(200 * 4);
  expect(answer.error).toBeNull();
});

test("core: retry writes the last answer again", async () => {
  const c = await core("retry");
  const { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running);
  c.retry(id);
  await until(
    () =>
      !c.chat(id).running && fake!.requests.filter((r) => r.path.endsWith("/chat/completions")).length >= 3,
  );
  expect(c.chat(id).messages.map((m) => m.role)).toEqual(["User", "Assistant"]);
});

test("core: an edited request takes its place, and what came after it goes", async () => {
  const c = await core("edit");
  const { id } = c.send(null, "First");
  await until(() => !c.chat(id).running);
  c.send(id, "Second");
  await until(() => !c.chat(id).running);
  expect(
    c
      .chat(id)
      .messages.filter((m) => m.role === "User")
      .map((m) => m.shown),
  ).toEqual(["First", "Second"]);
  // only one of the user's requests can be edited
  expect(() => c.send(id, "x", undefined, 1)).toThrow(/gone/);
  c.send(id, "First, changed", undefined, 0);
  await until(() => !c.chat(id).running);
  const m = c.chat(id).messages;
  expect(m.map((x) => x.role)).toEqual(["User", "Assistant"]);
  expect(m[0].shown).toBe("First, changed");
});

test("core: an unreachable server leaves the error on the answer", async () => {
  const c = new Core(scratch("down"));
  await c.init();
  await c.saveServer({ baseUrl: "http://127.0.0.1:39999/v1" });
  await c.setSettings({ model: "x" });
  const { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running);
  expect(c.chat(id).messages[1].error).toMatch(/Can't reach/);
  expect(() => new Core(scratch("none")).send(null, "Hi")).toThrow(/Add a server/);
});

/** Two servers: llamatop's models on "pc", acp-chat's agents on "laptop" (with a key), each a fake. */
async function two(name: string) {
  fake = await fakeServer({ words: ["From", " pc"] });
  other = await fakeServer({
    key: "k2",
    words: ["From", " laptop"],
    models: [{ id: "Claude" }, { id: "gemma", meta: { ready: true, n_ctx: 4096 } }],
  });
  const c = new Core(scratch(name));
  await c.init();
  await c.saveServer({ baseUrl: fake.url, name: "pc" });
  await c.saveServer({ baseUrl: `${other.url}/`, name: "laptop", apiKey: "k2" });
  await until(() => c.models.length === 5);
  return c;
}

const completions = (f: Fake) => f.requests.filter((r) => r.path.endsWith("/chat/completions"));

test("servers: every server's models in one picker, each with where it runs", async () => {
  const c = await two("two");
  expect(c.state().models.map((m) => `${m.id} · ${m.where}`)).toEqual([
    "qwen · pc",
    "gemma · pc",
    "Claude · laptop",
    "gemma · laptop",
  ]);
  // the trailing slash went; the key stays in the core
  expect(c.state().settings.servers).toEqual([
    { name: "pc", baseUrl: fake!.url, hasKey: false },
    { name: "laptop", baseUrl: other!.url, hasKey: true },
  ]);
  expect(c.modelsError).toBeNull();
});

test("servers: a request goes to its model's server, even when another lists a model of that name", async () => {
  const c = await two("route");
  await c.setSettings({ model: "gemma", server: other!.url });
  const { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running && c.history.chats[0]?.title === "From laptop");
  expect(c.chat(id).messages[1].content).toBe("From laptop");
  // the answer and its title both asked of the laptop, with its key; nothing asked of the pc
  expect(completions(other!).map((r) => [r.auth, r.body.model, r.conversation ?? r.oneShot])).toEqual([
    ["Bearer k2", "gemma", id],
    ["Bearer k2", "gemma", "1"],
  ]);
  expect(completions(fake!)).toEqual([]);
  // picked on the pc instead, the next answer comes from there
  await c.setSettings({ model: "gemma", server: fake!.url });
  c.retry(id);
  await until(() => !c.chat(id).running && completions(fake!).length === 1);
  expect(c.chat(id).messages[1].content).toBe("From pc");
});

test("servers: one that can't be reached leaves the others' models, and says which it is", async () => {
  fake = await fakeServer();
  const c = new Core(scratch("down-one"));
  await c.init();
  await c.saveServer({ baseUrl: fake.url, name: "pc" });
  await c.saveServer({ baseUrl: "http://127.0.0.1:39999/v1", name: "laptop" });
  await until(() => c.modelsError !== null);
  expect(c.state().models.map((m) => m.id)).toEqual(["qwen", "gemma"]);
  expect(c.modelsError).toMatch(/^laptop: Can't reach 127\.0\.0\.1:39999/);
  // the first running model is taken, on the server that answered
  const { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running);
  expect([c.settings.model, c.settings.server]).toEqual(["gemma", fake.url]);
});

test("servers: changing one keeps its key and the model picked on it; removing it forgets the model", async () => {
  const c = await two("edit");
  await c.setSettings({ model: "Claude", server: other!.url });
  await c.saveServer({ was: other!.url, baseUrl: other!.url, name: "box" });
  expect(c.settings.servers[1]).toEqual({ name: "box", baseUrl: other!.url, apiKey: "k2" });
  await expect(c.saveServer({ was: other!.url, baseUrl: fake!.url })).rejects.toThrow(/already/);
  await expect(c.saveServer({ baseUrl: "my-pc:9931" })).rejects.toThrow(/http/);
  await c.removeServer(other!.url);
  expect(c.settings.servers.map((x) => x.name)).toEqual(["pc"]);
  expect([c.settings.model, c.settings.server]).toEqual(["", ""]);
  await until(() => c.models.length === 3);
  expect(c.models.every((m) => m.server === fake!.url)).toBe(true);
});

test("settings: the key is kept protected, and never sent to the window", async () => {
  const dir = scratch("key");
  const c = new Core(dir);
  c.shell = { protect: { encrypt: async (t) => `enc:${t}`, decrypt: async (t) => t.slice(4) } };
  await c.init();
  await c.saveServer({ baseUrl: "http://127.0.0.1:39999/v1", apiKey: "secret" });
  await c.setSettings({ theme: "dark" });
  const file = readFileSync(join(dir, "settings.json"), "utf8");
  expect(file).not.toContain('"secret"');
  expect(file).toContain("enc:secret");
  expect(await readSettings(join(dir, "settings.json"), c.shell.protect)).toMatchObject({
    servers: [{ name: "127.0.0.1", baseUrl: "http://127.0.0.1:39999/v1", apiKey: "secret" }],
    theme: "dark",
  });
  expect(JSON.stringify(c.state())).not.toContain("secret");
  expect(c.state().settings.servers[0].hasKey).toBe(true);
});

test("settings: a file from before the list (one address and key) reads as a list of one", async () => {
  const dir = scratch("old");
  const protect = { encrypt: async (t: string) => `enc:${t}`, decrypt: async (t: string) => t.slice(4) };
  const file = join(dir, "settings.json");
  const old = { baseUrl: "http://my-pc.tail1234.ts.net:9931/v1", model: "qwen", thinking: ["qwen"] };
  writeFileSync(file, JSON.stringify({ ...old, apiKeyProtected: "enc:k1" }));
  expect(await readSettings(file, protect)).toEqual({
    servers: [{ name: "my-pc", baseUrl: old.baseUrl, apiKey: "k1" }],
    model: "qwen",
    server: old.baseUrl,
    thinking: ["qwen"],
    efforts: {},
    instructions: "",
    theme: "auto",
    searxng: "",
    agents: false,
    agentsTailnet: false,
    cloudFiles: false,
    ask: false,
    askModel: "",
    askServer: "",
    askEffort: "",
    askFiles: false,
  });
  // the key as it is (no keyring then)
  writeFileSync(file, JSON.stringify({ ...old, apiKey: "plain" }));
  expect((await readSettings(file)).servers).toEqual([
    { name: "my-pc", baseUrl: old.baseUrl, apiKey: "plain" },
  ]);
  // no server at all
  writeFileSync(file, JSON.stringify({ theme: "dark" }));
  expect(await readSettings(file)).toMatchObject({ servers: [], server: "", theme: "dark" });
});

test("history: reads a chat the Android app wrote", () => {
  const dir = scratch("android");
  writeFileSync(
    join(dir, "a1.json"),
    JSON.stringify({
      id: "a1",
      task: "Ask",
      name: "Tap fix",
      mailed: false,
      messages: [
        {
          role: "User",
          content: "<text>x</text> fix?",
          shown: "fix?",
          images: [],
          auto: false,
          toolCalls: [],
        },
        {
          role: "Assistant",
          content: "Do this",
          reasoning: "",
          stats: [10, 0, 5, 2],
          toolCalls: [
            {
              id: "t",
              name: "web_search",
              arguments: "{}",
              state: "Done",
              result: "r",
              browser: false,
              page: null,
            },
          ],
        },
        { role: "Tool", content: "r", toolCallId: "t" },
      ],
    }),
  );
  const chat = new History(dir).load("a1");
  expect(chat?.name).toBe("Tap fix");
  expect(chat?.messages[0].shown).toBe("fix?");
  expect(chat?.messages[1].toolCalls[0].name).toBe("web_search");
  expect(chat?.messages[2].images).toEqual([]);
  expect(new History(dir).load("../etc/passwd")).toBeNull();
});

test("messages: the system prompt first, failed empty answers left out, images as parts", () => {
  const out = apiMessages("sys", [
    message("User", "a"),
    message("Assistant", "", { error: "boom" }),
    message("User", "b", { images: ["data:image/png;base64,x"] }),
  ]);
  expect(out).toEqual([
    { role: "system", content: "sys" },
    { role: "user", content: "a" },
    {
      role: "user",
      content: [
        { type: "image_url", image_url: { url: "data:image/png;base64,x" } },
        { type: "text", text: "b" },
      ],
    },
  ]);
});

test("messages: a step goes back with the model's own thinking; an answer, another model's or a forgotten one doesn't", () => {
  const step = (more: Partial<Message>) =>
    message("Assistant", "", {
      reasoning: "why",
      model: "muse",
      toolCalls: [
        {
          id: "t",
          name: "calculate",
          arguments: "{}",
          state: "Done",
          result: "",
          browser: false,
          page: null,
        },
      ],
      ...more,
    });
  const thought = (m: Message, model?: string) => apiMessages("sys", [m], model)[1].reasoning_content;
  expect(thought(step({}), "muse")).toBe("why");
  expect(thought(step({}), "qwen")).toBeUndefined();
  expect(thought(step({ model: undefined }))).toBeUndefined();
  expect(thought(step({ forgot: true }), "muse")).toBeUndefined();
  expect(thought(step({ toolCalls: [], content: "done" }), "muse")).toBeUndefined();
});

test("core: the thinking before a tool call goes back with its result, and stays there for the next message", async () => {
  const c = await coreWith("thoughts", {
    thought: "I need a sum.",
    reasoning: "Now I know.",
    toolCalls: [{ name: "calculate", arguments: JSON.stringify({ code: "1+1" }) }],
  });
  const { id } = c.send(null, "1+1?");
  await until(() => !c.chat(id).running);
  c.send(id, "And again?");
  await until(() => !c.chat(id).running);
  const asked = fake!.requests.filter((r) => r.path === "/v1/chat/completions" && !r.oneShot);
  const sent = asked.map((r) => r.body.messages as ApiMessage[]);
  expect(sent[1][2]).toMatchObject({ role: "assistant", reasoning_content: "I need a sum." });
  // the next message only adds to the chat, so the server reads nothing of the last step again
  expect(sent[2].slice(0, 4)).toEqual(sent[1].slice(0, 4));
  expect(sent[2][4]).not.toHaveProperty("reasoning_content");
});

test("titles: labels, markdown and quotes go; a judgement of the answer is no title", () => {
  expect(cleanTitle("**Title:** “Fixing a leaking tap”.")).toBe("Fixing a leaking tap");
  expect(cleanTitle("# Fajr times in Tunis\nmore")).toBe("Fajr times in Tunis");
  expect(cleanTitle("The assistant's response appears to be")).toBeNull();
  expect(cleanTitle("أوقات الفجر في تونس")).toBe("أوقات الفجر في تونس");
});

test("core: a message with attachments keeps them, and the model gets the files' text and the images", async () => {
  const c = await core("attach", ["ok"]);
  const { id } = c.send(null, "Read it", {
    images: ["data:image/jpeg;base64,AAAA"],
    files: [{ name: "a.txt", text: "hello" }],
    docs: [],
  });
  await until(() => !c.chat(id).running);
  const sent = c.chat(id).messages[0];
  expect(sent.shown).toBe("Read it\n📎 a.txt");
  expect(sent.images).toEqual(["data:image/jpeg;base64,AAAA"]);
  expect(new History(join(TMP, "attach", "chats")).load(id)?.messages[0].content).toContain(
    '<file name="a.txt">',
  );
});

async function coreWith(name: string, options: Parameters<typeof fakeServer>[0], shell: Core["shell"] = {}) {
  fake = await fakeServer(options);
  const c = new Core(scratch(name));
  c.shell = shell;
  await c.init();
  await c.saveServer({ baseUrl: fake.url });
  await until(() => c.models.length > 0);
  return c;
}

test("tools: the model's calls run, their results go back, and the answer that follows ends the turn", async () => {
  const copied: string[] = [];
  const c = await coreWith(
    "tools",
    {
      words: ["It's 42."],
      toolCalls: [
        { name: "calculate", arguments: JSON.stringify({ code: "6 * 7" }) },
        { name: "copy_text", arguments: JSON.stringify({ text: "42" }) },
      ],
    },
    { copy: (t) => copied.push(t) },
  );
  const { id } = c.send(null, "What's 6 times 7? Copy it");
  await until(() => !c.chat(id).running);
  const chat = c.chat(id);
  expect(chat.messages.map((m) => [m.role, m.role === "Tool" ? m.content : (m.shown ?? m.content)])).toEqual([
    ["User", "What's 6 times 7? Copy it"],
    ["Assistant", ""],
    ["Tool", "42"],
    ["Tool", "Copied."],
    ["Assistant", "It's 42."],
  ]);
  expect(chat.messages[1].toolCalls.map((t) => [t.id, t.name, t.state])).toEqual([
    ["t0", "calculate", "Done"],
    ["t1", "copy_text", "Done"],
  ]);
  expect(copied).toEqual(["42"]);
  // the second request carries the calls and their results, as the server expects them
  const second = fake!.requests.filter((r) => r.path.endsWith("/chat/completions"))[1].body.messages as {
    role: string;
    tool_calls?: unknown[];
    tool_call_id?: string;
  }[];
  expect(second.map((m) => m.role)).toEqual(["system", "user", "assistant", "tool", "tool"]);
  expect(second[2].tool_calls).toEqual([
    { id: "t0", type: "function", function: { name: "calculate", arguments: '{"code":"6 * 7"}' } },
    { id: "t1", type: "function", function: { name: "copy_text", arguments: '{"text":"42"}' } },
  ]);
  expect(second[4].tool_call_id).toBe("t1");
});

test("context: refused as too long, the results are cut to their start and the model answers without tools", async () => {
  const c = await coreWith("full", {
    words: ["From what I read."],
    fullAt: 2,
    toolCalls: [{ name: "calculate", arguments: JSON.stringify({ code: "'page '.repeat(600)" }) }],
  });
  const { id } = c.send(null, "Read a lot");
  await until(() => !c.chat(id).running);
  const chat = c.chat(id);
  expect(chat.messages.map((m) => m.role)).toEqual(["User", "Assistant", "Tool", "User", "Assistant"]);
  expect(chat.messages[2].content).toMatch(/^page page .*\n\[…cut: the context was full\]$/s);
  expect(chat.messages[2].content.length).toBeLessThan(700);
  expect(chat.messages[3]).toMatchObject({ auto: true });
  expect(chat.messages[4]).toMatchObject({ content: "From what I read.", error: null });
  // the last request offered no tools
  const asked = fake!.requests.filter((r) => r.path === "/v1/chat/completions" && !r.oneShot);
  expect(asked.at(-1)?.body.tools).toBeUndefined();
});

test("tools: opening a link waits for the user's OK; declined, the model is told", async () => {
  const opened: string[] = [];
  const c = await coreWith(
    "confirm",
    { words: ["Fine."], toolCalls: [{ name: "open_url", arguments: '{"url":"https://example.org/"}' }] },
    { openExternal: (u) => opened.push(u) },
  );
  const { id } = c.send(null, "Open example.org");
  await until(() => c.chat(id).messages[1]?.toolCalls[0]?.state === "Confirm");
  c.decide(id, "t0", false);
  await until(() => !c.chat(id).running);
  expect(opened).toEqual([]);
  expect(c.chat(id).messages[2].content).toBe("The user declined.");
  const again = c.send(id, "Open it now");
  await until(() => c.chat(again.id).messages.at(-1)?.toolCalls[0]?.state === "Confirm");
  c.decide(id, "t0", true);
  await until(() => !c.chat(id).running);
  expect(opened).toEqual(["https://example.org/"]);
});

const stubborn = { stubborn: true, toolCalls: [{ name: "copy_text", arguments: '{"text":"again"}' }] };
const chatRequests = () => fake!.requests.filter((r) => r.path.endsWith("/chat/completions") && !r.oneShot);

test("steps: a chat's answer pauses after many, tools kept, and goes on where it was", async () => {
  const copied: string[] = [];
  const c = await coreWith("stubborn", stubborn, { copy: (t) => copied.push(t) });
  const { id } = c.send(null, "Copy it");
  await until(() => !c.chat(id).running, 20000);
  expect(c.chat(id).paused).toBe(true);
  expect(chatRequests().length).toBe(PAUSE);
  expect(chatRequests().every((r) => "tools" in r.body)).toBe(true);
  expect(copied.length).toBe(PAUSE);
  // nothing was put in the model's way, and the last call has its result
  expect(c.chat(id).messages.filter((m) => m.auto)).toEqual([]);
  expect(c.chat(id).messages.at(-1)?.role).toBe("Tool");
  // still paused when the app starts again
  expect(new History(join(TMP, "stubborn", "chats")).load(id)?.paused).toBe(true);

  c.goOn(id);
  expect(c.chat(id).running).toBe(true);
  expect(c.chat(id).paused).toBe(false);
  await until(() => !c.chat(id).running, 20000);
  expect(chatRequests().length).toBe(2 * PAUSE);
  const sent = chatRequests()[PAUSE].body.messages as { role: string }[];
  expect(sent.at(-1)?.role).toBe("tool");
  expect(taken(c.chat(id).messages)).toBe(2 * PAUSE);

  // the user says something else instead: that's answered, with steps of its own
  c.send(id, "Something else");
  expect(c.chat(id).paused).toBe(false);
  expect(taken(c.chat(id).messages)).toBe(1);
  c.stop(id);
  await until(() => !c.chat(id).running);
  expect(c.chat(id).paused).toBe(false);
  c.goOn(id); // not paused: nothing to go on with
  expect(c.chat(id).running).toBe(false);
}, 60000);

test("steps: a scheduled task ends in an answer; the calls of its last step, offered no tools, don't run", async () => {
  const copied: string[] = [];
  const c = await coreWith("stubborn-alone", stubborn, { copy: (t) => copied.push(t) });
  const s = { id: "s", prompt: "Copy it", hour: 7, minute: 0, days: [], enabled: true, lastRun: 0 };
  c.schedules.put({ ...s, monthDay: 0, artifact: "" });
  await c.schedules.run("s");
  const asked = chatRequests();
  expect(asked.length).toBe(ALONE);
  expect(asked.slice(0, -1).every((r) => "tools" in r.body)).toBe(true);
  expect("tools" in asked[ALONE - 1].body).toBe(false);
  const chat = c.chat(c.history.chats[0].id);
  expect(chat.paused).toBe(false);
  expect(chat.messages.find((m) => m.auto)?.content).toBe(LAST_NOTE);
  expect(chat.messages.at(-2)?.toolCalls.map((t) => t.state)).toEqual(["Declined"]);
  expect(chat.messages.at(-1)).toMatchObject({ role: "Tool", content: NOT_RUN });
}, 60000);

test("steps: the same call with the same result again and again gets a note, another result or picture doesn't", () => {
  const r = new Repeats();
  const call = (result: string, name = "read_page") => ({ name, arguments: "{}", result });
  expect([r.note(call("a")), r.note(call("a")), r.note(call("b"))]).toEqual([null, null, null]);
  expect(r.note(call("a"))).toMatch(/^\[You made this same call 3 times/);
  const shots = new Repeats();
  for (const image of ["1", "2", "3", "4"]) expect(shots.note(call("Shown"), [image])).toBeNull();
  // far apart: not in circles
  const far = new Repeats();
  for (let i = 0; i < 30; i++) expect(far.note(call(i % 6 ? `${i}` : "same"))).toBeNull();
});

test("tools: a stop while one waits for its OK declines it, and the calls after it neither run nor wait", async () => {
  const opened: string[] = [];
  const url = (u: string) => ({ name: "open_url", arguments: JSON.stringify({ url: u }) });
  const c = await coreWith(
    "stop-confirm",
    { words: ["Fine."], toolCalls: [url("https://example.org/"), url("https://example.com/")] },
    { openExternal: (u) => opened.push(u) },
  );
  const { id } = c.send(null, "Open both");
  await until(() => c.chat(id).messages[1]?.toolCalls[0]?.state === "Confirm");
  c.stop(id);
  await until(() => !c.chat(id).running);
  expect(opened).toEqual([]);
  const chat = c.chat(id);
  expect(chat.messages[1].toolCalls.map((t) => t.state)).toEqual(["Declined", "Declined"]);
  expect(chat.messages.slice(2).map((m) => [m.role, m.content])).toEqual([
    ["Tool", "The user declined."],
    ["Tool", "Stopped by the user."],
  ]);
});

test("history: a chat deleted while its answer is written stays deleted", async () => {
  const c = await core(
    "delete-running",
    Array.from({ length: 100 }, (_, i) => `w${i} `),
    10,
  );
  const { id } = c.send(null, "Count");
  await until(() => c.chat(id).messages[1]?.content.length > 0);
  c.deleteChat(id);
  await until(() => !c.state().running.includes(id));
  await new Promise((r) => setTimeout(r, 100));
  expect(c.history.chats.some((x) => x.id === id)).toBe(false);
  // as the next launch reads it
  const read = new History(join(TMP, "delete-running", "chats"));
  expect(read.chats.some((x) => x.id === id)).toBe(false);
});

test("tools: a server that refuses them is asked again without, and from then on", async () => {
  const c = await coreWith("no-tools", { words: ["Hi"], noTools: true });
  const { id } = c.send(null, "Hello");
  await until(() => !c.chat(id).running);
  expect(c.chat(id).messages[1]).toMatchObject({ content: "Hi", error: null });
  const asked = fake!.requests.filter((r) => r.path.endsWith("/chat/completions") && !r.oneShot);
  expect(asked.map((r) => "tools" in r.body)).toEqual([true, false]);
});

test("tools: after a stop, half-written calls go and the others get a result, so the chat can go on", () => {
  const call = (id: string, state: "Streaming" | "Done" | "Waiting") => ({
    id,
    name: "web_search",
    arguments: state === "Streaming" ? '{"que' : '{"query":"x"}',
    state,
    result: state === "Done" ? "1. x" : "",
    browser: false,
    page: null,
  });
  const chat = {
    id: "c",
    task: "Chat",
    name: null,
    mailed: false,
    messages: [
      message("User", "find x"),
      message("Assistant", "", {
        toolCalls: [call("a", "Done"), call("b", "Waiting"), call("c", "Streaming")],
      }),
      message("Tool", "1. x", { toolCallId: "a" }),
    ],
  };
  mend(chat);
  expect(chat.messages.map((m) => [m.role, m.toolCallId, m.content])).toEqual([
    ["User", null, "find x"],
    ["Assistant", null, ""],
    ["Tool", "a", "1. x"],
    ["Tool", "b", "Stopped by the user."],
  ]);
  expect(chat.messages[1].toolCalls.map((t) => [t.id, t.state])).toEqual([
    ["a", "Done"],
    ["b", "Declined"],
  ]);
});

/** A stand-in for the shell's agents (src/agents.ts): "starts" the gateway as the fake server already running. */
class FakeAgents implements AgentsHost {
  started: { tailnet: boolean }[] = [];
  cancelled: string[] = [];
  #status: AgentsStatus = {
    state: "off",
    port: null,
    tailnet: [],
    agents: [{ id: "claude", name: "Claude Code", ready: true, why: null }],
    adapters: { installed: true, installing: false, progress: null, versions: {} },
    error: null,
    listed: 0,
  };
  #listeners: (() => void)[] = [];
  #port: number;
  constructor(port: number) {
    this.#port = port;
  }
  #set(patch: Partial<AgentsStatus>) {
    this.#status = { ...this.#status, ...patch };
    for (const l of this.#listeners) l();
  }
  async start(o: { tailnet: boolean }) {
    this.started.push(o);
    this.#set({ state: "on", port: this.#port });
  }
  async stop() {
    this.#set({ state: "off", port: null });
  }
  installs = 0;
  /** As the shell's: a gateway running takes the new agents (setAgents), then says so. */
  async installAdapters() {
    this.installs++;
    if (this.#status.state === "on") setTimeout(() => this.#set({ listed: this.#status.listed + 1 }), 50);
  }
  /** The adapters downloaded while the gateway runs: these agents become ready. */
  ready(ids: string[]) {
    this.#set({ agents: ids.map((id) => ({ id, name: id, ready: true, why: null })) });
  }
  async cancel(conversation: string) {
    this.cancelled.push(conversation);
  }
  status() {
    return this.#status;
  }
  onChange(l: () => void) {
    this.#listeners.push(l);
  }
}

test("agents: turned on, the gateway's models are listed as this PC's and answer; Stop tells the gateway", async () => {
  fake = await fakeServer({
    models: [{ id: "claude" }],
    words: Array.from({ length: 200 }, (_, i) => `w${i} `),
    delay: 10,
  });
  const agents = new FakeAgents(Number(new URL(fake.url).port));
  const c = new Core(scratch("agents"));
  c.shell = { agents };
  await c.init();
  expect(c.state().agents?.state).toBe("off");
  await c.setAgents({ on: true });
  expect(agents.started).toEqual([{ tailnet: false }]);
  await until(() => c.models.length > 0);
  expect(c.models.map((m) => [m.id, m.where])).toEqual([["claude", "this PC"]]);
  const { id } = c.send(null, "Hi");
  await until(() => c.chat(id).messages[1]?.content.length > 0);
  expect(fake.requests.at(-1)?.conversation).toBe(id);
  c.stop(id);
  await until(() => !c.chat(id).running);
  expect(agents.cancelled).toEqual([id]);
  // sharing on the tailnet restarts it with the tailnet; off, its models go
  await c.setAgents({ tailnet: true });
  expect(agents.started.at(-1)).toEqual({ tailnet: true });
  await c.setAgents({ on: false });
  await until(() => c.models.length === 0);
  await expect(readSettings(join(TMP, "agents", "settings.json"))).resolves.toMatchObject({
    agents: false,
    agentsTailnet: true,
  });
});

test("agents: an agent that becomes ready while the gateway runs is listed (its adapter downloaded)", async () => {
  const options = { models: [{ id: "opencode/deepseek/chat" }] as { id: string }[] };
  fake = await fakeServer(options);
  const agents = new FakeAgents(Number(new URL(fake.url).port));
  const c = new Core(scratch("agents-ready"));
  c.shell = { agents };
  await c.init();
  await c.setAgents({ on: true });
  await until(() => c.models.length === 1);
  options.models = [{ id: "claude" }, { id: "codex" }, { id: "opencode/deepseek/chat" }];
  agents.ready(["claude", "codex", "opencode"]);
  await until(() => c.models.length === 3);
  expect(c.models.map((m) => m.id)).toEqual(["claude", "codex", "opencode/deepseek/chat"]);
});

test("effort: picked per model, remembered, and sent with the request", async () => {
  fake = await fakeServer({
    models: [{ id: "qwen4", meta: { ready: true, efforts: ["low", "high", "off"] } }],
  });
  const c = new Core(scratch("effort"));
  await c.init();
  await c.saveServer({ baseUrl: fake.url, name: "pc" });
  await until(() => c.models.length === 1);
  await c.setEffort("qwen4", "high");
  let { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running);
  const sent = () => fake!.requests.filter((r) => r.body.model === "qwen4" && !r.oneShot).at(-1)?.body;
  expect(sent()?.reasoning_effort).toBe("high");
  await expect(readSettings(join(TMP, "effort", "settings.json"))).resolves.toMatchObject({
    efforts: { qwen4: "high" },
  });
  // Off: its off effort, and the template's switch
  await c.setEffort("qwen4", "off");
  ({ id } = c.send(id, "Again"));
  await until(() => !c.chat(id).running);
  expect(sent()).toMatchObject({
    reasoning_effort: "off",
    chat_template_kwargs: { enable_thinking: false, reasoning_effort: "off" },
  });
});

test("thinking: a model the Thinking switch had off is Off where it can be; an agent's thinking isn't touched", async () => {
  fake = await fakeServer({
    models: [
      { id: "qwen3", meta: { ready: true, enable_thinking: true } },
      { id: "claude/sonnet", owned_by: "acp-chat", meta: { efforts: ["low", "high", "max"] } },
    ],
  });
  const dir = scratch("thinking-old");
  // as the switch left them: on for no model
  writeFileSync(join(dir, "settings.json"), JSON.stringify({ servers: [], thinking: [] }));
  const c = new Core(dir);
  await c.init();
  await c.saveServer({ baseUrl: fake.url, name: "pc" });
  await until(() => c.models.length === 2);
  const ask = async (model: string) => {
    await c.setSettings({ model, server: fake!.url });
    const { id } = c.send(null, "Hi");
    await until(() => !c.chat(id).running);
    return fake!.requests.filter((r) => r.body.model === model && !r.oneShot).at(-1)?.body;
  };
  expect((await ask("qwen3"))?.chat_template_kwargs).toEqual({ enable_thinking: false });
  // the agents ignore enable_thinking, and have no off: nothing of it is sent
  const sonnet = await ask("claude/sonnet");
  expect(sonnet?.chat_template_kwargs).toBeUndefined();
  expect(sonnet?.reasoning_effort).toBeUndefined();
  // On, picked: kept, the old switch no longer speaks for it
  await c.setEffort("qwen3", "");
  expect((await ask("qwen3"))?.chat_template_kwargs).toEqual({ enable_thinking: true });
});

test("agents: adapters downloaded while the gateway runs: its new agents are listed once it has them", async () => {
  const options = { models: [{ id: "opencode/deepseek/chat" }] as { id: string }[] };
  fake = await fakeServer(options);
  const agents = new FakeAgents(Number(new URL(fake.url).port));
  const c = new Core(scratch("agents-install"));
  c.shell = { agents };
  await c.init();
  await c.setAgents({ on: true });
  await until(() => c.models.length === 1);
  options.models = [{ id: "claude/sonnet" }, { id: "opencode/deepseek/chat" }];
  await c.installAdapters();
  expect(agents.installs).toBe(1);
  // not started again: the running gateway took them
  expect(agents.started).toHaveLength(1);
  await until(() => c.models.length === 2);
  expect(c.models.map((m) => m.id)).toEqual(["claude/sonnet", "opencode/deepseek/chat"]);
});

test("files: a local model gets the file tools and the skills; a cloud one only once the user allows it", async () => {
  const c = await coreWith("cloud-files", {
    words: ["Ok."],
    models: [{ id: "claude/sonnet", owned_by: "acp-chat", meta: { agent: "claude" } }, { id: "gemma" }],
  });
  c.files.write("skills/tea/SKILL.md", "---\nname: tea\ndescription: Times tea\n---\nSteep.");
  const asked = () =>
    fake!.requests.filter((r) => r.path === "/v1/chat/completions" && !r.oneShot).at(-1)!.body;
  const names = (b: Record<string, unknown>) =>
    (b.tools as { function: { name: string } }[]).map((t) => t.function.name);
  const system = (b: Record<string, unknown>) => (b.messages as { content: string }[])[0].content;
  for (const [model, files] of [
    ["gemma", true],
    ["claude/sonnet", false],
  ] as const) {
    await c.setSettings({ model, server: fake!.url });
    const { id } = c.send(null, "Hi");
    await until(() => !c.chat(id).running);
    expect(names(asked()).includes("read_file")).toBe(files);
    expect(system(asked()).includes("tea: Times tea")).toBe(files);
  }
  await c.setSettings({ cloudFiles: true });
  const { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running);
  expect(names(asked())).toContain("write_file");
});

test("schedules: a task runs in a chat of its own, declines what needs the user, and says its answer", async () => {
  const notes: { title: string; body: string; chat?: string }[] = [];
  const c = await coreWith(
    "task-run",
    {
      words: ["Sunny, 18°."],
      toolCalls: [{ name: "open_url", arguments: '{"url":"https://example.org/"}' }],
    },
    { notify: (n) => notes.push(n), openExternal: () => {} },
  );
  c.schedules.put({
    id: "w",
    prompt: "The weather",
    hour: 7,
    minute: 0,
    days: [],
    enabled: true,
    lastRun: 0,
    monthDay: 0,
    artifact: "",
  });
  await c.schedules.run("w");
  const chat = c.chat(notes[0].chat!);
  expect(chat.name).toBe("⏰ The weather");
  expect(chat.messages[1].toolCalls[0].state).toBe("Declined");
  expect(notes).toEqual([{ title: "The weather", body: "Sunny, 18°.", chat: chat.id }]);
  c.stopAll();
});

test("pages: a page reads and writes the files at once, asks the model, and uses only tools that need no OK", async () => {
  const c = await coreWith("page-call", { words: ["Fine."] });
  expect(await c.pageCall("write", { path: "tasbih/count.json", text: "33" })).toBe(true);
  expect(await c.pageCall("read", { path: "tasbih/count.json" })).toBe("33");
  expect(await c.pageCall("read", { path: "nope.json" })).toBeNull();
  expect(JSON.parse((await c.pageCall("list", {})) as string)).toMatchObject([
    { path: "tasbih/count.json", size: 2 },
  ]);
  expect(await c.pageCall("ask", { prompt: "How are you?" })).toBe("Fine.");
  expect(await c.pageCall("tool", { name: "calculate", arguments: '{"code":"6*7"}' })).toBe("42");
  await expect(
    c.pageCall("tool", { name: "delete_file", arguments: '{"path":"tasbih/count.json"}' }),
  ).rejects.toThrow(/needs the user's OK/);
  expect(await c.pageCall("remove", { path: "tasbih/count.json" })).toBe(true);
  c.stopAll();
});

test("voice: with a speech-to-text model listed, what was said is written down by it", async () => {
  const c = await coreWith("voice", {
    models: [{ id: "gemma" }, { id: "whisper-large", owned_by: "llamatop", meta: { kind: "transcribe" } }],
  });
  expect(c.state().voice).toBe(true);
  expect(c.state().models.map((m) => m.id)).toEqual(["gemma"]);
  const text = await c.transcribe(wav(new Float32Array(16_000), 16_000));
  expect(text).toBe("Remind me to call Sami at five.");
  const form = String(fake!.requests.find((r) => r.path === "/v1/audio/transcriptions")?.body.form);
  expect(form).toContain('name="model"\r\n\r\nwhisper-large');
  expect(form).toContain('filename="speech.wav"');
  c.stopAll();
});

test("voice: the recording is a 16-bit mono WAV", () => {
  const w = wav(new Float32Array([0, 1, -1]), 16_000);
  const v = new DataView(w.buffer);
  expect(new TextDecoder().decode(w.subarray(0, 4))).toBe("RIFF");
  expect([
    v.getUint16(22, true),
    v.getUint32(24, true),
    v.getUint16(34, true),
    v.getUint32(40, true),
  ]).toEqual([1, 16_000, 16, 6]);
  expect([v.getInt16(44, true), v.getInt16(46, true), v.getInt16(48, true)]).toEqual([0, 32767, -32768]);
});
