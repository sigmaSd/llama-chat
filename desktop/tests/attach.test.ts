import "./_env.ts";
import { expect, test } from "vite-plus/test";
import { type Attached, readAttached, request, takeBack } from "../src/attach.ts";

const png = "data:image/png;base64,AAAA";

test("attachments: files and documents go before the request, the chat shows the request and their names", () => {
  const a = readAttached({
    images: [png],
    files: [{ name: "notes.md", text: "# Notes" }],
    docs: [
      { name: "scan.pdf", text: "", pages: [png, png], pageCount: 9 },
      { name: "paper.pdf", text: "[page 1]\nAbstract", pages: [], pageCount: 3 },
    ],
  });
  const m = request("  Compare them ", a);
  expect(m.content).toBe(
    `<file name="notes.md">\n# Notes\n</file>\n\n<document name="scan.pdf" pages="9">\n(its first 2 pages are attached as images)\n</document>\n\n<document name="paper.pdf" pages="3">\n[page 1]\nAbstract\n</document>\n\nCompare them`,
  );
  expect(m.shown).toBe("Compare them\n📎 notes.md\n📎 scan.pdf\n📎 paper.pdf");
  expect(m.images).toEqual([png, png, png]);
});

test("attachments: images alone keep the text as it is; nothing typed with a file asks for a summary", () => {
  expect(request("What's this?", readAttached({ images: [png] }))).toEqual({
    content: "What's this?",
    shown: null,
    images: [png],
  });
  expect(request("", readAttached({ files: [{ name: "a.txt", text: "hi" }] })).shown).toBe(
    "Summarize it.\n📎 a.txt",
  );
});

test("attachments: anything malformed from the window is left out, names can't break the tags", () => {
  const a = readAttached({
    images: ["https://example.org/x.png", png, 3],
    files: [null, { name: 'a"\nb', text: 5 }],
    docs: "no",
  });
  expect(a).toEqual({ images: [png], files: [{ name: "ab", text: "" }], docs: [] });
  expect(readAttached(undefined)).toEqual({ images: [], files: [], docs: [] });
});

test("attach: a request taken back for Edit gives what was typed, its pictures and its files", () => {
  const a: Attached = {
    images: ["data:image/jpeg;base64,AAAA"],
    files: [{ name: "notes.txt", text: "line one\nline two" }],
    docs: [],
  };
  const sent = request("What do they say?", a);
  const back = takeBack({ ...sent, content: `[Fri 19 Dec 2026, 19:40]\n${sent.content}` });
  expect(back.text).toBe("What do they say?");
  expect(back.attached).toEqual(a);
  // a plain one: what was shown, without the app's time stamp
  expect(takeBack({ content: "[Fri 19 Dec 2026, 19:40]\nhello", shown: null, images: [] }).text).toBe(
    "hello",
  );
  expect(takeBack({ content: "[x]\n# Skill…", shown: "/plan a trip", images: [] }).text).toBe("/plan a trip");
});
