import { expect, test } from "vite-plus/test";
import { effortName, label, modelKey, type PickerModel, sections, used, VERSIONS } from "../src/picker.ts";

const PC = "this PC";
const llamatop = (id: string, ready = true): PickerModel => ({
  id,
  server: "http://127.0.0.1:9931/v1",
  where: "127.0.0.1",
  ready,
  owner: "llamatop",
});
const agent = (id: string, more: Partial<PickerModel> = {}): PickerModel => ({
  id,
  server: "http://127.0.0.1:9932/v1",
  where: PC,
  ready: true,
  agent: id.split("/")[0],
  ...more,
});
// Claude as the gateway lists it: its own entry, its "default", aliases, and the full ids behind them
const claude = [
  agent("claude"),
  agent("claude/default", {
    description: "Use the default model (currently Sonnet 5) · Best for everyday tasks",
  }),
  agent("claude/opus"),
  agent("claude/sonnet"),
  agent("claude/haiku"),
  agent("claude/claude-opus-4-8"),
  agent("claude/claude-haiku-4-5-20251001"),
];
const opencode = ["cerebras", "deepseek", "github-copilot"].flatMap((p) =>
  [1, 2, 3].map((n) => agent(`opencode/${p}/model-${n}`)),
);
const models = [
  llamatop("Qwen4-35B-A3B"),
  llamatop("gemma-4", false),
  ...claude,
  agent("codex", { opens: "gpt-6.3-astra" }),
  agent("codex/gpt-6.3-astra", { title: "GPT-6.3 Astra" }),
  agent("opencode"),
  ...opencode,
];

const titles = (s: ReturnType<typeof sections>) => s.map((x) => [x.title, x.note]);
const names = (s: ReturnType<typeof sections>[number]) => s.rows.map((r) => r.name);

test("picker: a section per server and per agent", () => {
  expect(titles(sections(models, { agentsServer: PC }))).toEqual([
    ["llamatop", "127.0.0.1"],
    ["Claude", PC],
    ["Codex", PC],
    ["opencode", PC],
  ]);
});

test("picker: an agent's default is one row, saying what it resolves to; its own 'default' isn't listed again", () => {
  const [, c, x, o] = sections(models, { agentsServer: PC });
  expect(names(c)).toEqual(["Your default · Sonnet 5", "Opus", "Sonnet", "Haiku"]);
  // the gateway's word for it, and the agent's name for that model
  expect(names(x)).toEqual(["Your default · GPT-6.3 Astra", "GPT-6.3 Astra"]);
  // nothing known: no guess
  expect(names(o)).toEqual(["Your default"]);
});

test("picker: the gateway's names as the agents give them (titles, the model a session opens with)", () => {
  const today = [
    agent("claude", { opens: "opus", title: "Opus 5.5", description: "Best for everyday, complex tasks" }),
    agent("claude/default", { title: "Default (recommended)", description: "Opus 5.5" }),
    agent("claude/opus", { title: "Opus" }),
    agent("claude/claude-opus-4-8", { title: "Opus 4.8" }),
    agent("codex", { opens: "gpt-6.2-sol", title: "6.2 Sol" }),
    agent("codex/gpt-6.2-sol", { title: "6.2 Sol" }),
    agent("opencode", { opens: "deepseek/deepseek-v4-pro", title: "deepseek/DeepSeek V4 Pro" }),
    agent("opencode/deepseek/deepseek-v4-pro", { title: "deepseek/DeepSeek V4 Pro" }),
  ];
  const [c, x, o] = sections(today, { agentsServer: PC });
  expect(names(c)).toEqual(["Your default · Opus 5.5", "Opus"]);
  expect(c.folders.map((f) => [f.title, f.rows.map((r) => r.name)])).toEqual([[VERSIONS, ["Opus 4.8"]]]);
  expect(names(x)).toEqual(["Your default · 6.2 Sol", "6.2 Sol"]);
  expect(names(o)).toEqual(["Your default · DeepSeek V4 Pro"]);
  expect(o.folders[0].rows.map((r) => r.name)).toEqual(["DeepSeek V4 Pro"]);
  expect(label(today[0], today, PC)).toEqual({ name: "Opus 5.5", where: "Claude" });
  // without the gateway's word, Claude's "default" says which model it is
  const older = [agent("claude"), agent("claude/default", { description: "Opus 5.5" })];
  expect(names(sections(older, { agentsServer: PC })[0])).toEqual(["Your default · Opus 5.5"]);
});

test("picker: Claude's full ids go in Other versions, after the providers", () => {
  const [, c, , o] = sections(models, { agentsServer: PC });
  expect(c.folders.map((f) => [f.title, f.rows.map((r) => r.name)])).toEqual([
    [VERSIONS, ["claude-opus-4-8", "claude-haiku-4-5-20251001"]],
  ]);
  expect(o.folders.map((f) => [f.title, f.rows.length])).toEqual([
    ["cerebras", 3],
    ["deepseek", 3],
    ["github-copilot", 3],
  ]);
  expect(o.folders[1].rows[0].name).toBe("model-1");
});

test("picker: only the exception is marked: llamatop's running models say loaded, nothing says 'starts when asked'", () => {
  const [l, c] = sections(models, { agentsServer: PC });
  expect(l.rows.map((r) => [r.name, r.loaded, r.note])).toEqual([
    ["Qwen4-35B-A3B", true, ""],
    ["gemma-4", false, ""],
  ]);
  // all running: nothing to say
  expect(c.rows.some((r) => r.loaded)).toBe(false);
  const allUp = sections([llamatop("a"), llamatop("b")], { agentsServer: PC });
  expect(allUp[0].rows.some((r) => r.loaded)).toBe(false);
});

test("picker: a server's few models with providers stay a list; many go in folders", () => {
  const server = (id: string): PickerModel => ({
    id,
    server: "https://openrouter.ai/api/v1",
    where: "openrouter",
    ready: true,
  });
  const few = sections([server("openai/gpt-5"), server("openai/gpt-5-mini")], { agentsServer: PC });
  expect(names(few[0])).toEqual(["openai/gpt-5", "openai/gpt-5-mini"]);
  const many = Array.from({ length: 20 }, (_, i) => server(`${i % 2 ? "openai" : "google"}/m${i}`));
  expect(sections(many, { agentsServer: PC })[0].folders.map((f) => f.title)).toEqual(["google", "openai"]);
});

test("picker: a search matches names, ids and descriptions, every word", () => {
  const s = sections(models, { agentsServer: PC, query: "deep 3" });
  expect(titles(s)).toEqual([["opencode", PC]]);
  expect(s[0].folders.map((f) => [f.title, f.rows.map((r) => r.name)])).toEqual([["deepseek", ["model-3"]]]);
  // the name ("Astra"), the id ("4-8")
  expect(names(sections(models, { agentsServer: PC, query: "astra" })[0])).toEqual([
    "Your default · GPT-6.3 Astra",
    "GPT-6.3 Astra",
  ]);
  expect(sections(models, { agentsServer: PC, query: "4-8" })[0].folders[0].rows[0].name).toBe(
    "claude-opus-4-8",
  );
  expect(sections(models, { agentsServer: PC, query: "nothing like it" })).toEqual([]);
});

test("picker: Recent has the models used last, at most five, with where they come from", () => {
  let recent: string[] = [];
  for (const id of [
    "claude/haiku",
    "claude/opus",
    "gone",
    "codex",
    "claude/sonnet",
    "claude",
    "claude/sonnet",
  ])
    recent = used(recent, modelKey(agent(id).server, id));
  recent = used(recent, modelKey(llamatop("x").server, "Qwen4-35B-A3B"));
  const [first] = sections(models, { agentsServer: PC, recent });
  expect(first.title).toBe("Recent");
  expect(first.rows.map((r) => [r.name, r.note])).toEqual([
    ["Qwen4-35B-A3B", "llamatop"],
    ["Sonnet", "Claude"],
    ["Sonnet 5", "Claude"],
    ["GPT-6.3 Astra", "Codex"],
    ["Opus", "Claude"],
  ]);
  // not while searching
  expect(sections(models, { agentsServer: PC, recent, query: "codex" })[0].title).toBe("Codex");
});

test("picker: the button shows the model's name and where it comes from", () => {
  expect(label(models[0], models, PC)).toEqual({ name: "Qwen4-35B-A3B", where: "llamatop · 127.0.0.1" });
  expect(label(agent("claude/sonnet"), models, PC)).toEqual({ name: "Sonnet", where: "Claude" });
  expect(label(agent("claude"), models, PC)).toEqual({ name: "Sonnet 5", where: "Claude" });
  expect(label(agent("opencode"), models, PC)).toEqual({ name: "opencode's default", where: "opencode" });
  expect(label(agent("opencode/deepseek/chat"), models, PC)).toEqual({
    name: "deepseek/chat",
    where: "opencode",
  });
});

test("picker: efforts by name", () => {
  expect(["", "low", "xhigh", "persistent"].map(effortName)).toEqual([
    "Default",
    "Low",
    "Extra high",
    "Persistent",
  ]);
});
