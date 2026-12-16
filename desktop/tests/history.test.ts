import { scratch } from "./_env.ts";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { expect, test } from "vite-plus/test";
import { type Chat, History, message } from "../src/history.ts";

const chat = (id: string, text = id): Chat => ({
  id,
  task: "Chat",
  name: null,
  mailed: false,
  messages: [message("User", text)],
});

const order = (h: History) => h.chats.map((c) => `${c.pinned ? "*" : ""}${c.id}`);

test("history: a new chat goes on top of the unpinned ones; writing in one doesn't move it", () => {
  const h = new History(scratch("history-order"));
  for (const id of ["a", "b", "c"]) h.save(chat(id));
  expect(order(h)).toEqual(["c", "b", "a"]);
  h.move("a", true, null);
  h.save(chat("d"));
  expect(order(h)).toEqual(["*a", "d", "c", "b"]);
  h.save({ ...chat("b"), messages: [message("User", "b"), message("Assistant", "ok")] });
  expect(order(h)).toEqual(["*a", "d", "c", "b"]);
});

test("history: moving reorders within a group, pins and unpins, and the order outlives a restart", () => {
  const dir = scratch("history-move");
  const h = new History(dir);
  for (const id of ["a", "b", "c", "d"]) h.save(chat(id));
  // d c b a
  h.move("a", false, "c"); // dragged above c
  expect(order(h)).toEqual(["d", "a", "c", "b"]);
  h.move("b", true, null); // Pin: the end of Pinned
  h.move("c", true, "b"); // dragged above b in Pinned
  expect(order(h)).toEqual(["*c", "*b", "d", "a"]);
  h.move("c", false, "d"); // Unpin: the top of the rest
  expect(order(h)).toEqual(["*b", "c", "d", "a"]);
  h.move("d", false, null); // the end of the list
  expect(order(h)).toEqual(["*b", "c", "a", "d"]);
  // a "before" in the other group: the end of the group asked for
  h.move("a", true, "d");
  expect(order(h)).toEqual(["*b", "*a", "c", "d"]);
  expect(order(new History(dir))).toEqual(["*b", "*a", "c", "d"]);
});

test("history: an index written by Android (no pins) is read as it is; a pinned chat stays first", () => {
  const dir = scratch("history-android");
  writeFileSync(
    join(dir, "index.json"),
    JSON.stringify([
      { id: "x", title: "X", updated: 2 },
      { id: "y", title: "Y", updated: 1, pinned: true },
    ]),
  );
  const h = new History(dir);
  expect(order(h)).toEqual(["*y", "x"]);
  expect(h.chats[1]).toEqual({ id: "x", title: "X", updated: 2, pinned: false });
});

test("history: a chat the user named keeps the flag on disk", () => {
  const dir = scratch("history-named");
  const h = new History(dir);
  h.save({ ...chat("n"), name: "Mine", named: true });
  expect(JSON.parse(readFileSync(join(dir, "n.json"), "utf8"))).toMatchObject({ name: "Mine", named: true });
  expect(h.load("n")?.named).toBe(true);
  expect(h.chats[0].title).toBe("Mine");
});

test("history: search finds titles and words in the chats, with the line they're in", () => {
  const h = new History(scratch("history-search"));
  h.save({ ...chat("a", "When is fajr in Tunis?"), name: "Prayer times" });
  h.save({
    ...chat("b", "Fix my tap"),
    messages: [
      message("User", "Fix my tap"),
      message(
        "Assistant",
        "Turn off the water, then unscrew the handle and replace the **washer** inside it.",
      ),
    ],
  });
  expect(h.search("prayer").map((c) => [c.id, c.found])).toEqual([["a", ""]]);
  expect(h.search("WASHER").map((c) => [c.id, c.found])).toEqual([
    // from a few words before it
    ["b", "…replace the washer inside it."],
  ]);
  expect(h.search("   ")).toEqual([]);
});
