// A copy of the packed `llama-chat` command (dist/app/cli.mjs) in the app's data folder, outside the package: the
// user's own Node runs it from there, so `llama-chat ask` in a terminal doesn't start Electron, nor mount the
// AppImage, for each question (tools/install.ts writes the small script that does). Written at the app's start,
// so it follows the app's updates.

import { existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";

/** Copies cli.mjs and the packed files it imports from [from] (dist/app) into [to]. */
export function copyCommand(from: string, to: string) {
  const files = new Map<string, string>();
  const add = (name: string) => {
    if (files.has(name)) return;
    const text = readFileSync(join(from, name), "utf8");
    files.set(name, text);
    for (const [, next] of text.matchAll(/(?:from\s*|import\s*\(?\s*)["']\.\/([\w.-]+\.mjs)["']/g))
      add(next!);
  };
  add("cli.mjs");
  mkdirSync(to, { recursive: true });
  // the entry last: it never imports a file not there yet
  for (const [name, text] of [...files].reverse()) {
    const file = join(to, name);
    if (existsSync(file) && readFileSync(file, "utf8") === text) continue;
    writeFileSync(`${file}.tmp`, text);
    renameSync(`${file}.tmp`, file);
  }
  for (const old of readdirSync(to))
    if (old.endsWith(".mjs") && !files.has(old)) rmSync(join(to, old), { force: true });
}
