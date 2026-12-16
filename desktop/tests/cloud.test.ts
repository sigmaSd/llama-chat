import { expect, test } from "vite-plus/test";
import { cloudOf, localHost } from "../src/cloud.ts";

const at = (server: string, more: { id?: string; owner?: string; agent?: string } = {}) => ({
  id: "m",
  server,
  ...more,
});

test("cloud: the user's own computers are local, a public address is someone's cloud", () => {
  for (const h of [
    "localhost",
    "127.0.0.1",
    "::1",
    "my-pc.tail1234.ts.net",
    "pc",
    "192.168.1.20",
    "10.0.0.5",
    "100.64.0.1",
    "nas.local",
    "fd12::1",
  ])
    expect([h, localHost(h)]).toEqual([h, true]);
  for (const h of ["api.openai.com", "8.8.8.8", "fd.example.com", "100.200.1.1"])
    expect([h, localHost(h)]).toEqual([h, false]);
  expect(cloudOf(at("http://127.0.0.1:9931/v1"))).toBe("");
  expect(cloudOf(at("https://openrouter.ai/api/v1"))).toBe("openrouter.ai");
});

test("cloud: the agents run at their company, wherever the gateway is; opencode by its provider", () => {
  const gw = "http://127.0.0.1:9932/v1";
  expect(cloudOf(at(gw, { id: "claude/sonnet", agent: "claude" }))).toBe("Anthropic");
  expect(cloudOf(at(gw, { id: "codex/gpt-6.2-sol", owner: "acp-chat" }))).toBe("OpenAI");
  expect(cloudOf(at(gw, { id: "opencode/deepseek/deepseek-v4-pro", agent: "opencode" }))).toBe("DeepSeek");
  expect(cloudOf(at(gw, { id: "opencode/ollama/qwen3", agent: "opencode" }))).toBe("");
  expect(cloudOf(at(gw, { id: "opencode", agent: "opencode" }))).toBe("opencode's provider");
});
