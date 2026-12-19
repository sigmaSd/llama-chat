// What the user attached to a message, read by the window (app/ui/attach.ts): images, documents (PDFs: their
// text, or their first pages as images when they have none) and text files. Here it becomes the request the
// model reads, in the same shape as the Android app's shared files (QuickActivity.shareMessage): each file and
// document in a tag of its own, then the request; the chat shows only the request and the files' names.

import type { Message } from "./history.ts";

/** The longest document or file text kept, as on Android (MAX_DOC): about 17k tokens. */
export const MAX_DOC = 60_000;
/** At most this many images (and PDF pages) in one message. */
export const MAX_IMAGES = 8;

export interface Doc {
  name: string;
  /** Its text, "[page n]" before each page; empty when it has none (a scan). */
  text: string;
  /** Without text: its first pages, as data URLs. */
  pages: string[];
  pageCount: number;
}

export interface Attached {
  /** As data URLs (JPEG, at most 1280 px on the longest side). */
  images: string[];
  files: { name: string; text: string }[];
  docs: Doc[];
}

export const nothing = (): Attached => ({ images: [], files: [], docs: [] });

const str = (v: unknown, max = Infinity) => (typeof v === "string" ? v.slice(0, max) : "");
const list = (v: unknown): unknown[] => (Array.isArray(v) ? v : []);
const image = (v: unknown) => (typeof v === "string" && /^data:image\/[\w.+-]+;base64,/.test(v) ? v : "");

/** The attachments as the window sent them: anything malformed is left out, texts and images capped. */
export function readAttached(v: unknown): Attached {
  const o = (v && typeof v === "object" ? v : {}) as Record<string, unknown>;
  const name = (x: Record<string, unknown>) => str(x.name, 200).replace(/["\n]/g, "") || "file";
  return {
    images: list(o.images).map(image).filter(Boolean),
    files: list(o.files)
      .filter((x): x is Record<string, unknown> => !!x && typeof x === "object")
      .map((x) => ({ name: name(x), text: str(x.text, MAX_DOC) })),
    docs: list(o.docs)
      .filter((x): x is Record<string, unknown> => !!x && typeof x === "object")
      .map((x) => ({
        name: name(x),
        text: str(x.text, MAX_DOC),
        pages: list(x.pages).map(image).filter(Boolean),
        pageCount: typeof x.pageCount === "number" ? x.pageCount : 0,
      })),
  };
}

export const isEmpty = (a: Attached) => !a.images.length && !a.files.length && !a.docs.length;

/**
 * The user's message with its attachments: content for the model, shown for the chat (the request, then a
 * 📎 line per file), the images and the PDFs' page images (at most MAX_IMAGES in all).
 */
export function request(text: string, a: Attached): Pick<Message, "content" | "shown" | "images"> {
  const request = text.trim();
  if (!a.files.length && !a.docs.length)
    return { content: request, shown: null, images: a.images.slice(0, MAX_IMAGES) };
  let b = "";
  for (const f of a.files) b += `\n<file name="${f.name}">\n${f.text.trimEnd()}\n</file>\n`;
  for (const d of a.docs)
    b += `\n<document name="${d.name}" pages="${d.pageCount}">\n${d.text.trim() || `(its first ${d.pages.length} pages are attached as images)`}\n</document>\n`;
  const asked = request || "Summarize it.";
  const clips = [...a.files, ...a.docs].map((f) => `\n📎 ${f.name}`).join("");
  return {
    content: `${b}\n${asked}`.trim(),
    shown: asked + clips,
    images: [...a.images, ...a.docs.flatMap((d) => d.pages)].slice(0, MAX_IMAGES),
  };
}

/**
 * One of the user's requests taken back into the box (Edit): what they typed, and what went with it (its
 * pictures, and the files' text, each as the file it came from). A PDF read as pictures comes back as them.
 */
export function takeBack(m: Pick<Message, "content" | "shown" | "images">): {
  text: string;
  attached: Attached;
} {
  const files: Attached["files"] = [];
  for (const b of m.content.matchAll(/<(file|document) name="([^"]*)"[^>]*>\n([\s\S]*?)\n<\/\1>/g)) {
    if (b[1] === "document" && /^\(its first \d+ pages are attached as images\)$/.test(b[3]!)) continue;
    files.push({ name: b[2]!, text: b[3]! });
  }
  // the time stamp in front of what the model reads is the app's, not the user's
  let text = m.shown ?? m.content.replace(/^\[[^\]\n]*\]\n/, "");
  if (/<(file|document) name="/.test(m.content)) text = text.replace(/(\n📎 [^\n]*)+$/, "");
  return { text, attached: { images: [...m.images], files, docs: [] } };
}
