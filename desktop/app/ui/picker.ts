// The model picker in the top bar: a button showing the model picked and its effort ("Sonnet · Claude · High"),
// opening a panel with a search box over the models in sections (src/picker.ts decides what goes where and what
// each is called), and under them the effort of the model highlighted, as a row of buttons with only the levels
// that model takes. Typing filters; Up and Down move, Left and Right change the highlighted model's effort, Enter
// picks it (or opens a folder), Esc closes. The models used last come first. main.ts gives it the models and the
// efforts, and hears the picks.

import {
  type Folder,
  type PickerModel,
  type Row,
  effortName,
  label,
  modelKey,
  sections,
  used,
} from "../../src/picker.ts";

/** A model's efforts, as the window has them: the levels it takes, the one picked ("" its own), and why they can't be changed now (Thinking off). */
export interface Efforts {
  levels: string[];
  current: string;
  locked: string | null;
}

export interface PickerState {
  models: PickerModel[];
  /** The model picked (its key), listed or not, and how to show it while it isn't listed. */
  picked: { key: string; name: string; where: string } | null;
  /** Shown in place of the list when there is nothing to pick. */
  empty: string;
  /** Under the list: a server that couldn't be reached. */
  error: string | null;
  agentsServer: string;
  efforts: (m: PickerModel) => Efforts;
}

const RECENT_KEY = "recent-models";
const OPEN_KEY = "open-folders";

const read = (key: string): string[] => {
  try {
    const v = JSON.parse(localStorage.getItem(key) ?? "[]") as unknown;
    return Array.isArray(v) ? v.map(String) : [];
  } catch {
    return [];
  }
};

const chevron = '<svg viewBox="0 0 24 24" class="chevron"><path d="m6 9 6 6 6-6"/></svg>';

const span = (cls: string, text: string) => {
  const s = document.createElement("span");
  s.className = cls;
  s.textContent = text;
  return s;
};

export class Picker {
  #button: HTMLButtonElement;
  #panel: HTMLDivElement;
  #search: HTMLInputElement;
  #list: HTMLDivElement;
  #effort: HTMLDivElement;
  #state: PickerState | null = null;
  /** The row or folder the arrows are on (its key). */
  #active = "";
  /** The models of the rows on screen, by their keys (Recent's start with "recent "). */
  #rows = new Map<string, PickerModel>();
  #open = new Set(read(OPEN_KEY));
  #onPick: (m: PickerModel) => void;
  #onEffort: (m: PickerModel, effort: string) => void;

  constructor(
    button: HTMLButtonElement,
    onPick: (m: PickerModel) => void,
    onEffort: (m: PickerModel, effort: string) => void,
  ) {
    this.#button = button;
    this.#onPick = onPick;
    this.#onEffort = onEffort;
    this.#panel = document.createElement("div");
    this.#panel.id = "picker";
    this.#panel.hidden = true;
    this.#search = document.createElement("input");
    this.#search.type = "search";
    this.#search.placeholder = "Search models";
    this.#search.spellcheck = false;
    this.#search.setAttribute("aria-controls", "picker-list");
    this.#list = document.createElement("div");
    this.#list.id = "picker-list";
    this.#list.setAttribute("role", "listbox");
    this.#effort = document.createElement("div");
    this.#effort.id = "picker-effort";
    this.#panel.append(this.#search, this.#list, this.#effort);
    document.body.append(this.#panel);

    button.setAttribute("aria-haspopup", "listbox");
    button.onclick = () => (this.#panel.hidden ? this.open() : this.close());
    button.onkeydown = (e) => {
      if (e.key === "ArrowDown" && this.#panel.hidden) {
        e.preventDefault();
        this.open();
      }
    };
    this.#search.oninput = () => {
      this.#active = "";
      this.#render();
    };
    this.#search.onkeydown = (e) => this.#key(e);
    // a click anywhere else closes it
    document.addEventListener("mousedown", (e) => {
      const t = e.target as Node;
      if (!this.#panel.hidden && !this.#panel.contains(t) && !button.contains(t)) this.close();
    });
    window.addEventListener("resize", () => this.#place());
    window.addEventListener("blur", () => this.close());
  }

  get isOpen() {
    return !this.#panel.hidden;
  }

  update(state: PickerState) {
    this.#state = state;
    const m = state.models.find((x) => modelKey(x.server, x.id) === state.picked?.key);
    const shown = m ? label(m, state.models, state.agentsServer) : state.picked;
    this.#button.replaceChildren(span("picker-name", shown?.name ?? state.empty));
    if (shown?.where) this.#button.append(span("picker-where", shown.where));
    const e = m ? state.efforts(m) : null;
    if (e?.current && !e.locked) this.#button.append(span("picker-effort", effortName(e.current)));
    this.#button.insertAdjacentHTML("beforeend", chevron);
    this.#button.title = state.error ?? "The model that answers, and how hard it thinks (Ctrl+K)";
    if (this.isOpen) this.#render();
  }

  open() {
    this.#search.value = "";
    this.#active = this.#state?.picked?.key ?? "";
    this.#panel.hidden = false;
    this.#button.setAttribute("aria-expanded", "true");
    this.#place();
    this.#render();
    this.#search.focus();
    this.#list.querySelector(".active")?.scrollIntoView({ block: "center" });
  }

  close() {
    if (this.#panel.hidden) return;
    this.#panel.hidden = true;
    this.#button.setAttribute("aria-expanded", "false");
  }

  /** Under the button, its end lined up with the button's, kept inside the window. */
  #place() {
    const r = this.#button.getBoundingClientRect();
    const width = Math.min(460, window.innerWidth - 16);
    this.#panel.style.width = `${width}px`;
    this.#panel.style.top = `${r.bottom + 6}px`;
    this.#panel.style.left = `${Math.max(8, Math.min(r.right - width, window.innerWidth - width - 8))}px`;
    this.#panel.style.maxHeight = `${Math.max(240, window.innerHeight - r.bottom - 24)}px`;
  }

  #pick(row: Row) {
    localStorage.setItem(RECENT_KEY, JSON.stringify(used(read(RECENT_KEY), row.key)));
    this.close();
    this.#button.focus();
    this.#onPick(row.model);
  }

  #toggle(folder: Folder) {
    if (this.#open.has(folder.key)) this.#open.delete(folder.key);
    else this.#open.add(folder.key);
    localStorage.setItem(OPEN_KEY, JSON.stringify([...this.#open]));
    this.#active = folder.key;
    this.#render();
  }

  /** The model highlighted, else the one picked. */
  #current(): PickerModel | undefined {
    const state = this.#state;
    if (!state) return undefined;
    return (
      this.#rows.get(this.#active) ?? state.models.find((x) => modelKey(x.server, x.id) === state.picked?.key)
    );
  }

  /** Left or Right: the highlighted model's effort one step down or up. */
  #step(by: number) {
    const m = this.#current();
    if (!m || !this.#state) return false;
    const e = this.#state.efforts(m);
    if (!e.levels.length || e.locked) return false;
    const all = ["", ...e.levels];
    const next = all[Math.max(0, Math.min(all.length - 1, all.indexOf(e.current) + by))];
    if (next !== e.current) this.#onEffort(m, next);
    return true;
  }

  #key(e: KeyboardEvent) {
    const items = [...this.#list.querySelectorAll<HTMLElement>("[data-key]")];
    const at = items.findIndex((x) => x.dataset.key === this.#active);
    const move = (to: number) => {
      const next = items[Math.max(0, Math.min(items.length - 1, to))];
      if (!next) return;
      this.#active = next.dataset.key ?? "";
      for (const x of items) x.classList.toggle("active", x === next);
      next.scrollIntoView({ block: "nearest" });
      this.#renderEffort();
    };
    // Left and Right move in the search box until it's empty or the caret is at its end
    const caretFree = !this.#search.value || this.#search.selectionStart === this.#search.value.length;
    if (e.key === "ArrowDown") move(at + 1);
    else if (e.key === "ArrowUp") move(at - 1);
    else if (e.key === "PageDown") move(at + 8);
    else if (e.key === "PageUp") move(at - 8);
    else if (e.key === "ArrowRight" && caretFree && this.#step(1)) {
      /* stepped */
    } else if (e.key === "ArrowLeft" && !this.#search.value && this.#step(-1)) {
      /* stepped */
    } else if (e.key === "Enter") (items[at] ?? items[0])?.click();
    else if (e.key === "Escape") {
      this.close();
      this.#button.focus();
    } else return;
    e.preventDefault();
    e.stopPropagation();
  }

  /** The effort bar under the list: the highlighted model's levels, or nothing when it has none. */
  #renderEffort() {
    const box = this.#effort;
    const m = this.#current();
    const e = m && this.#state ? this.#state.efforts(m) : null;
    box.hidden = !m || !e || !e.levels.length;
    if (!m || !e || !e.levels.length) return box.replaceChildren();
    const name = this.#state ? label(m, this.#state.models, this.#state.agentsServer).name : m.id;
    const head = document.createElement("div");
    head.className = "picker-effort-head";
    head.append(span("", "Effort"), span("note", e.locked ?? name));
    const row = document.createElement("div");
    row.className = "segments";
    row.setAttribute("role", "radiogroup");
    row.setAttribute("aria-label", `Effort for ${name}`);
    for (const level of ["", ...e.levels]) {
      const b = document.createElement("button");
      b.type = "button";
      b.textContent = effortName(level);
      b.className = level === e.current ? "on" : "";
      b.disabled = Boolean(e.locked);
      b.setAttribute("role", "radio");
      b.setAttribute("aria-checked", String(level === e.current));
      b.title = level ? `${effortName(level)} effort` : "The model's own effort";
      b.onmousedown = (ev) => ev.preventDefault(); // the search keeps the focus
      // an effort clicked for another model picks that model too (the panel stays: Enter or Esc closes it)
      b.onclick = () => {
        this.#onEffort(m, level);
        const key = modelKey(m.server, m.id);
        if (key !== this.#state?.picked?.key) {
          localStorage.setItem(RECENT_KEY, JSON.stringify(used(read(RECENT_KEY), key)));
          this.#onPick(m);
        }
      };
      row.append(b);
    }
    box.replaceChildren(head, row);
  }

  #render() {
    const state = this.#state;
    if (!state) return;
    const query = this.#search.value;
    const list = sections(state.models, {
      agentsServer: state.agentsServer,
      recent: read(RECENT_KEY),
      query,
    });
    const out: HTMLElement[] = [];
    this.#rows.clear();
    const picked = state.picked?.key;
    const row = (r: Row, key: string, inFolder: boolean) => {
      const b = document.createElement("div");
      b.className = `picker-row${inFolder ? " in-folder" : ""}${r.key === picked ? " picked" : ""}`;
      b.setAttribute("role", "option");
      b.setAttribute("aria-selected", String(r.key === picked));
      // the same model in Recent and in its section: keys apart, for the arrows
      b.dataset.key = key;
      this.#rows.set(key, r.model);
      b.append(span("name", r.name));
      if (r.model.description && r.model.description !== r.name) b.title = r.model.description;
      if (r.loaded) b.append(span("loaded", "loaded"));
      if (r.note) b.append(span("note", r.note));
      b.onmousedown = (e) => e.preventDefault(); // the search keeps the focus
      b.onclick = () => this.#pick(r);
      b.onmousemove = () => {
        if (this.#active === key) return;
        this.#active = key;
        for (const x of this.#list.querySelectorAll(".active")) x.classList.remove("active");
        b.classList.add("active");
        this.#renderEffort();
      };
      return b;
    };
    // the picked model not listed now (its server unreached): still shown, first
    if (state.picked && !query && !state.models.some((m) => modelKey(m.server, m.id) === picked)) {
      out.push(heading("Picked", "not listed now"));
      const r = row(
        {
          key: picked!,
          name: state.picked.name,
          note: state.picked.where,
          loaded: false,
          model: { id: "", server: "", where: "", ready: false },
        },
        picked!,
        false,
      );
      r.onclick = () => this.close();
      out.push(r);
    }
    for (const s of list) {
      out.push(heading(s.title, s.note));
      for (const r of s.rows) out.push(row(r, s.key === "recent" ? `recent ${r.key}` : r.key, false));
      for (const f of s.folders) {
        const open = Boolean(query) || this.#open.has(f.key);
        const b = document.createElement("div");
        b.className = `picker-folder${open ? " open" : ""}${query ? " found" : ""}`;
        // while searching, a folder is open and only a heading: the arrows go to its models
        if (!query) {
          b.dataset.key = f.key;
          b.setAttribute("role", "option");
          b.setAttribute("aria-expanded", String(open));
        }
        b.innerHTML = chevron;
        b.append(span("name", f.title), span("note", String(f.rows.length)));
        b.onmousedown = (e) => e.preventDefault();
        b.onclick = () => (query ? undefined : this.#toggle(f));
        b.onmousemove = () => {
          if (query || this.#active === f.key) return;
          this.#active = f.key;
          for (const x of this.#list.querySelectorAll(".active")) x.classList.remove("active");
          b.classList.add("active");
          this.#renderEffort();
        };
        out.push(b);
        if (open) for (const r of f.rows) out.push(row(r, r.key, true));
      }
    }
    if (!list.length) {
      const p = document.createElement("div");
      p.className = "picker-empty";
      p.textContent = query ? `No model matches “${query}”` : state.empty;
      out.push(p);
    }
    if (state.error) {
      const p = document.createElement("div");
      p.className = "picker-error";
      p.textContent = state.error;
      out.push(p);
    }
    this.#list.replaceChildren(...out);
    const items = [...this.#list.querySelectorAll<HTMLElement>("[data-key]")];
    // the picked model in its section, rather than in Recent
    const active =
      items.find((x) => x.dataset.key === this.#active) ??
      items.find((x) => x.dataset.key === `recent ${this.#active}`) ??
      items[0];
    if (active) {
      active.classList.add("active");
      this.#active = active.dataset.key ?? "";
    }
    this.#renderEffort();
  }
}

function heading(title: string, note: string): HTMLElement {
  const h = document.createElement("div");
  h.className = "picker-heading";
  h.append(span("title", title));
  if (note) h.append(span("note", note));
  return h;
}
