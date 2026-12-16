// The model's storage, as on Android (Files.kt): files that last between chats and scheduled runs (notes, data,
// web pages), in <data>/files. The model reads and writes them with read_file, write_file, edit_file and
// delete_file (src/tools.ts); the window lists them (Files); pages it writes open in their own window
// (shell/electron/pages.ts) and keep data here through `window.llamachat`. Paths are the same as on Android
// ("notes/list.md", "tasbih/index.html", "skills/<name>/SKILL.md"), so a skill or a page moves between the two.

import {
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  renameSync,
  rmSync,
  rmdirSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { dirname, join, relative, sep } from "node:path";
import { size } from "./format.ts";

export { size };

/** A file the model keeps, by its path in the storage. */
export interface StoredFile {
  path: string;
  size: number;
  updated: number;
}

/** What one write may hold: a page, a year of daily lines, a data file. */
export const MAX = 1_000_000;
/** read_file's part. */
const PART = 12_000;

export class Files {
  readonly root: string;
  #listeners = new Set<() => void>();

  constructor(root: string) {
    this.root = root;
    mkdirSync(root, { recursive: true });
  }

  /** Called after each change (the window's list). */
  onChange(listener: () => void): () => void {
    this.#listeners.add(listener);
    return () => this.#listeners.delete(listener);
  }

  #changed() {
    for (const l of this.#listeners) l();
  }

  /** A path made safe: inside the storage, no "..", no leading slash, no characters that break an address. */
  clean(path: string): string {
    const p = path
      .trim()
      .replace(/\\/g, "/")
      .replace(/^\/+/, "")
      .replace(/^files\//, "")
      .replace(/[#?]/g, "-")
      .split("/")
      .map((s) => s.trim())
      .filter((s) => s && s !== ".");
    if (!p.length) throw new Error("the file needs a path, like notes/list.md");
    if (p.includes("..")) throw new Error("“..” isn't allowed in a path");
    return p.join("/").slice(0, 200);
  }

  /** Where a file or folder is on disk. */
  local(path: string): string {
    return join(this.root, ...this.clean(path).split("/"));
  }

  #isDir(path: string): boolean {
    try {
      return statSync(this.local(path)).isDirectory();
    } catch {
      return false;
    }
  }

  text(path: string): string | null {
    try {
      const f = this.local(path);
      return statSync(f).isFile() ? readFileSync(f, "utf8") : null;
    } catch {
      return null;
    }
  }

  /** Writes [text] as the file at [path], replacing it. */
  write(path: string, text: string): StoredFile {
    const clean = this.clean(path);
    const f = this.local(clean);
    if (this.#isDir(clean)) throw new Error(`“${clean}” is a folder`);
    mkdirSync(dirname(f), { recursive: true });
    writeFileSync(`${f}.tmp`, text.slice(0, MAX));
    renameSync(`${f}.tmp`, f);
    this.#changed();
    const s = statSync(f);
    return { path: clean, size: s.size, updated: s.mtimeMs };
  }

  /** Replaces the one place [find] is in the file. */
  edit(path: string, find: string, replace: string): StoredFile {
    const text = this.text(path);
    if (text === null) throw new Error(`there is no file “${this.clean(path)}”${this.#others()}`);
    if (!find) throw new Error("find is empty");
    const at = text.indexOf(find);
    if (at < 0)
      throw new Error("the file doesn't contain that text exactly: read it and copy the text to change");
    if (text.indexOf(find, at + 1) >= 0)
      throw new Error("that text is in the file more than once: give more of it around the part to change");
    return this.write(path, text.slice(0, at) + replace + text.slice(at + find.length));
  }

  /** Deletes a file, or a folder with all it holds; folders left empty go too. */
  delete(path: string): boolean {
    const f = this.local(path);
    if (!existsSync(f)) return false;
    rmSync(f, { recursive: true, force: true });
    for (let dir = dirname(f); dir !== this.root && dir.startsWith(this.root); dir = dirname(dir)) {
      try {
        rmdirSync(dir); // only when empty
      } catch {
        break;
      }
    }
    this.#changed();
    return true;
  }

  /** Every file, newest first. */
  all(): StoredFile[] {
    const out: StoredFile[] = [];
    const walk = (dir: string) => {
      let names: string[];
      try {
        names = readdirSync(dir);
      } catch {
        return;
      }
      for (const name of names) {
        const f = join(dir, name);
        const s = statSync(f, { throwIfNoEntry: false });
        if (!s) continue;
        if (s.isDirectory()) walk(f);
        else if (s.isFile() && !name.endsWith(".tmp"))
          out.push({ path: relative(this.root, f).split(sep).join("/"), size: s.size, updated: s.mtimeMs });
      }
    };
    walk(this.root);
    return out.sort((a, b) => b.updated - a.updated);
  }

  #others(): string {
    const all = this.all();
    return all.length
      ? `. The files are: ${all
          .slice(0, 30)
          .map((f) => f.path)
          .join(", ")}`
      : ". There are no files yet.";
  }

  /** Not text: a NUL byte in its start. */
  #binary(f: string): boolean {
    try {
      return readFileSync(f).subarray(0, 8192).includes(0);
    } catch {
      return false;
    }
  }

  /** What read_file returns: the list of files, a part of one, or its lines that contain [find]. */
  read(asked: string, find: string, offset: number): string {
    // ".", "/" or "./": the whole storage
    const path = asked.replace(/[./\s]/g, "") ? asked : "";
    const trimmed = path.trim().replace(/\/+$/, "");
    if (!trimmed || this.#isDir(trimmed)) {
      const under = trimmed ? `${this.clean(trimmed)}/` : "";
      const files = this.all()
        .filter((f) => f.path.startsWith(under))
        .sort((a, b) => a.path.localeCompare(b.path));
      if (!files.length) return `There are no files${under ? ` in ${under}.` : " yet."}`;
      return files.map((f) => `- ${f.path} (${size(f.size)})`).join("\n");
    }
    const f = this.local(path);
    if (existsSync(f) && statSync(f).isFile() && this.#binary(f))
      return `“${this.clean(path)}” isn't text (${size(statSync(f).size)}): it can't be read here.`;
    const text = this.text(path);
    if (text === null) throw new Error(`there is no file “${this.clean(path)}”${this.#others()}`);
    if (find.trim()) {
      const q = find.trim().toLowerCase();
      const lines = text
        .split("\n")
        .map((line, i) => ({ line, i }))
        .filter((l) => l.line.toLowerCase().includes(q));
      return lines.length
        ? lines
            .slice(0, 200)
            .map((l) => `${l.i + 1}: ${l.line}`)
            .join("\n")
        : `No line of ${this.clean(path)} contains “${find}”.`;
    }
    const from = Math.min(Math.max(0, offset), text.length);
    const to = Math.min(from + PART, text.length);
    return (
      text.slice(from, to) +
      (to < text.length
        ? `\n[Characters ${from}-${to} of ${text.length}. To read on: read_file with offset ${to}, or find the lines you need.]`
        : "")
    );
  }
}
