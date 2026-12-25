import { afterEach, expect, test } from "vite-plus/test";
import { type ApiMessage, type Event, Gateway, parse } from "../src/gateway.ts";
import { type Fake, fakeServer } from "./_server.ts";

let fake: Fake | undefined;
afterEach(() => fake?.close());

const collect = async (it: AsyncIterable<Event>) => {
  const out: Event[] = [];
  for await (const e of it) out.push(e);
  return out;
};

test("gateway: lists the models with llamatop's meta", async () => {
  fake = await fakeServer({ key: "k1" });
  const models = await new Gateway().models({ baseUrl: fake.url, apiKey: "k1" });
  expect(models).toEqual([
    {
      id: "qwen",
      ready: false,
      context: 32768,
      kind: "chat",
      efforts: [],
      owner: "",
      title: "",
      description: "",
      agent: "",
      opens: "",
      thinkingSwitch: false,
    },
    {
      id: "gemma",
      ready: true,
      context: 8192,
      kind: "chat",
      efforts: [],
      owner: "",
      title: "",
      description: "",
      agent: "",
      opens: "",
      thinkingSwitch: false,
    },
    {
      id: "whisper",
      ready: true,
      context: 0,
      kind: "transcribe",
      efforts: [],
      owner: "",
      title: "",
      description: "",
      agent: "",
      opens: "",
      thinkingSwitch: false,
    },
  ]);
  expect(fake.requests[0].auth).toBe("Bearer k1");
});

test("gateway: the server's own error message comes through", async () => {
  fake = await fakeServer({ key: "right" });
  await expect(new Gateway().models({ baseUrl: fake.url, apiKey: "wrong" })).rejects.toThrow(
    "401: Invalid API key",
  );
});

test("gateway: llama-server on its own: whether it can stop thinking is read from its template (/props)", async () => {
  const fake = await fakeServer({
    models: [{ id: "qwen3.gguf", owned_by: "llamacpp", meta: { n_ctx_train: 40960 } }],
    template:
      "{%- if enable_thinking is defined and enable_thinking is false %}<think>\n\n</think>{%- endif %}",
  });
  try {
    const [m] = await new Gateway().models({ baseUrl: fake.url, apiKey: "" });
    expect(m).toMatchObject({ id: "qwen3.gguf", thinkingSwitch: true, efforts: [] });
  } finally {
    fake.close();
  }
});

test("gateway: streams reasoning, text and timings, with thinking asked through the template", async () => {
  fake = await fakeServer({ reasoning: "Hmm.", words: ["Hi", " you"] });
  const events = await collect(
    new Gateway().stream(
      { baseUrl: fake.url, apiKey: "" },
      { model: "gemma", thinking: true, messages: [{ role: "user", content: "hello" }] },
    ),
  );
  expect(events).toEqual([
    { type: "text", reasoning: "Hmm.", content: undefined },
    { type: "text", reasoning: undefined, content: "Hi" },
    { type: "text", reasoning: undefined, content: " you" },
    { type: "stats", perSecond: 42.5, cached: 10, prompt: 20, predicted: 3 },
  ]);
  expect(fake.requests[0].body).toMatchObject({
    model: "gemma",
    stream: true,
    chat_template_kwargs: { enable_thinking: true },
  });
});

test("gateway: llama-server on its own: efforts listed as a map's keys (Muse Glimmer) are read from its template", async () => {
  const fake = await fakeServer({
    models: [{ id: "muse.gguf", owned_by: "llamacpp", meta: { n_ctx_train: 1048576 } }],
    template:
      "{%- set reasoning_effort_map = {'xhigh': 512, 'low': 8, 'medium': 32, 'high': 256} -%}" +
      "{%- if not (reasoning_effort is string and reasoning_effort in reasoning_effort_map) -%}{%- endif -%}",
  });
  try {
    const [m] = await new Gateway().models({ baseUrl: fake.url, apiKey: "" });
    expect(m).toMatchObject({
      id: "muse.gguf",
      thinkingSwitch: false,
      efforts: ["low", "medium", "high", "xhigh"],
    });
  } finally {
    fake.close();
  }
});

test("gateway: a model's efforts and owner are read; an effort goes as reasoning_effort and to the template", async () => {
  fake = await fakeServer({
    models: [
      {
        id: "qwen4",
        owned_by: "llamatop",
        meta: { efforts: ["xhigh", "high", "low", "off", 3] },
      },
      { id: "claude/opus", meta: { efforts: ["default", "max", "low", "ultra"] } },
    ],
  });
  const g = new Gateway();
  const e = { baseUrl: fake.url, apiKey: "" };
  const [m, claude] = await g.models(e);
  expect(m).toMatchObject({ efforts: ["low", "high", "xhigh", "off"], owner: "llamatop" });
  // "default" is the window's own; one it doesn't know goes last
  expect(claude.efforts).toEqual(["low", "max", "ultra"]);
  await collect(g.stream(e, { model: "qwen4", thinking: true, effort: "xhigh", messages: [] }));
  expect(fake.requests[1].body).toMatchObject({
    reasoning_effort: "xhigh",
    chat_template_kwargs: { enable_thinking: true, reasoning_effort: "xhigh" },
  });
  await collect(g.stream(e, { model: "qwen4", thinking: true, messages: [] }));
  expect(fake.requests[2].body).not.toHaveProperty("reasoning_effort");
});

test("gateway: a server refusing chat_template_kwargs is asked again without it, and remembered", async () => {
  fake = await fakeServer({ strict: true });
  const g = new Gateway();
  const e = { baseUrl: fake.url, apiKey: "" };
  const ask = () =>
    collect(g.stream(e, { model: "m", thinking: false, messages: [{ role: "user", content: "x" }] }));
  expect((await ask()).length).toBeGreaterThan(0);
  await ask();
  const asked = fake.requests.map((r) => "chat_template_kwargs" in r.body);
  expect(asked).toEqual([true, false, false]);
});

test("gateway: a server refusing reasoning_content is asked again without it, and remembered", async () => {
  fake = await fakeServer({ noReasoning: true });
  const g = new Gateway();
  const e = { baseUrl: fake.url, apiKey: "" };
  const messages: ApiMessage[] = [
    { role: "user", content: "x" },
    { role: "assistant", content: "", reasoning_content: "why", tool_calls: [] },
  ];
  const ask = () => collect(g.stream(e, { model: "m", messages }));
  expect((await ask()).length).toBeGreaterThan(0);
  await ask();
  const asked = fake.requests.map((r) => JSON.stringify(r.body).includes("reasoning_content"));
  expect(asked).toEqual([true, false, false]);
});

test("gateway: a server that isn't running gets a sentence saying what to check", async () => {
  await expect(new Gateway().models({ baseUrl: "http://127.0.0.1:39999/v1", apiKey: "" })).rejects.toThrow(
    /Can't reach 127\.0\.0\.1:39999: is the server running/,
  );
  await expect(new Gateway().models({ baseUrl: "", apiKey: "" })).rejects.toThrow(/Settings/);
});

test("gateway: tool call pieces and errors in the stream", () => {
  const tool = JSON.stringify({
    choices: [
      { delta: { tool_calls: [{ index: 0, id: "c1", function: { name: "web_search", arguments: '{"q' } }] } },
    ],
  });
  expect([...parse(tool)]).toEqual([
    { type: "tool", index: 0, id: "c1", name: "web_search", arguments: '{"q' },
  ]);
  expect(() => [...parse(JSON.stringify({ error: { message: "context full" } }))]).toThrow("context full");
});
