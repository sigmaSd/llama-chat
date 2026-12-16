import { expect, test } from "vite-plus/test";
import { label, modelKey, type PickerModel, sections, used } from "../src/picker.ts";

const PC = "this PC";
const llamatop = (id: string, ready = true): PickerModel => ({
  id,
  server: "http://127.0.0.1:9931/v1",
  where: "127.0.0.1",
  ready,
  owner: "llamatop",
});
const agent = (id: string): PickerModel => ({
  id,
  server: "http://127.0.0.1:9932/v1",
  where: PC,
  ready: true,
});
const opencode = ["cerebras", "deepseek", "github-copilot"].flatMap((p) =>
  [1, 2, 3, 4, 5].map((n) => agent(`opencode/${p}/model-${n}`)),
);
const models = [
  llamatop("Qwen4-35B-A3B"),
  llamatop("gemma-4", false),
  agent("claude"),
  agent("codex"),
  ...opencode,
];

const titles = (s: ReturnType<typeof sections>) => s.map((x) => [x.title, x.note]);

test("picker: a section per server and per agent, short names, opencode's models in a folder per provider", () => {
  const s = sections(models, { agentsServer: PC });
  expect(titles(s)).toEqual([
    ["llamatop", "127.0.0.1"],
    ["Claude", PC],
    ["Codex", PC],
    ["opencode", PC],
  ]);
  expect(s[0].rows.map((r) => [r.name, r.note])).toEqual([
    ["Qwen4-35B-A3B", ""],
    ["gemma-4", "starts when asked"],
  ]);
  expect(s[1].rows.map((r) => r.name)).toEqual(["As set up"]);
  expect(s[3].rows).toEqual([]);
  expect(s[3].folders.map((f) => [f.title, f.rows.length])).toEqual([
    ["cerebras", 5],
    ["deepseek", 5],
    ["github-copilot", 5],
  ]);
  expect(s[3].folders[1].rows[0].name).toBe("model-1");
});

test("picker: an agent's own models (claude/sonnet) are listed by their names, not in folders", () => {
  const s = sections([agent("claude/sonnet"), agent("claude/opus")], { agentsServer: PC });
  expect(titles(s)).toEqual([["Claude", PC]]);
  expect(s[0].rows.map((r) => r.name)).toEqual(["sonnet", "opus"]);
});

test("picker: a server's few models with providers stay a list; many go in folders", () => {
  const server = (id: string): PickerModel => ({
    id,
    server: "https://openrouter.ai/api/v1",
    where: "openrouter",
    ready: true,
  });
  const few = sections([server("openai/gpt-5"), server("openai/gpt-5-mini")], { agentsServer: PC });
  expect(few[0].rows.map((r) => r.name)).toEqual(["openai/gpt-5", "openai/gpt-5-mini"]);
  const many = Array.from({ length: 20 }, (_, i) => server(`${i % 2 ? "openai" : "google"}/m${i}`));
  expect(sections(many, { agentsServer: PC })[0].folders.map((f) => f.title)).toEqual(["google", "openai"]);
});

test("picker: a search keeps the models matching every word, in any part of where they are", () => {
  const s = sections(models, { agentsServer: PC, query: "deep 3" });
  expect(titles(s)).toEqual([["opencode", PC]]);
  expect(s[0].folders.map((f) => [f.title, f.rows.map((r) => r.name)])).toEqual([["deepseek", ["model-3"]]]);
  expect(titles(sections(models, { agentsServer: PC, query: "LLAMATOP qwen" }))).toEqual([
    ["llamatop", "127.0.0.1"],
  ]);
  expect(sections(models, { agentsServer: PC, query: "nothing like it" })).toEqual([]);
});

test("picker: the models used last come first, those no longer listed left out", () => {
  let recent: string[] = [];
  recent = used(recent, modelKey(agent("codex").server, "codex"));
  recent = used(recent, modelKey(llamatop("x").server, "gone"));
  recent = used(recent, modelKey(llamatop("x").server, "Qwen4-35B-A3B"));
  recent = used(recent, modelKey(agent("codex").server, "codex"));
  const [first] = sections(models, { agentsServer: PC, recent });
  expect(first.title).toBe("Recent");
  expect(first.rows.map((r) => [r.name, r.note])).toEqual([
    ["Codex, as set up", "Codex"],
    ["Qwen4-35B-A3B", "llamatop"],
  ]);
  // not while searching
  expect(sections(models, { agentsServer: PC, recent, query: "codex" })[0].title).toBe("Codex");
});

test("picker: the button shows the model's name and where it comes from", () => {
  expect(label(llamatop("Qwen4-35B-A3B"), PC)).toEqual({
    name: "Qwen4-35B-A3B",
    where: "llamatop · 127.0.0.1",
  });
  expect(label(agent("opencode/deepseek/chat"), PC)).toEqual({ name: "deepseek/chat", where: "opencode" });
  expect(label(agent("claude"), PC)).toEqual({ name: "Claude, as set up", where: "Claude" });
});
