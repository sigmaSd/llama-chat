import { TMP, scratch } from "./_env.ts";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterEach, expect, test } from "vite-plus/test";
import { apiMessages, cleanTitle, Core } from "../src/core.ts";
import { History, message } from "../src/history.ts";
import { readSettings } from "../src/settings.ts";
import { type Fake, fakeServer } from "./_server.ts";

let fake: Fake | undefined;
afterEach(() => fake?.close());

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
  await c.setSettings({ baseUrl: fake.url });
  await until(() => c.models.length > 0);
  return c;
}

test("core: a request gets its answer streamed, saved, and the chat a title from the model", async () => {
  const c = await core("send", ["Fajr", " times"]);
  const { id } = c.send(null, "When is fajr in Tunis?");
  await until(() => !c.chat(id).running && c.history.chats[0]?.title === "Fajr times");
  const chat = c.chat(id);
  expect(chat.messages.map((m) => [m.role, m.content])).toEqual([
    ["User", "When is fajr in Tunis?"],
    ["Assistant", "Fajr times"],
  ]);
  expect(chat.messages[1].stats).toEqual([42.5, 10, 20, 3]);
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

test("core: the transcribe model is not offered for chat", async () => {
  const c = await core("models");
  expect(c.state().models.map((m) => m.id)).toEqual(["qwen", "gemma"]);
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

test("core: an unreachable server leaves the error on the answer", async () => {
  const c = new Core(scratch("down"));
  await c.init();
  await c.setSettings({ baseUrl: "http://127.0.0.1:39999/v1", model: "x" });
  const { id } = c.send(null, "Hi");
  await until(() => !c.chat(id).running);
  expect(c.chat(id).messages[1].error).toMatch(/Can't reach/);
  expect(() => new Core(scratch("none")).send(null, "Hi")).toThrow(/server's address/);
});

test("settings: the key is kept protected, and never sent to the window", async () => {
  const dir = scratch("key");
  const c = new Core(dir);
  c.shell = { protect: { encrypt: async (t) => `enc:${t}`, decrypt: async (t) => t.slice(4) } };
  await c.init();
  await c.setSettings({ apiKey: "secret", theme: "dark" });
  const file = readFileSync(join(dir, "settings.json"), "utf8");
  expect(file).not.toContain('"secret"');
  expect(file).toContain("enc:secret");
  expect(await readSettings(join(dir, "settings.json"), c.shell.protect)).toMatchObject({
    apiKey: "secret",
    theme: "dark",
  });
  expect(JSON.stringify(c.state())).not.toContain("secret");
  expect(c.state().settings.hasKey).toBe(true);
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

test("titles: labels, markdown and quotes go; a judgement of the answer is no title", () => {
  expect(cleanTitle("**Title:** “Fixing a leaking tap”.")).toBe("Fixing a leaking tap");
  expect(cleanTitle("# Fajr times in Tunis\nmore")).toBe("Fajr times in Tunis");
  expect(cleanTitle("The assistant's response appears to be")).toBeNull();
  expect(cleanTitle("أوقات الفجر في تونس")).toBe("أوقات الفجر في تونس");
});
