// Skills, as on Android (Skills.kt), in the format of Claude's Agent Skills: a folder in the model's storage
// (src/files.ts) holding SKILL.md, which starts with a front matter of `name` and `description`, then the
// instructions. The system prompt lists only each skill's name and description; the model reads the rest when a
// request fits. The user runs one by typing /name; `disable-model-invocation: true` keeps it to that. A skill
// shared as a .zip (Android's Export) installs with install_skill or from the Files sheet.

import { mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { dirname, join, relative, sep } from "node:path";
import { inflateRawSync } from "node:zlib";
import type { Files } from "./files.ts";

export const DIR = "skills";
const MANUAL = "disable-model-invocation";

export interface Skill {
  name: string;
  description: string;
  /** Runs only when the user runs it (/name): the model isn't told of it. */
  manual: boolean;
  path: string;
}

/** For the system prompt: how skills work, the same text each time (Android's, for a computer). */
export const HOW = `Skills are instructions the user keeps for a kind of request (setting up their prayer-time
reminders, say). When a request fits one of the skills listed below, read its SKILL.md first and follow it.
When the user asks to make something a skill, write skills/<name>/SKILL.md: a front matter with name (lowercase
words joined by hyphens) and description (what it does and when to use it, in one line), then the steps, with
every choice the user made (places, times), so it can be done again on another computer or their phone without
asking them. If they want it run only when they ask for it by name, also put disable-model-invocation: true in
the front matter.`;

/** Where a SKILL.md's front matter ends (the line of its closing ---), or null when it has none. */
function end(lines: string[]): number | null {
  if (lines[0]?.replace(/^﻿/, "").trim() !== "---") return null;
  const at = lines.slice(1).findIndex((l) => l.trim() === "---");
  return at < 0 ? null : at + 1;
}

/** The front matter's fields that have a value. */
export function fields(text: string): Record<string, string> {
  const lines = text.split("\n");
  const e = end(lines);
  if (e === null) return {};
  const out: Record<string, string> = {};
  for (const l of lines.slice(1, e)) {
    const at = l.indexOf(":");
    if (at <= 0) continue;
    const value = l
      .slice(at + 1)
      .trim()
      .replace(/^["']|["']$/g, "");
    if (value) out[l.slice(0, at).trim()] = value;
  }
  return out;
}

/** The skills there are, by name. */
export function list(files: Files): Skill[] {
  let names: string[];
  try {
    names = readdirSync(files.local(DIR));
  } catch {
    return [];
  }
  const out: Skill[] = [];
  for (const name of names) {
    const text = files.text(`${DIR}/${name}/SKILL.md`);
    if (text === null) continue;
    const f = fields(text);
    out.push({
      name,
      description: f.description ?? f.name ?? "",
      manual: f[MANUAL] === "true",
      path: `${DIR}/${name}/SKILL.md`,
    });
  }
  return out.sort((a, b) => a.name.localeCompare(b.name));
}

/** The list for the system prompt, or null when there are none. It changes only when a skill does. */
export function prompt(files: Files): string | null {
  const shown = list(files).filter((s) => !s.manual);
  if (!shown.length) return null;
  return `The user's skills:\n${shown.map((s) => `- ${s.name}: ${s.description.replace(/\n/g, " ").slice(0, 300)} (${s.path})`).join("\n")}`;
}

/**
 * What a message that runs a skill sends: "/name" and what the user added, with the whole SKILL.md for the
 * model to follow. Null when the message isn't one (no skill of that name).
 */
export function message(files: Files, typed: string): string | null {
  const m = /^\/([\w\p{L}-]+)(?:\s+([\s\S]*))?$/u.exec(typed.trim());
  if (!m) return null;
  const s = list(files).find((x) => x.name === m[1]);
  const text = s && files.text(s.path);
  if (!s || text == null) return null;
  const added = (m[2] ?? "").trim();
  return `[The user runs their skill “${s.name}” (${s.path}). Follow it now.]\n${text}${added ? `\n\n[What they added:] ${added}` : ""}`;
}

/** Lets the model start a skill by itself, or not: changes its front matter. */
export function setManual(files: Files, s: Skill, manual: boolean) {
  const lines = (files.text(s.path) ?? "").split("\n");
  const e = end(lines);
  if (e === null) return;
  const kept = lines.slice(1, e).filter((l) => l.split(":")[0].trim() !== MANUAL);
  files.write(
    s.path,
    [lines[0], ...kept, ...(manual ? [`${MANUAL}: true`] : []), ...lines.slice(e)].join("\n"),
  );
}

/** A name made fit for a folder: lowercase words joined by hyphens. */
function slug(s: string): string {
  return s
    .toLowerCase()
    .replace(/[^a-z0-9\p{L}]+/gu, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 60);
}

export function isZip(b: Uint8Array): boolean {
  return b.length >= 4 && b[0] === 0x50 && b[1] === 0x4b && b[2] === 3 && b[3] === 4;
}

/** A zip's files by path (folders and macOS's extra files left out), up to 20 MB and 200 files unpacked. */
export function unzip(zip: Uint8Array): Map<string, Uint8Array> {
  const buf = Buffer.from(zip.buffer, zip.byteOffset, zip.byteLength);
  // the central directory's end: its signature, searched from the end (a comment may follow it)
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 65_557); i--)
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocd = i;
      break;
    }
  if (eocd < 0) throw new Error("it isn't a zip that can be read");
  const count = buf.readUInt16LE(eocd + 10);
  let at = buf.readUInt32LE(eocd + 16);
  const out = new Map<string, Uint8Array>();
  let total = 0;
  for (let n = 0; n < count; n++) {
    if (buf.readUInt32LE(at) !== 0x02014b50) throw new Error("the zip's list of files is damaged");
    const method = buf.readUInt16LE(at + 10);
    const packed = buf.readUInt32LE(at + 20);
    const nameLength = buf.readUInt16LE(at + 28);
    const extra = buf.readUInt16LE(at + 30);
    const comment = buf.readUInt16LE(at + 32);
    const local = buf.readUInt32LE(at + 42);
    const name = buf
      .subarray(at + 46, at + 46 + nameLength)
      .toString("utf8")
      .replace(/\\/g, "/")
      .replace(/^\/+/, "");
    at += 46 + nameLength + extra + comment;
    if (name.endsWith("/") || name.startsWith("__MACOSX/")) continue;
    const start = local + 30 + buf.readUInt16LE(local + 26) + buf.readUInt16LE(local + 28);
    const data = buf.subarray(start, start + packed);
    const bytes = method === 0 ? data : method === 8 ? inflateRawSync(data) : null;
    if (!bytes) throw new Error(`“${name}” is packed in a way that can't be read here`);
    total += bytes.length;
    if (total > 20_000_000 || out.size >= 200)
      throw new Error("the zip is too big (over 20 MB or 200 files unpacked)");
    out.set(name, new Uint8Array(bytes));
  }
  return out;
}

/**
 * Adds a skill from the model's storage or a file the user picked: a .zip (a folder with SKILL.md, as Android's
 * Export makes, or SKILL.md at its top), a SKILL.md, or a folder that holds one. One of the same name is replaced.
 */
export function install(files: Files, source: { path: string } | { bytes: Uint8Array }): Skill {
  let entries: Map<string, Uint8Array>;
  let fallback = "";
  if ("path" in source) {
    const f = files.local(source.path);
    const s = statSync(f, { throwIfNoEntry: false });
    if (!s) throw new Error(`there is no file or folder “${files.clean(source.path)}”`);
    if (s.isDirectory()) {
      entries = new Map();
      const walk = (dir: string) => {
        for (const name of readdirSync(dir)) {
          const p = join(dir, name);
          if (statSync(p).isDirectory()) walk(p);
          else entries.set(relative(f, p).split(sep).join("/"), readFileSync(p));
          if (entries.size > 200) throw new Error("the folder is too big for a skill");
        }
      };
      walk(f);
      fallback = files.clean(source.path).split("/").at(-1) ?? "";
    } else entries = add(readFileSync(f));
  } else entries = add(source.bytes);
  // SKILL.md at the top, or in one folder
  const md = [...entries.keys()]
    .filter((p) => p === "SKILL.md" || p.endsWith("/SKILL.md"))
    .sort((a, b) => a.split("/").length - b.split("/").length)[0];
  if (!md) throw new Error("there is no SKILL.md in it");
  const base = md.slice(0, -"SKILL.md".length);
  const f = fields(Buffer.from(entries.get(md)!).toString("utf8"));
  if (!f.description) throw new Error("its SKILL.md has no description in its front matter");
  const folder = slug(f.name ?? (base.replace(/\/$/, "").split("/").at(-1) || fallback));
  if (!folder) throw new Error("its SKILL.md has no name");
  files.delete(`${DIR}/${folder}`);
  for (const [p, b] of entries) {
    if (!p.startsWith(base)) continue;
    const out = files.local(`${DIR}/${folder}/${files.clean(p.slice(base.length))}`);
    mkdirSync(dirname(out), { recursive: true });
    writeFileSync(out, b);
  }
  files.write(`${DIR}/${folder}/SKILL.md`, Buffer.from(entries.get(md)!).toString("utf8")); // tells the listeners
  return (
    list(files).find((s) => s.name === folder) ?? {
      name: folder,
      description: f.description,
      manual: false,
      path: `${DIR}/${folder}/SKILL.md`,
    }
  );
}

function add(bytes: Uint8Array): Map<string, Uint8Array> {
  if (bytes.length > 5_000_000) throw new Error("the file is too big for a skill");
  return isZip(bytes) ? unzip(bytes) : new Map([["SKILL.md", bytes]]);
}
