import { scratch } from "./_env.ts";
import { expect, test } from "vite-plus/test";
import {
  address,
  type BrowserPage,
  type ChatBrowser,
  FRESH,
  Numbers,
  remember,
  remembered,
} from "../src/browser.ts";
import { Core } from "../src/core.ts";
import { fakeServer } from "./_server.ts";
import type { ToolCallRecord } from "../src/history.ts";
import { run, type ToolEnv } from "../src/tools.ts";

const call = (name: string, a: Record<string, unknown> = {}): ToolCallRecord => ({
  id: "c",
  name,
  arguments: JSON.stringify(a),
  state: "Waiting",
  result: "",
  browser: false,
  page: null,
});

/** A browser that gives the pages it's told, and keeps what it was asked. */
function fakeBrowser(pages: Record<string, BrowserPage>) {
  const did: string[] = [];
  const followed = { times: 0 };
  const at = (url: string) => pages[url] ?? { url, title: "", text: "", check: false };
  const b: ChatBrowser = {
    open: async (url, newTab) => (did.push(`open ${url}${newTab ? " in a new tab" : ""}`), at(url)),
    click: async (n) => (did.push(`click ${n}`), at(`click ${n}`)),
    type: async (n, text, submit) => (did.push(`type ${n} ${text} ${submit}`), at(`type ${n}`)),
    screenshot: async () => (did.push("screenshot"), "data:image/jpeg;base64,AAAA"),
    show: (url) => void did.push(`show ${url ?? ""}`),
    follow: () => void followed.times++,
    tabs: () => [
      { id: 1, url: "https://a.example/", title: "A", active: true, loading: false },
      { id: 3, url: "https://b.example/", title: "B", active: false, loading: false },
    ],
    select: async (tab) => (did.push(`select ${tab}`), at(`tab ${tab}`)),
    close: (tab) => void did.push(`close ${tab}`),
  };
  return { b, did, followed };
}

const env = (browser: ChatBrowser, more: Partial<ToolEnv> = {}): ToolEnv => ({
  searxng: "",
  confirm: async () => false,
  browser,
  ...more,
});

test("browser: a page opened reads with its numbers; clicking and typing go on from it", async () => {
  const shop: BrowserPage = {
    url: "https://shop.example/",
    title: "Shop",
    text: "[1: search field “Search”]\n# Kettles\n[2] Red kettle 30 €",
    check: false,
  };
  const { b, did } = fakeBrowser({
    "https://shop.example/": shop,
    "click 2": { url: "https://shop.example/red", title: "Red kettle", text: "30 €, in stock", check: false },
    "type 1": { url: "https://shop.example/?q=tea", title: "Tea", text: "No results", check: false },
  });
  const c = call("browse", { url: "https://shop.example/" });
  const out = await run(c, env(b));
  expect(out).toBe(
    "Title: Shop\nAddress: https://shop.example/\n(In the browser: browser_click and browser_type take the [numbers].)\n\n" +
      shop.text,
  );
  expect([c.state, c.browser, c.page]).toEqual(["Done", true, "https://shop.example/"]);
  expect(await run(call("browser_click", { number: 2 }), env(b))).toContain("30 €, in stock");
  expect(await run(call("browser_type", { number: 1, text: "tea" }), env(b))).toContain("No results");
  expect(did).toEqual(["open https://shop.example/", "click 2", "type 1 tea true"]);
});

test("browser: never this computer or the local network", async () => {
  const { b, did } = fakeBrowser({});
  const c = call("browse", { url: "http://192.168.1.1/" });
  expect(await run(c, env(b))).toMatch(/^Failed: addresses on this computer/);
  expect(c.state).toBe("Failed");
  expect(did).toEqual([]);
});

test("browser: a check that doesn't pass comes up on the user's screen; with no one there, it's left", async () => {
  const wall = { url: "https://walled.example/", title: "Just a moment...", text: "", check: true };
  const { b, did } = fakeBrowser({ "https://walled.example/": wall });
  expect(await run(call("browse", { url: wall.url }), env(b))).toMatch(
    /beside the chat now: tell the user to pass the check there/,
  );
  expect(did).toEqual(["open https://walled.example/", "show "]);
  did.length = 0;
  expect(await run(call("browse", { url: wall.url }), env(b, { unattended: true }))).toMatch(
    /use another source/,
  );
  expect(did).toEqual(["open https://walled.example/"]);
});

test("browser: a long page is read on with read_page, from what the browser read", async () => {
  const text = Array.from({ length: 2000 }, (_, i) => `Line ${i} of the listing.`).join("\n");
  const { b, did } = fakeBrowser({
    "https://long.example/": { url: "https://long.example/", title: "L", text, check: false },
  });
  const first = await run(call("browse", { url: "https://long.example/" }), env(b));
  const to = Number(/read_page with offset (\d+)/.exec(first)?.[1]);
  expect(to).toBeGreaterThan(8000);
  const next = await run(call("read_page", { url: "https://long.example/", offset: to }), env(b));
  expect(next).toContain(text.slice(to, to + 40));
  expect(did).toEqual(["open https://long.example/"]); // not opened again
});

test("browser: a screenshot goes to the model as an image", async () => {
  const { b } = fakeBrowser({});
  const shots: string[] = [];
  const c = call("browser_screenshot");
  expect(await run(c, env(b, { image: (s) => shots.push(s) }))).toMatch(/screenshot follows/);
  expect(shots).toEqual(["data:image/jpeg;base64,AAAA"]);
  expect(c.browser).toBe(true);
});

test("browser: without one (tests, the browser mode), its tools say so", async () => {
  const c = call("browse", { url: "https://example.org/" });
  expect(await run(c, { searxng: "", confirm: async () => false })).toBe("Failed: there's no browser here");
});

test("browser: through a chat, the screenshot follows the results as an image, and only the latest is kept", async () => {
  const fake = await fakeServer({
    words: ["A red kettle."],
    toolCalls: [{ name: "browser_screenshot", arguments: "{}" }],
  });
  try {
    const c = new Core(scratch("browser-shot"));
    const { b } = fakeBrowser({});
    c.shell = { browser: { of: () => b } };
    await c.init();
    await c.saveServer({ baseUrl: fake.url });
    const until = async (done: () => boolean) => {
      for (let i = 0; i < 500 && !done(); i++) await new Promise((r) => setTimeout(r, 10));
    };
    await until(() => c.models.length > 0);
    const { id } = c.send(null, "What's on the page?");
    await until(() => !c.chat(id).running);
    const shots = () => c.chat(id).messages.filter((m) => m.auto && m.images.length);
    expect(shots().map((m) => [m.role, m.content, m.images])).toEqual([
      ["User", "[The screenshot you asked for.]", ["data:image/jpeg;base64,AAAA"]],
    ]);
    // the model got it as an image part, after the tool's result
    const second = fake.requests.filter((r) => r.path.endsWith("/chat/completions"))[1].body.messages as {
      role: string;
      content: unknown;
    }[];
    expect(second.map((m) => m.role)).toEqual(["system", "user", "assistant", "tool", "user"]);
    expect(JSON.stringify(second[4].content)).toContain("data:image/jpeg;base64,AAAA");
    // a second request with a screenshot: the first one's image goes
    const again = c.send(id, "And now?");
    await until(() => !c.chat(again.id).running);
    expect(shots()).toHaveLength(1);
  } finally {
    fake.close();
  }
});

test("browser: read_page hands a page built by scripts to the browser", async () => {
  const spa = { url: "https://spa.example/", title: "App", text: "Prices: 12 €", check: false };
  const { b, did } = fakeBrowser({ "https://spa.example/": spa });
  const real = globalThis.fetch;
  globalThis.fetch = (async () =>
    new Response('<html><body><div id="root"></div><script src="/app.js"></script></body></html>', {
      headers: { "content-type": "text/html" },
    })) as typeof fetch;
  try {
    const c = call("read_page", { url: "https://spa.example/" });
    expect(await run(c, env(b))).toContain("Prices: 12 €");
    expect(did).toEqual(["open https://spa.example/"]);
    expect([c.browser, c.page]).toEqual([true, "https://spa.example/"]);
    // with no browser, it says the page can't be read here
    const none = await run(call("read_page", { url: "https://spa2.example/" }), {
      searxng: "",
      confirm: async () => false,
    });
    expect(none).toMatch(/built by scripts/);
  } finally {
    globalThis.fetch = real;
  }
});

test("browser: the panel comes up beside its chat while the model browses, a scheduled task's too", async () => {
  const { b, did, followed } = fakeBrowser({});
  await run(call("browse", { url: "https://a.example/" }), env(b));
  expect(followed.times).toBe(1);
  // it's that chat's own panel: only whoever opens the task's chat sees it, nothing comes up by itself
  await run(call("browse", { url: "https://a.example/" }), env(b, { unattended: true }));
  expect(followed.times).toBe(2);
  expect(did.filter((d) => d.startsWith("show"))).toEqual([]);
});

test("browser: the model opens a new tab, lists them, switches and closes", async () => {
  const { b, did } = fakeBrowser({
    "tab 3": { url: "https://b.example/", title: "B", text: "Second", check: false, tab: 3 },
  });
  await run(call("browse", { url: "https://a.example/", new_tab: true }), env(b));
  expect(await run(call("browser_tabs", { action: "list" }), env(b))).toBe(
    "1 (active): A · https://a.example/\n3: B · https://b.example/",
  );
  const page = await run(call("browser_tabs", { action: "switch", tab: 3 }), env(b));
  expect(page).toContain("Tab: 3 (browser_tabs lists the others)");
  expect(page).toContain("Second");
  expect(await run(call("browser_tabs", { action: "close", tab: 1 }), env(b))).toMatch(/^Closed\./);
  expect(await run(call("browser_tabs", { action: "close", tab: 2 }), env(b))).toMatch(
    /^Failed: there is no tab 2\. The tabs:\n1 \(active\)/,
  );
  expect(did).toEqual(["open https://a.example/ in a new tab", "select 3", "close 1"]);
});

test("browser: a page read stands in for itself for a few minutes, longer to read on, in its own chat only", () => {
  const one = fakeBrowser({}).b;
  const other = fakeBrowser({}).b;
  const news = { url: "https://news.example/", title: "News", text: "Today", check: false };
  remember(one, news, 1000);
  expect(remembered(one, news.url, 0, 2000)).toBe(news);
  expect(remembered(one, news.url, 0, 1000 + FRESH)).toBeUndefined();
  expect(remembered(one, news.url, 12_000, 1000 + 10 * FRESH)).toBe(news);
  expect(remembered(other, news.url, 0, 2000)).toBeUndefined();
});

test("browser: the panel's address bar opens addresses and searches the rest", () => {
  expect(address("https://a.example/x")).toBe("https://a.example/x");
  expect(address(" reddit.com/r/LocalLLaMA ")).toBe("https://reddit.com/r/LocalLLaMA");
  expect(address("example.org:8080/a")).toBe("https://example.org:8080/a");
  expect(address("llama.cpp server")).toBe("https://duckduckgo.com/?q=llama.cpp%20server");
  expect(address("llama.cpp")).toBe("https://llama.cpp");
  expect(address("   ")).toBeNull();
});

test("browser: numbers count on from page to page, and a link's number keeps where it goes", () => {
  const n = new Numbers();
  const el = (k: number, h = "") => ({ n: k, k: h ? "link" : "button", l: "", h });
  n.take({ last: 12, els: [el(1, "https://r.example/feed"), el(9, "https://r.example/post/2"), el(10)] });
  expect(n.next).toBe(12);
  // the next page counts on from 12; a page read again keeps its numbers (the last given stays as it was)
  n.take({ last: 30, els: [el(13, "https://r.example/post/1/comments")] });
  n.take({ last: 12, els: [] });
  expect(n.next).toBe(30);
  expect(n.link(9)).toBe("https://r.example/post/2");
  expect(n.link(10)).toBeUndefined();
  expect(n.link(99)).toBeUndefined();
});

test("browser: Stop ends the answer at once, with a page that never comes", async () => {
  const fake = await fakeServer({
    toolCalls: [{ name: "browse", arguments: '{"url":"https://slow.example/"}' }],
  });
  const core = new Core(scratch("browser-stuck"));
  await core.init();
  await core.saveServer({ baseUrl: fake.url });
  const { b } = fakeBrowser({});
  let opened = false;
  core.shell.browser = { of: () => ({ ...b, open: () => ((opened = true), new Promise(() => {})) }) };
  const { id } = core.send(null, "Open it");
  const until = async (check: () => boolean) => {
    for (let i = 0; i < 300 && !check(); i++) await new Promise((r) => setTimeout(r, 10));
    expect(check()).toBe(true);
  };
  await until(() => opened);
  core.stop(id);
  await until(() => !core.chat(id).running);
  const call = core.chat(id).messages.find((m) => m.toolCalls.length)!.toolCalls[0]!;
  expect([call.state, call.result]).toEqual(["Failed", "Stopped by the user."]);
  fake.close();
});
