// The browser's tabs, by chat (src/browser.ts; the shell draws them: shell/electron/browser.ts). A chat has its
// own tabs, numbered 1, 2, 3 in it, one of them active: the panel shows only the open chat's, and the model
// clicks and types in its own chat's. What's here has no Electron in it: which tabs there are, which one is
// active, whether the panel is open for the chat, and which pages may sleep (each live one is a process of
// 100-300 MB). A chat not sent yet has its tabs under DRAFT; they move to the chat once it exists (adopt).
//
// Kept in a file of their own (<data>/tabs.json: address and title per chat), not in the chats' files, whose
// format is Android's too. After a restart they come back asleep, their panel closed.

import { readFileSync, renameSync, writeFileSync } from "node:fs";
import { Numbers } from "./browser.ts";

/** The new chat's tabs, before its first message gives it an id. */
export const DRAFT = "";

/** A chat's tabs, at most: past it, a page that would open one more loads in the current one. */
export const MOST = 8;

/** Pages kept live in all chats together, besides the busy ones and the one on screen. */
export const LIVE = 6;

/** A page nobody used for this long sleeps. */
export const IDLE = 10 * 60_000;

export interface Tab {
  /** 1, 2, 3… in its chat, never given twice. */
  id: number;
  /** "" while nothing was opened in it. */
  url: string;
  title: string;
}

export interface ChatTabs {
  tabs: Tab[];
  /** The active one's id; null with no tab. */
  active: number | null;
  next: number;
  /** The panel is open for this chat (it shows while the chat is the one on screen). */
  open: boolean;
  /** The user closed the panel: it doesn't come up by itself again until their next message. */
  dismissed: boolean;
  /** The [numbers] of its pages, counted on across all its tabs: one number means one thing in the chat. */
  numbers: Numbers;
}

const str = (v: unknown) => (typeof v === "string" ? v : "");

export class Tabs {
  #file: string | null;
  #chats = new Map<string, ChatTabs>();
  #saving: ReturnType<typeof setTimeout> | undefined;

  /** [file]: where they're kept; none (tests): only in memory. */
  constructor(file: string | null = null) {
    this.#file = file;
    if (file) this.#load(file);
  }

  /** The chat's tabs, without making any. */
  peek(chat: string): ChatTabs | undefined {
    return this.#chats.get(chat);
  }

  of(chat: string): ChatTabs {
    let c = this.#chats.get(chat);
    if (!c) {
      c = { tabs: [], active: null, next: 1, open: false, dismissed: false, numbers: new Numbers() };
      this.#chats.set(chat, c);
    }
    return c;
  }

  chats(): string[] {
    return [...this.#chats.keys()];
  }

  active(chat: string): Tab | undefined {
    const c = this.#chats.get(chat);
    return c?.tabs.find((t) => t.id === c.active);
  }

  /** The chat a tab is in: it moves with it (adopt); undefined once closed. */
  chatOf(tab: Tab): string | undefined {
    for (const [id, c] of this.#chats) if (c.tabs.includes(tab)) return id;
    return undefined;
  }

  /** One more tab, after the active one; null when the chat has MOST already. */
  add(chat: string, url = "", activate = true): Tab | null {
    const c = this.of(chat);
    if (c.tabs.length >= MOST) return null;
    const tab: Tab = { id: c.next++, url, title: "" };
    const at = c.tabs.findIndex((t) => t.id === c.active);
    c.tabs.splice(at < 0 ? c.tabs.length : at + 1, 0, tab);
    if (activate || c.active === null) c.active = tab.id;
    this.save();
    return tab;
  }

  select(chat: string, id: number): Tab | undefined {
    const c = this.#chats.get(chat);
    const tab = c?.tabs.find((t) => t.id === id);
    if (c && tab && c.active !== id) {
      c.active = id;
      this.save();
    }
    return tab;
  }

  /** Closes one; the active one gives its place to the next beside it, else to the one before. */
  close(chat: string, id: number): Tab | undefined {
    const c = this.#chats.get(chat);
    const at = c?.tabs.findIndex((t) => t.id === id) ?? -1;
    if (!c || at < 0) return undefined;
    const [tab] = c.tabs.splice(at, 1);
    if (c.active === id) c.active = (c.tabs[at] ?? c.tabs[at - 1])?.id ?? null;
    if (!c.tabs.length) c.open = false;
    this.save();
    return tab;
  }

  /** The draft's tabs are the chat's now that it exists; the next new chat starts with none. */
  adopt(chat: string) {
    const c = this.#chats.get(DRAFT);
    if (!c || chat === DRAFT) return;
    this.#chats.delete(DRAFT);
    this.#chats.set(chat, c);
    this.save();
  }

  /** The chat is gone: its tabs too (returned, for their pages to be closed). */
  forget(chat: string): Tab[] {
    const c = this.#chats.get(chat);
    this.#chats.delete(chat);
    if (c) this.save();
    return c?.tabs ?? [];
  }

  /** Where a tab is now. */
  went(tab: Tab, url: string, title: string) {
    if (tab.url === url && tab.title === title) return;
    tab.url = url;
    tab.title = title;
    this.save();
  }

  #load(file: string) {
    let raw: Record<string, unknown>;
    try {
      raw = JSON.parse(readFileSync(file, "utf8")) as Record<string, unknown>;
    } catch {
      return; // none yet, or unreadable: only addresses are lost
    }
    for (const [chat, v] of Object.entries(raw ?? {})) {
      const x = v as { tabs?: unknown; active?: unknown; next?: unknown; numbers?: unknown } | null;
      if (!Array.isArray(x?.tabs)) continue;
      const tabs = (x.tabs as Record<string, unknown>[])
        .map((t) => ({ id: Number(t?.id), url: str(t?.url), title: str(t?.title) }))
        .filter((t) => Number.isInteger(t.id) && t.id > 0 && /^https?:\/\//i.test(t.url))
        .slice(0, MOST);
      if (!tabs.length) continue;
      const c = this.of(chat);
      c.tabs = tabs;
      c.active = tabs.find((t) => t.id === x.active)?.id ?? tabs[0].id;
      c.next = Math.max(Number(x.next) || 0, ...tabs.map((t) => t.id + 1));
      // numbers go on from there: an old one in the chat never means something else on a new page
      c.numbers.next = Number(x.numbers) || 0;
    }
  }

  /** Written a moment later: a page's address and title change several times as it loads. */
  save() {
    if (!this.#file || this.#saving) return;
    this.#saving = setTimeout(() => this.flush(), 500);
    this.#saving.unref?.();
  }

  /** Writes them now (quitting). */
  flush() {
    clearTimeout(this.#saving);
    this.#saving = undefined;
    if (!this.#file) return;
    const out: Record<string, unknown> = {};
    for (const [chat, c] of this.#chats) {
      const tabs = c.tabs.filter((t) => /^https?:\/\//i.test(t.url));
      if (tabs.length) out[chat] = { active: c.active, next: c.next, numbers: c.numbers.next, tabs };
    }
    try {
      writeFileSync(`${this.#file}.tmp`, JSON.stringify(out), { mode: 0o600 });
      renameSync(`${this.#file}.tmp`, this.#file);
    } catch (e) {
      console.error(e); // the tabs aren't worth failing for
    }
  }
}

/** A live page, for deciding which ones sleep. */
export interface Live {
  /** When it was last used: read, clicked, or on screen. */
  used: number;
  /** Not to be touched: on screen, loading, playing sound, or the model is at work with it. */
  busy: boolean;
}

/** The pages to put to sleep: those idle too long, then the least recently used past LIVE. Never a busy one. */
export function sleepers<T extends Live>(pages: T[], now: number, most = LIVE, idle = IDLE): T[] {
  const free = pages.filter((p) => !p.busy).sort((a, b) => b.used - a.used);
  return free.filter((p, i) => i >= most || now - p.used >= idle);
}
