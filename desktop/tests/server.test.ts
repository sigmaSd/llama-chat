import { scratch } from "./_env.ts";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterEach, expect, test } from "vite-plus/test";
import { Core } from "../src/core.ts";
import { cookieName } from "../src/guard.ts";
import { keptPort, type Served, serve } from "../src/server.ts";

let served: Served | undefined;
afterEach(() => served?.close());

async function start(name: string) {
  const dir = scratch(name);
  writeFileSync(join(dir, "index.html"), "<p>hi</p>");
  const core = new Core(join(dir, "state"));
  await core.init();
  served = await serve(core, dir);
  const port = new URL(served.origin).port;
  return { core, cookie: `${cookieName(Number(port))}=${served.secret}` };
}

test("server: nothing without the window's cookie", async () => {
  const { cookie } = await start("guard");
  expect((await fetch(`${served!.origin}/api/state`)).status).toBe(403);
  const r = await fetch(`${served!.origin}/api/state`, { headers: { cookie } });
  expect(r.status).toBe(200);
  expect(((await r.json()) as { chats: unknown[] }).chats).toEqual([]);
  const page = await fetch(`${served!.origin}/`, { headers: { cookie } });
  expect(page.headers.get("content-security-policy")).toContain("default-src 'self'");
});

test("server: changes need the app's header; a user's mistake is a 400 with its sentence", async () => {
  const { cookie } = await start("actions");
  const post = (headers: Record<string, string>) =>
    fetch(`${served!.origin}/api/send`, {
      method: "POST",
      headers: { cookie, ...headers },
      body: '{"text":"hi"}',
    });
  expect((await post({})).status).toBe(403);
  const r = await post({ "x-llamachat": "1" });
  expect(r.status).toBe(400);
  expect(await r.json()).toEqual({ error: "Add your server's address in Settings first" });
});

test("server: the port is kept from one launch to the next", async () => {
  const file = join(scratch("port"), "port");
  const first = await keptPort(file);
  expect(first).toBeGreaterThanOrEqual(20000);
  expect(first).toBeLessThan(32000);
  expect(await keptPort(file)).toBe(first);
});
