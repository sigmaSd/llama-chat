// The Library: a sheet over the window, as Settings is, with what the model keeps for the user — its files
// (notes, data, pages: src/files.ts), the user's skills (src/skills.ts), scheduled tasks and saved pages (added by
// their own modules through `tab`). Android has these as screens of its menu (Files, Skills…); here they're tabs
// of one sheet. main.ts opens it from the top bar and passes what it needs.

import { size } from "../../src/format.ts";

export interface LibraryEnv {
  post: <T = unknown>(name: string, body?: Record<string, unknown>) => Promise<T>;
  fail: (e: unknown) => void;
  icon: (name: "close" | "trash" | "copy" | "plus") => string;
  /** Puts "/name " in the composer, for the user to add to and send. */
  runSkill: (name: string) => void;
  /** Opens a page the model wrote (its own window). */
  openPage?: (path: string) => void;
}

interface StoredFile {
  path: string;
  size: number;
  updated: number;
}
interface Skill {
  name: string;
  description: string;
  manual: boolean;
  path: string;
}

export type Tab = "files" | "skills";

const when = (t: number) =>
  new Date(t).toLocaleString(undefined, {
    day: "numeric",
    month: "short",
    hour: "2-digit",
    minute: "2-digit",
  });

function el<K extends keyof HTMLElementTagNameMap>(tag: K, cls = "", text = ""): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text) e.textContent = text;
  return e;
}

export class Library {
  #sheet: HTMLElement;
  #env: LibraryEnv;
  #tab: Tab = "files";
  #files: StoredFile[] = [];
  #skills: Skill[] = [];
  /** The file shown under the list, or null. */
  #shown: string | null = null;

  constructor(sheet: HTMLElement, env: LibraryEnv) {
    this.#sheet = sheet;
    this.#env = env;
  }

  get isOpen() {
    return !this.#sheet.hidden;
  }

  async open(tab: Tab = this.#tab) {
    this.#tab = tab;
    this.#sheet.hidden = false;
    await this.refresh();
  }

  close() {
    this.#sheet.hidden = true;
    this.#shown = null;
    document.getElementById("input")?.focus();
  }

  /** Lists again (the core said the files changed). */
  async refresh() {
    if (this.#sheet.hidden) return;
    try {
      const s = await this.#env.post<{ files: StoredFile[]; skills: Skill[] }>("files");
      this.#files = s.files;
      this.#skills = s.skills;
    } catch (e) {
      this.#env.fail(e);
    }
    this.#render();
  }

  #render() {
    const head = el("header");
    const h1 = el("h1", "", "Library");
    const tabs = el("div", "tabs");
    tabs.setAttribute("role", "tablist");
    for (const [key, name] of [
      ["files", "Files"],
      ["skills", "Skills"],
    ] as const) {
      const b = el("button", key === this.#tab ? "tab on" : "tab", name);
      b.setAttribute("role", "tab");
      b.setAttribute("aria-selected", String(key === this.#tab));
      b.onclick = () => {
        this.#tab = key;
        this.#shown = null;
        this.#render();
      };
      tabs.append(b);
    }
    const close = el("button", "icon-button");
    close.innerHTML = this.#env.icon("close");
    close.title = "Close (Esc)";
    close.setAttribute("aria-label", "Close the library");
    close.onclick = () => this.close();
    head.append(h1, tabs, el("span", "spacer"), close);
    const body = this.#tab === "files" ? this.#filesTab() : this.#skillsTab();
    this.#sheet.replaceChildren(head, ...body);
  }

  #filesTab(): HTMLElement[] {
    const hint = el(
      "p",
      "hint",
      "What the model keeps between chats: notes, data and pages. Ask it to note something, or to make a page.",
    );
    if (!this.#files.length) return [hint, el("p", "empty", "No files yet.")];
    const list = el("div", "lib-list");
    for (const f of this.#files) {
      const row = el("div", `lib-row${f.path === this.#shown ? " open" : ""}`);
      row.tabIndex = 0;
      row.setAttribute("role", "button");
      const text = el("div", "lib-text");
      text.append(el("strong", "", f.path), el("span", "hint", `${size(f.size)} · ${when(f.updated)}`));
      row.append(text);
      if (/\.html?$/i.test(f.path) && this.#env.openPage) {
        const open = el("button", "ghost", "Open");
        open.onclick = (e) => {
          e.stopPropagation();
          this.#env.openPage!(f.path);
        };
        row.append(open);
      }
      row.append(this.#deleteButton(f.path, `Delete ${f.path}?`));
      const show = () => {
        this.#shown = this.#shown === f.path ? null : f.path;
        this.#render();
      };
      row.onclick = show;
      row.onkeydown = (e) => {
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          show();
        }
      };
      list.append(row);
      if (f.path === this.#shown) list.append(this.#viewer(f.path));
    }
    return [hint, list];
  }

  /** A file's text under its row (filled in once read). */
  #viewer(path: string): HTMLElement {
    const box = el("div", "lib-view");
    const pre = el("pre", "", "Reading…");
    pre.dir = "auto";
    box.append(pre);
    this.#env
      .post<{ text: string | null; size: number }>("file-read", { path })
      .then((f) => {
        if (f.text === null) {
          pre.textContent = `Not text, or too big to show (${size(f.size)}).`;
          return;
        }
        pre.textContent = f.text || "(empty)";
        const copy = el("button", "ghost");
        copy.innerHTML = `${this.#env.icon("copy")}Copy`;
        copy.onclick = () => void navigator.clipboard.writeText(f.text ?? "");
        box.append(copy);
      })
      .catch((e) => (pre.textContent = e instanceof Error ? e.message : String(e)));
    return box;
  }

  #deleteButton(path: string, question: string): HTMLButtonElement {
    const del = el("button", "icon-button");
    del.innerHTML = this.#env.icon("trash");
    del.title = "Delete";
    del.setAttribute("aria-label", `Delete ${path}`);
    del.onclick = (e) => {
      e.stopPropagation();
      if (!confirm(question)) return;
      this.#env.post("file-delete", { path }).catch(this.#env.fail);
    };
    return del;
  }

  #skillsTab(): HTMLElement[] {
    const hint = el(
      "p",
      "hint",
      "Instructions for a kind of request, which the model follows when one comes. Ask it to make something a skill, run one by typing /name, or add one shared as a .zip or SKILL.md (as your phone's Export makes).",
    );
    const add = el("button", "", "Add a skill…");
    const pick = el("input");
    pick.type = "file";
    pick.accept = ".zip,.md";
    pick.hidden = true;
    add.onclick = () => pick.click();
    pick.onchange = async () => {
      const file = pick.files?.[0];
      pick.value = "";
      if (!file) return;
      try {
        const bytes = new Uint8Array(await file.arrayBuffer());
        let bin = "";
        for (let i = 0; i < bytes.length; i += 0x8000)
          bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
        await this.#env.post("skill-install", { data: btoa(bin) });
      } catch (e) {
        this.#env.fail(e);
      }
    };
    const buttons = el("div", "buttons");
    buttons.append(add, pick);
    if (!this.#skills.length) return [hint, el("p", "empty", "No skills yet."), buttons];
    const list = el("div", "lib-list");
    for (const s of this.#skills) {
      const row = el("div", "lib-row");
      const text = el("div", "lib-text");
      text.append(el("strong", "", s.name), el("span", "hint wrap", s.description));
      const only = el("label", "switch small");
      const box = el("input");
      box.type = "checkbox";
      box.checked = s.manual;
      box.onchange = () =>
        this.#env.post("skill-manual", { name: s.name, manual: box.checked }).catch(this.#env.fail);
      only.append(box, "Only when I run it");
      text.append(only);
      const run = el("button", "ghost", "Run");
      run.title = `Type /${s.name} in the chat`;
      run.onclick = () => {
        this.close();
        this.#env.runSkill(s.name);
      };
      row.append(text, run, this.#deleteButton(`skills/${s.name}`, `Delete the skill ${s.name}?`));
      list.append(row);
    }
    return [hint, list, buttons];
  }
}
