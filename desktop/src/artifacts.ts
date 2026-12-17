// Artifacts, as on Android (Artifacts.kt): small apps the model made and the user keeps — a copy of a page's
// folder as it was when saved, one per version (the last 10 kept), in <data>/artifacts/<id>/<version>/, with an
// index.json of Android's shape. The shell opens one in a window of its own at an origin of its own
// (shell/electron/pages.ts), so its localStorage is its own; its scripts keep data in the model's files too
// (`window.llamachat`, src/pages.ts).

import {
  cpSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  renameSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { join } from "node:path";
import { type Files, size } from "./files.ts";

export interface Artifact {
  id: string;
  name: string;
  /** An emoji. */
  icon: string;
  /** Its icon's background, as Android keeps it (an ARGB int). */
  color: number;
  /** The folder (or lone page) in the model's files it was saved from. */
  source: string;
  /** The page that opens first, inside the folder. */
  entry: string;
  /** The version in use, and the newest. */
  version: number;
  latest: number;
  updated: number;
}

const KEEP = 10;
const MAX_SIZE = 20_000_000;

/** A page's folder and its path inside it; a page outside any folder is saved alone. */
function sourceOf(page: string): [string, string] {
  const at = page.lastIndexOf("/");
  return at < 0 ? [page, page] : [page.slice(0, at), page.slice(at + 1)];
}

/** "#3b82f6" → Android's ARGB int; null when it isn't a colour. */
function parseColor(s: string): number | null {
  const m = /^#?([0-9a-f]{6})$/i.exec(s.trim());
  return m ? 0xff000000 | Number.parseInt(m[1], 16) | 0 : null;
}

/** A soft colour from the id, for an artifact saved without one. */
function palette(id: string): number {
  const colors = [0x3b82f6, 0x10b981, 0xf59e0b, 0xef4444, 0x8b5cf6, 0x06b6d4, 0xec4899, 0x84cc16];
  let h = 0;
  for (const c of id) h = (h * 31 + c.charCodeAt(0)) | 0;
  return 0xff000000 | colors[Math.abs(h) % colors.length] | 0;
}

export class Artifacts {
  readonly root: string;
  /** Newest first. */
  list: Artifact[] = [];
  #files: Files;
  #changed: () => void;

  constructor(root: string, files: Files, changed: () => void) {
    this.root = root;
    this.#files = files;
    this.#changed = changed;
    mkdirSync(root, { recursive: true });
    try {
      const a = JSON.parse(readFileSync(join(root, "index.json"), "utf8")) as Record<string, unknown>[];
      for (const j of a)
        if (typeof j.id === "string" && typeof j.source === "string" && typeof j.entry === "string")
          this.list.push({
            id: j.id,
            name: String(j.name ?? ""),
            icon: String(j.icon ?? ""),
            color: Number(j.color) | 0,
            source: j.source,
            entry: j.entry,
            version: Number(j.version) || 1,
            latest: Number(j.latest) || 1,
            updated: Number(j.updated) || 0,
          });
    } catch {
      /* none yet */
    }
  }

  get(id: string): Artifact | undefined {
    return this.list.find((a) => a.id === id);
  }

  /** The folder an artifact's version is served from. */
  dir(id: string, version: number): string {
    return join(this.root, id, String(version));
  }

  versions(a: Artifact): number[] {
    try {
      return readdirSync(join(this.root, a.id))
        .map(Number)
        .filter((n) => Number.isInteger(n) && n > 0)
        .sort((x, y) => y - x);
    } catch {
      return [];
    }
  }

  /**
   * Saves [page]'s folder as it is now: a new artifact, or the next version of the one saved from that folder.
   * Returns it, and whether it's new.
   */
  save(page: string, name: string, icon: string, color = ""): { artifact: Artifact; isNew: boolean } {
    const p = this.#files.clean(page);
    if (!/\.html?$/i.test(p)) throw new Error("give the HTML page that opens first, like tasbih/index.html");
    if (this.#files.text(p) === null) throw new Error(`there is no file “${p}”: write it first`);
    const [source, entry] = sourceOf(p);
    const from = this.#files.local(source);
    const old = this.list.find((a) => a.source === source);
    const id = old?.id ?? crypto.randomUUID().replace(/-/g, "").slice(0, 10);
    const version = (old?.latest ?? 0) + 1;
    const total = statSync(from).isDirectory()
      ? this.#files
          .all()
          .filter((f) => f.path.startsWith(`${source}/`))
          .reduce((n, f) => n + f.size, 0)
      : statSync(from).size;
    if (total > MAX_SIZE)
      throw new Error(`${source} holds ${size(total)}: keep the app in a folder of its own`);
    const to = this.dir(id, version);
    rmSync(to, { recursive: true, force: true });
    mkdirSync(to, { recursive: true });
    if (statSync(from).isDirectory())
      cpSync(from, to, { recursive: true, filter: (f) => !f.endsWith(".tmp") });
    else cpSync(from, join(to, entry));
    for (const v of this.versions({ id } as Artifact))
      if (v <= version - KEEP) rmSync(this.dir(id, v), { recursive: true, force: true });
    const artifact: Artifact = {
      id,
      name: (
        name.trim() ||
        old?.name ||
        source
          .split("/")
          .at(-1)!
          .replace(/\.[^.]*$/, "")
      ).slice(0, 40),
      icon: (icon.trim() || old?.icon || "").slice(0, 16),
      color: parseColor(color) ?? old?.color ?? palette(id),
      source,
      entry,
      version,
      latest: version,
      updated: Date.now(),
    };
    this.list = [artifact, ...this.list.filter((a) => a.id !== id)];
    this.#store();
    return { artifact, isNew: !old };
  }

  /**
   * Puts the version in use back in its folder in the model's files, to be changed there and saved again (the
   * next version): copied over the folder, not replacing it, so data the app wrote there since stays. Nothing
   * to do when the folder is there and the newest version is in use.
   */
  prepareChange(a: Artifact) {
    const to = this.#files.local(a.source);
    if (existsSync(to) && a.version === a.latest) return;
    const from = this.dir(a.id, a.version);
    if (a.source === a.entry) this.#files.write(a.source, readFileSync(join(from, a.entry), "utf8"));
    else cpSync(from, to, { recursive: true });
  }

  /** The one the model names: by id, by name, or the only one whose name has it in. */
  find(name: string): Artifact | undefined {
    const n = name.trim().toLowerCase();
    if (!n) return undefined;
    const near = this.list.filter(
      (a) => a.name.toLowerCase().includes(n) || n.includes(a.name.toLowerCase()),
    );
    return (
      this.list.find((a) => a.id === name.trim()) ??
      this.list.find((a) => a.name.toLowerCase() === n) ??
      (near.length === 1 ? near[0] : undefined)
    );
  }

  /** Goes back (or forward) to a version kept. */
  use(id: string, version: number) {
    const a = this.get(id);
    if (!a || !this.versions(a).includes(version)) return;
    a.version = version;
    this.#store();
  }

  delete(id: string) {
    rmSync(join(this.root, id), { recursive: true, force: true });
    this.list = this.list.filter((a) => a.id !== id);
    this.#store();
  }

  #store() {
    const tmp = join(this.root, "index.json.tmp");
    writeFileSync(tmp, JSON.stringify(this.list));
    renameSync(tmp, join(this.root, "index.json"));
    this.#changed();
  }
}
