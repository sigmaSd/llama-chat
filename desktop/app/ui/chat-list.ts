// The chats in the side list: the pinned ones in a "Pinned" group on top, then the rest, in the order the user
// gave them (src/history.ts keeps it). A chat is renamed in place (double-click its title, F2, or Rename in its
// right-click menu: Enter or a click away keeps the name, Esc or an empty name leaves it), pinned from its menu,
// and moved by dragging (into or out of Pinned pins or unpins it) or with Alt+Up and Alt+Down. A search box on
// top (Ctrl+F) lists the chats whose title or messages have the words, each with the line they were found in.
// Chats other programs asked for (`llama-chat ask`) have an Agent badge, and a line on top hides them.
// main.ts gives it the list and does what it asks.

import type { ChatInfo } from "../../src/history.ts";

export interface ChatListActions {
  open: (id: string) => void;
  rename: (id: string, name: string) => void;
  /** Into the Pinned group or the rest, before `before` (null: at the group's end). */
  move: (id: string, pinned: boolean, before: string | null) => void;
  delete: (chat: ChatInfo) => void;
  /** The chats with these words in their title or messages, with the line they're in ("" for the title). */
  search: (query: string) => Promise<(ChatInfo & { found: string })[]>;
}

const svg = (path: string) => `<svg viewBox="0 0 24 24">${path}</svg>`;
const PIN = svg('<path d="M12 17v5M8.5 3h7l-1 6 3.5 3.5V15h-12v-2.5L9.5 9z"/>');
const TRASH = svg('<path d="M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14"/>');
const GLOBE = svg(
  '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
);
const TYPE = "application/x-llamachat-chat";

/** Where a dragged chat would land. */
interface Drop {
  pinned: boolean;
  before: string | null;
  /** The row the line is drawn at, and on which side. */
  row: HTMLElement | null;
  after: boolean;
}

export interface Work {
  running: string[];
  browsing: string[];
}

export class ChatList {
  #side: HTMLElement;
  #do: ChatListActions;
  #chats: ChatInfo[] = [];
  #openId: string | null = null;
  /** The chats an answer is being written in, and those of them that use the browser: their rows say so. */
  #work: Work = { running: [], browsing: [] };
  /** A rename under way: the list waits for it before drawing itself again. */
  #editing: string | null = null;
  #pending = false;
  /** The chat to focus once the list is drawn again (moved with the keys). */
  #focus: string | null = null;
  #dragging: string | null = null;
  #menu: HTMLDivElement;
  #search: HTMLInputElement;
  /** What the search found, for the words in the box; null while it's empty. */
  #found: (ChatInfo & { found: string })[] | null = null;
  #searching = 0;
  /** The chats of other programs' requests aren't listed (remembered). */
  #hideAgents = localStorage.getItem("hideAgentChats") === "1";

  constructor(aside: HTMLElement, actions: ChatListActions) {
    this.#do = actions;
    this.#search = document.createElement("input");
    this.#search.type = "search";
    this.#search.id = "chat-search";
    this.#search.placeholder = "Search chats";
    this.#search.spellcheck = false;
    this.#search.setAttribute("aria-label", "Search chats");
    this.#search.oninput = () => this.#find();
    this.#search.onkeydown = (e) => {
      if (e.key === "Escape" && this.#search.value) {
        e.preventDefault();
        e.stopPropagation();
        this.#search.value = "";
        this.#find();
      } else if (e.key === "ArrowDown") {
        e.preventDefault();
        this.#side.querySelector<HTMLElement>(".chat-item")?.focus();
      } else if (e.key === "Enter") this.#side.querySelector<HTMLElement>(".chat-item")?.click();
    };
    const side = div("chat-list");
    aside.replaceChildren(this.#search, side);
    this.#side = side;
    this.#menu = document.createElement("div");
    this.#menu.id = "chat-menu";
    this.#menu.setAttribute("role", "menu");
    this.#menu.hidden = true;
    document.body.append(this.#menu);
    document.addEventListener("mousedown", (e) => {
      if (!this.#menu.hidden && !this.#menu.contains(e.target as Node)) this.#closeMenu(false);
    });
    window.addEventListener("blur", () => this.#closeMenu(false));
    window.addEventListener("resize", () => this.#closeMenu(false));
    this.#menu.onkeydown = (e) => this.#menuKey(e);
    side.addEventListener("dragover", (e) => this.#dragOver(e));
    side.addEventListener("dragleave", (e) => {
      if (!side.contains(e.relatedTarget as Node)) this.#mark(null);
    });
    side.addEventListener("drop", (e) => this.#drop(e));
  }

  /** Ctrl+F: to the search box. */
  focusSearch() {
    this.#search.focus();
    this.#search.select();
  }

  /** Asks for the chats with the box's words (the last asked wins), then lists them. */
  #find(): void {
    const query = this.#search.value.trim();
    const asked = ++this.#searching;
    if (!query) {
      this.#found = null;
      return this.render(this.#chats, this.#openId);
    }
    void this.#do.search(query).then(
      (found) => {
        if (asked !== this.#searching) return;
        this.#found = found;
        this.render(this.#chats, this.#openId);
      },
      () => {},
    );
  }

  render(chats: ChatInfo[], openId: string | null, work: Work = this.#work): void {
    this.#work = work;
    const changed = chats !== this.#chats;
    this.#chats = chats;
    this.#openId = openId;
    if (this.#editing || this.#dragging) {
      this.#pending = true;
      return;
    }
    this.#pending = false;
    if (this.#found) {
      // the list changed (a title, a new answer): search again
      if (changed) return this.#find();
      const found = this.#found;
      const out: HTMLElement[] = found.map((c) => this.#row(chats.find((x) => x.id === c.id) ?? c, c.found));
      if (!found.length) {
        const none = div("side-empty");
        none.textContent = `No chat has “${this.#search.value.trim()}”.`;
        out.push(none);
      }
      this.#side.replaceChildren(...out);
      return;
    }
    if (!chats.length) {
      const empty = div("side-empty");
      empty.textContent = "Your chats will be listed here.";
      this.#side.replaceChildren(empty);
      return;
    }
    // one the user pinned or has open stays
    const asked = chats.filter((c) => c.from !== undefined && !c.pinned);
    const hidden = (c: ChatInfo) => this.#hideAgents && asked.includes(c) && c.id !== openId;
    const pinned = chats.filter((c) => c.pinned);
    const rest = chats.filter((c) => !c.pinned && !hidden(c));
    const out: HTMLElement[] = [];
    if (asked.length) out.push(this.#filter(asked.length));
    if (pinned.length) {
      out.push(heading("Pinned", true), ...pinned.map((c) => this.#row(c)));
      if (rest.length) out.push(heading("Chats", false));
    } else {
      // shown only while a chat is dragged: somewhere to drop it to pin it
      const zone = div("pin-zone");
      zone.dataset.zone = "pinned";
      zone.innerHTML = PIN;
      zone.append("Drop here to pin");
      out.push(zone);
    }
    out.push(...rest.map((c) => this.#row(c)));
    this.#side.replaceChildren(...out);
    if (this.#focus) {
      this.#side.querySelector<HTMLElement>(`.chat-item[data-id="${this.#focus}"]`)?.focus();
      this.#focus = null;
    }
  }

  /** Shows or hides the chats other programs asked for. */
  #filter(count: number): HTMLElement {
    const b = document.createElement("button");
    b.type = "button";
    b.className = "agent-filter";
    b.setAttribute("aria-pressed", String(this.#hideAgents));
    b.textContent = this.#hideAgents
      ? `Show ${count} agent chat${count === 1 ? "" : "s"}`
      : "Hide agent chats";
    b.title = "Chats that other programs asked for (llama-chat ask)";
    b.onclick = () => {
      this.#hideAgents = !this.#hideAgents;
      localStorage.setItem("hideAgentChats", this.#hideAgents ? "1" : "0");
      this.render(this.#chats, this.#openId);
    };
    return b;
  }

  /** A chat's row; a search's result has the line its words were found in under the title, and isn't dragged. */
  #row(c: ChatInfo, found?: string): HTMLElement {
    const row = div(`chat-item${c.id === this.#openId ? " open" : ""}${c.pinned ? " pinned" : ""}`);
    row.dataset.id = c.id;
    row.tabIndex = 0;
    row.draggable = found === undefined;
    row.setAttribute("role", "button");
    row.setAttribute("aria-current", String(c.id === this.#openId));
    row.title = `${c.title}\nDouble-click to rename, drag to move, right-click for more`;
    if (c.pinned)
      row.insertAdjacentHTML("beforeend", `<span class="pin-mark" aria-label="Pinned">${PIN}</span>`);
    const name = document.createElement("span");
    name.className = "title";
    name.textContent = c.title;
    name.dir = "auto";
    if (c.from !== undefined) {
      const badge = document.createElement("span");
      badge.className = "agent-mark";
      badge.textContent = "Agent";
      badge.title = `${c.from} asked`;
      row.append(badge);
    }
    if (this.#work.running.includes(c.id)) {
      const browsing = this.#work.browsing.includes(c.id);
      const what = browsing ? "Browsing" : "Working";
      row.insertAdjacentHTML(
        "beforeend",
        `<span class="work-mark${browsing ? " browsing" : ""}" role="img" aria-label="${what}" title="${what}">${browsing ? GLOBE : ""}</span>`,
      );
    }
    const del = document.createElement("button");
    del.className = "delete";
    del.tabIndex = -1;
    del.innerHTML = TRASH;
    del.title = "Delete this chat";
    del.onclick = (e) => {
      e.stopPropagation();
      this.#do.delete(c);
    };
    if (found) {
      const text = document.createElement("span");
      text.className = "text";
      const line = document.createElement("span");
      line.className = "found";
      line.textContent = found;
      line.dir = "auto";
      text.append(name, line);
      row.append(text, del);
    } else row.append(name, del);
    row.onclick = () => this.#do.open(c.id);
    name.ondblclick = (e) => {
      e.stopPropagation();
      this.#rename(c.id);
    };
    row.oncontextmenu = (e) => {
      e.preventDefault();
      this.#openMenu(c, e.clientX, e.clientY);
    };
    row.onkeydown = (e) => {
      if (e.target !== row) return;
      if (e.key === "Enter" || e.key === " ") this.#do.open(c.id);
      else if (e.key === "F2") this.#rename(c.id);
      else if (e.altKey && (e.key === "ArrowUp" || e.key === "ArrowDown")) {
        // moved in the list, not among a search's results
        if (!this.#found) this.#step(c, e.key === "ArrowUp" ? -1 : 1);
      } else if (e.key === "ArrowUp" || e.key === "ArrowDown")
        this.#focusNext(row, e.key === "ArrowUp" ? -1 : 1);
      else if (e.key === "Delete") this.#do.delete(c);
      else if (e.key === "ContextMenu" || (e.shiftKey && e.key === "F10")) {
        const r = row.getBoundingClientRect();
        this.#openMenu(c, r.left + 24, r.bottom, true);
      } else return;
      e.preventDefault();
    };
    row.ondragstart = (e) => {
      if (!e.dataTransfer) return;
      this.#dragging = c.id;
      e.dataTransfer.setData(TYPE, c.id);
      e.dataTransfer.effectAllowed = "move";
      row.classList.add("dragged");
      this.#side.classList.add("dragging");
    };
    row.ondragend = () => {
      this.#dragging = null;
      row.classList.remove("dragged");
      this.#side.classList.remove("dragging");
      this.#mark(null);
      if (this.#pending) this.render(this.#chats, this.#openId);
    };
    return row;
  }

  #focusNext(row: HTMLElement, by: number) {
    const rows = [...this.#side.querySelectorAll<HTMLElement>(".chat-item")];
    rows[rows.indexOf(row) + by]?.focus();
  }

  /** Alt+Up / Alt+Down: one place up or down; past the Pinned group's edge, into or out of it. */
  #step(c: ChatInfo, by: number) {
    const group = this.#chats.filter((x) => x.pinned === c.pinned);
    const at = group.findIndex((x) => x.id === c.id);
    this.#focus = c.id;
    if (by < 0) {
      if (at > 0) this.#do.move(c.id, c.pinned, group[at - 1].id);
      else if (!c.pinned) this.#do.move(c.id, true, null);
    } else if (at < group.length - 1) this.#do.move(c.id, c.pinned, group[at + 2]?.id ?? null);
    else if (c.pinned) this.#do.move(c.id, false, this.#chats.find((x) => !x.pinned)?.id ?? null);
  }

  #pin(c: ChatInfo) {
    if (c.pinned) this.#do.move(c.id, false, this.#chats.find((x) => !x.pinned)?.id ?? null);
    else this.#do.move(c.id, true, null);
  }

  /** The title becomes a field, its text selected: Enter or a click away keeps it, Esc or empty leaves it. */
  #rename(id: string) {
    this.#closeMenu(false);
    const row = this.#side.querySelector<HTMLElement>(`.chat-item[data-id="${id}"]`);
    const chat = this.#chats.find((c) => c.id === id);
    const name = row?.querySelector<HTMLElement>(".title");
    if (!row || !chat || !name) return;
    this.#editing = id;
    row.draggable = false;
    row.classList.add("editing");
    const input = document.createElement("input");
    input.className = "chat-rename";
    input.value = chat.title;
    input.dir = "auto";
    input.maxLength = 120;
    input.setAttribute("aria-label", "Chat name");
    name.replaceWith(input);
    input.focus();
    input.select();
    let done = false;
    const end = (keep: boolean) => {
      if (done) return;
      done = true;
      const value = input.value.replace(/\s+/g, " ").trim();
      this.#editing = null;
      this.#focus = id;
      if (keep && value && value !== chat.title) this.#do.rename(id, value);
      this.render(this.#chats, this.#openId);
    };
    input.onkeydown = (e) => {
      e.stopPropagation();
      if (e.key === "Enter") end(true);
      else if (e.key === "Escape") end(false);
    };
    input.onblur = () => end(true);
    input.onclick = (e) => e.stopPropagation();
    input.ondblclick = (e) => e.stopPropagation();
  }

  #openMenu(c: ChatInfo, x: number, y: number, keyboard = false) {
    const item = (label: string, keys: string, run: () => void, cls = "") => {
      const b = document.createElement("button");
      b.type = "button";
      b.setAttribute("role", "menuitem");
      b.className = cls;
      b.textContent = label;
      if (keys) {
        const k = document.createElement("span");
        k.className = "hint";
        k.textContent = keys;
        b.append(k);
      }
      b.onclick = () => {
        this.#closeMenu(false);
        run();
      };
      return b;
    };
    this.#menu.replaceChildren(
      item("Rename", "F2", () => this.#rename(c.id)),
      item(c.pinned ? "Unpin" : "Pin", "", () => {
        this.#focus = c.id;
        this.#pin(c);
      }),
      item("Delete", "Del", () => this.#do.delete(c), "danger"),
    );
    this.#menu.dataset.chat = c.id;
    this.#menu.hidden = false;
    const w = this.#menu.offsetWidth;
    const h = this.#menu.offsetHeight;
    this.#menu.style.left = `${Math.min(x, window.innerWidth - w - 8)}px`;
    this.#menu.style.top = `${Math.min(y, window.innerHeight - h - 8)}px`;
    // the first item takes the focus; its ring only when the menu was opened with the keys
    this.#menu.querySelector("button")?.focus({ focusVisible: keyboard });
  }

  #closeMenu(refocus: boolean) {
    if (this.#menu.hidden) return;
    this.#menu.hidden = true;
    const id = this.#menu.dataset.chat;
    if (refocus && id) this.#side.querySelector<HTMLElement>(`.chat-item[data-id="${id}"]`)?.focus();
  }

  #menuKey(e: KeyboardEvent) {
    const items = [...this.#menu.querySelectorAll<HTMLButtonElement>("button")];
    const at = items.indexOf(document.activeElement as HTMLButtonElement);
    if (e.key === "ArrowDown") items[(at + 1) % items.length]?.focus();
    else if (e.key === "ArrowUp") items[(at - 1 + items.length) % items.length]?.focus();
    else if (e.key === "Escape" || e.key === "Tab") this.#closeMenu(true);
    else return;
    e.preventDefault();
  }

  /** Where the chat would land at this point of the list: above or below the row under it, or a group's end. */
  #target(e: DragEvent): Drop | null {
    const t = e.target as HTMLElement;
    if (t.closest?.("[data-zone=pinned]")) return { pinned: true, before: null, row: null, after: false };
    const h = t.closest?.<HTMLElement>(".side-heading");
    if (h) {
      // a heading: the top of its group
      const pinned = h.dataset.group === "pinned";
      const first = this.#chats.find((c) => c.pinned === pinned);
      const row = first ? this.#rowOf(first.id) : null;
      return { pinned, before: first?.id ?? null, row, after: false };
    }
    const row = t.closest?.<HTMLElement>(".chat-item");
    if (!row) {
      // below the last chat: the end of the list
      const last = this.#chats.at(-1);
      return last ? { pinned: last.pinned, before: null, row: this.#rowOf(last.id), after: true } : null;
    }
    const chat = this.#chats.find((c) => c.id === row.dataset.id);
    if (!chat) return null;
    const r = row.getBoundingClientRect();
    const after = e.clientY > r.top + r.height / 2;
    const group = this.#chats.filter((c) => c.pinned === chat.pinned);
    const before = after ? (group[group.indexOf(chat) + 1]?.id ?? null) : chat.id;
    return { pinned: chat.pinned, before, row, after };
  }

  #rowOf(id: string) {
    return this.#side.querySelector<HTMLElement>(`.chat-item[data-id="${id}"]`);
  }

  #dragOver(e: DragEvent) {
    if (!this.#dragging || !e.dataTransfer) return;
    const drop = this.#target(e);
    if (!drop) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = "move";
    this.#mark(drop);
  }

  /** The drop line: above or below a row, or the Pinned zone lit. */
  #mark(drop: Drop | null) {
    for (const x of this.#side.querySelectorAll(".drop-before, .drop-after, .drop-in"))
      x.classList.remove("drop-before", "drop-after", "drop-in");
    if (!drop) return;
    if (drop.row) drop.row.classList.add(drop.after ? "drop-after" : "drop-before");
    else this.#side.querySelector("[data-zone=pinned]")?.classList.add("drop-in");
  }

  #drop(e: DragEvent) {
    const id = this.#dragging;
    const drop = id ? this.#target(e) : null;
    this.#mark(null);
    if (!id || !drop) return;
    e.preventDefault();
    const chat = this.#chats.find((c) => c.id === id);
    if (!chat || drop.before === id) return;
    // dropped right where it is: nothing to do
    const group = this.#chats.filter((c) => c.pinned === drop.pinned);
    const next = group[group.findIndex((c) => c.id === id) + 1]?.id ?? null;
    if (chat.pinned === drop.pinned && drop.before === next) return;
    this.#do.move(id, drop.pinned, drop.before);
  }
}

function div(cls: string): HTMLDivElement {
  const d = document.createElement("div");
  d.className = cls;
  return d;
}

function heading(title: string, pinned: boolean): HTMLElement {
  const h = div("side-heading");
  h.dataset.group = pinned ? "pinned" : "rest";
  if (pinned) h.innerHTML = PIN;
  h.append(title);
  return h;
}
