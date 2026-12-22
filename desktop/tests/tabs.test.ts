import { scratch } from "./_env.ts";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { expect, test } from "vite-plus/test";
import { DRAFT, IDLE, MOST, sleepers, Tabs } from "../src/tabs.ts";

test("tabs: each chat has its own, numbered from 1; the active one's place goes to its neighbour", () => {
  const t = new Tabs();
  t.add("a", "https://1.example/");
  t.add("a", "https://2.example/");
  t.add("b", "https://b.example/");
  t.select("a", 1);
  // a new one goes beside the active one
  t.add("a", "https://3.example/");
  expect(t.of("a").tabs.map((x) => x.id)).toEqual([1, 3, 2]);
  expect(t.active("a")?.id).toBe(3);
  expect(t.active("b")?.url).toBe("https://b.example/");
  t.close("a", 3);
  expect(t.active("a")?.id).toBe(2);
  t.close("a", 2);
  expect(t.active("a")?.id).toBe(1);
  // closing one that isn't active leaves it
  t.add("a", "https://4.example/", false);
  expect(t.active("a")?.id).toBe(1);
  t.close("a", 4);
  expect(t.active("a")?.id).toBe(1);
  t.of("a").open = true;
  t.close("a", 1);
  expect([t.active("a"), t.of("a").open]).toEqual([undefined, false]);
  expect(t.close("a", 9)).toBeUndefined();
});

test("tabs: no more than so many in a chat", () => {
  const t = new Tabs();
  for (let i = 0; i < MOST; i++) expect(t.add("a")).not.toBeNull();
  expect(t.add("a")).toBeNull();
  expect(t.add("b")).not.toBeNull();
});

test("tabs: the new chat's become the chat's once it exists, and the next new chat has none", () => {
  const t = new Tabs();
  const tab = t.add(DRAFT, "https://a.example/")!;
  t.of(DRAFT).open = true;
  t.of(DRAFT).numbers.next = 40;
  t.adopt("chat");
  expect(t.chatOf(tab)).toBe("chat");
  expect([t.of("chat").open, t.of("chat").numbers.next]).toEqual([true, 40]);
  expect(t.of(DRAFT).tabs).toEqual([]);
  // nothing open in the next: the chat before keeps its own
  t.adopt("other");
  expect(t.of("chat").tabs).toEqual([tab]);
});

test("tabs: kept in a file of their own, back closed after a restart, numbers counting on", () => {
  const file = join(scratch("tabs"), "tabs.json");
  const t = new Tabs(file);
  t.add("a", "https://1.example/");
  const two = t.add("a", "https://2.example/")!;
  t.went(two, "https://2.example/page", "Two");
  t.add("a"); // empty: not kept
  t.select("a", 2);
  t.of("a").open = true;
  t.of("a").numbers.next = 57;
  t.add("gone", "https://g.example/");
  expect(t.forget("gone").map((x) => x.url)).toEqual(["https://g.example/"]);
  t.flush();
  const back = new Tabs(file);
  expect(back.chats()).toEqual(["a"]);
  const a = back.of("a");
  expect(a.tabs.map((x) => [x.id, x.url, x.title])).toEqual([
    [1, "https://1.example/", ""],
    [2, "https://2.example/page", "Two"],
  ]);
  expect([a.active, a.next, a.open, a.numbers.next]).toEqual([2, 4, false, 57]);
  // only web addresses come back, whatever the file says
  writeFileSync(file, JSON.stringify({ a: { tabs: [{ id: 1, url: "file:///etc/passwd" }] }, b: 3 }));
  expect(new Tabs(file).chats()).toEqual([]);
  writeFileSync(file, "{ half");
  expect(new Tabs(file).chats()).toEqual([]);
  expect(readFileSync(file, "utf8")).toBe("{ half");
});

test("tabs: the ones idle for long sleep, then the least used past a few; never a busy one", () => {
  const now = 100 * 60_000;
  const page = (id: string, ago: number, busy = false) => ({ id, used: now - ago, busy });
  const ids = (pages: ReturnType<typeof page>[], most?: number) =>
    sleepers(pages, now, most).map((p) => p.id);
  expect(ids([page("a", 0), page("b", IDLE), page("c", IDLE * 3, true)])).toEqual(["b"]);
  expect(ids([page("a", 3), page("b", 1), page("c", 2), page("d", 9, true)], 2)).toEqual(["a"]);
  expect(ids([page("a", 3), page("b", 1)], 2)).toEqual([]);
});
