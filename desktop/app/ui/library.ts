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

interface Task {
  id: string;
  prompt: string;
  enabled: boolean;
  when: string;
  title: string;
  next: number | null;
  running: boolean;
}
interface Reminder {
  id: string;
  text: string;
  at: number;
  alarm: boolean;
  group: string;
}

interface Artifact {
  id: string;
  name: string;
  icon: string;
  color: number;
  source: string;
  entry: string;
  version: number;
  latest: number;
  updated: number;
  versions: number[];
}

export type Tab = "pages" | "files" | "skills" | "scheduled";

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
  #tab: Tab = "pages";
  #files: StoredFile[] = [];
  #skills: Skill[] = [];
  #tasks: Task[] = [];
  #artifacts: Artifact[] = [];
  #reminders: Reminder[] = [];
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
      const t = await this.#env.post<{ tasks: Task[]; reminders: Reminder[] }>("schedules");
      this.#tasks = t.tasks;
      this.#reminders = t.reminders;
      this.#artifacts = await this.#env.post<Artifact[]>("artifacts");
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
      ["pages", "Pages"],
      ["files", "Files"],
      ["skills", "Skills"],
      ["scheduled", "Scheduled"],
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
    const tabs_: Record<Tab, () => HTMLElement[]> = {
      pages: () => this.#pagesTab(),
      files: () => this.#filesTab(),
      skills: () => this.#skillsTab(),
      scheduled: () => this.#scheduledTab(),
    };
    const body = tabs_[this.#tab]();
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

  #scheduledTab(): HTMLElement[] {
    const hint = el(
      "p",
      "hint",
      "Requests that run by themselves, and reminders. Ask the model: “every morning at 7, the weather here”, “remind me at 5 to call Sami”. They come while Llama Chat is open; a time missed while it was closed runs when it opens.",
    );
    const out: HTMLElement[] = [hint];
    const tasks = el("div", "lib-list");
    for (const t of this.#tasks) {
      const row = el("div", "lib-row static");
      const text = el("div", "lib-text");
      const next = t.running ? "Running now…" : t.next ? `Next: ${when(t.next)}` : "Paused";
      text.append(el("strong", "", t.title), el("span", "hint", `${t.when} · ${next}`));
      const on = el("label", "switch small");
      const box = el("input");
      box.type = "checkbox";
      box.checked = t.enabled;
      box.onchange = () =>
        this.#env.post("schedule-enable", { id: t.id, enabled: box.checked }).catch(this.#env.fail);
      on.append(box, "On");
      text.append(on);
      const run = el("button", "ghost", "Run now");
      run.disabled = t.running;
      run.onclick = () => this.#env.post("schedule-run", { id: t.id }).catch(this.#env.fail);
      const del = el("button", "icon-button");
      del.innerHTML = this.#env.icon("trash");
      del.title = "Delete";
      del.setAttribute("aria-label", `Delete the task ${t.title}`);
      del.onclick = () => {
        if (confirm(`Delete the task “${t.title}”?`))
          this.#env.post("schedule-delete", { id: t.id }).catch(this.#env.fail);
      };
      row.title = t.prompt;
      row.append(text, run, del);
      tasks.append(row);
    }
    out.push(el("h2", "", "Tasks"), this.#tasks.length ? tasks : el("p", "empty", "No scheduled tasks."));
    // reminders: a batch as one row
    const groups = new Map<string, Reminder[]>();
    for (const r of this.#reminders) {
      const key = r.group || r.id;
      groups.set(key, [...(groups.get(key) ?? []), r]);
    }
    const list = el("div", "lib-list");
    for (const g of groups.values()) {
      const row = el("div", "lib-row static");
      const text = el("div", "lib-text");
      const first = g[0];
      const ring = g.some((r) => r.alarm) ? " · stays on screen" : "";
      text.append(
        el("strong", "", first.group || first.text),
        el(
          "span",
          "hint",
          g.length > 1
            ? `${g.length} reminders, ${when(first.at)} to ${when(g.at(-1)!.at)}${ring}`
            : `${when(first.at)}${ring}`,
        ),
      );
      const del = el("button", "icon-button");
      del.innerHTML = this.#env.icon("trash");
      del.title = "Delete";
      del.setAttribute("aria-label", `Delete ${first.group || first.text}`);
      del.onclick = () => {
        if (
          confirm(
            g.length > 1
              ? `Delete the ${g.length} reminders “${first.group}”?`
              : `Delete the reminder “${first.text}”?`,
          )
        )
          this.#env.post("reminder-delete", { ids: g.map((r) => r.id) }).catch(this.#env.fail);
      };
      row.append(text, del);
      list.append(row);
    }
    out.push(el("h2", "", "Reminders"), groups.size ? list : el("p", "empty", "No reminders."));
    return out;
  }

  /** The artifacts: the model's pages the user keeps, each opened in a window of its own. */
  #pagesTab(): HTMLElement[] {
    const hint = el(
      "p",
      "hint",
      "Small apps the model made for you: ask it for one (“a tasbih counter”, “flashcards for my Arabic words”), and to keep it. Each opens in a window of its own; its data stays in your files.",
    );
    if (!this.#artifacts.length) return [hint, el("p", "empty", "No pages kept yet.")];
    const grid = el("div", "lib-grid");
    for (const a of this.#artifacts) {
      const card = el("div", "lib-card");
      const tile = el("button", "lib-tile", a.icon || a.name.slice(0, 1).toUpperCase());
      tile.style.background = `#${(a.color >>> 0).toString(16).padStart(8, "0").slice(2)}`;
      tile.title = `Open ${a.name}`;
      tile.onclick = () => this.#env.post("page-open", { artifact: a.id }).catch(this.#env.fail);
      const name = el("strong", "", a.name);
      const meta = el(
        "span",
        "hint",
        a.versions.length > 1 ? `Version ${a.version} of ${a.latest}` : when(a.updated),
      );
      const row = el("div", "lib-card-row");
      if (a.versions.length > 1) {
        const pick = el("select");
        pick.title = "The version it opens";
        for (const v of a.versions) {
          const o = el("option", "", `v${v}${v === a.latest ? " (newest)" : ""}`);
          o.value = String(v);
          o.selected = v === a.version;
          pick.append(o);
        }
        pick.onchange = () =>
          this.#env.post("artifact-use", { id: a.id, version: Number(pick.value) }).catch(this.#env.fail);
        row.append(pick);
      }
      const del = el("button", "icon-button");
      del.innerHTML = this.#env.icon("trash");
      del.title = "Delete";
      del.setAttribute("aria-label", `Delete ${a.name}`);
      del.onclick = () => {
        if (confirm(`Delete “${a.name}”? Its page stays in your files (${a.source}).`))
          this.#env.post("artifact-delete", { id: a.id }).catch(this.#env.fail);
      };
      row.append(el("span", "spacer"), del);
      card.append(tile, name, meta, row);
      grid.append(card);
    }
    return [hint, grid];
  }
}
