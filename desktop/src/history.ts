// The chats, one JSON file each in <data>/chats/, plus index.json (id, title, updated, pinned) for the side
// list, in the order it shows them: the pinned ones first, then the rest, each group as the user arranged it
// (a new chat goes on top of the rest; writing in a chat doesn't move it). The same files as the Android app's
// History.kt, which reads and writes them field for field (`pinned` and the order in the index, `named` in a
// chat too): a chat can move between the two (and later sync) as it is. Written whole to a .tmp file
// then renamed, so a crash never leaves half a chat.

import { mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";

export type Role = "User" | "Assistant" | "Tool";

/** A tool the model called (Android's ToolCall): what it asked for and, once run, what happened. */
export interface ToolCallRecord {
  id: string;
  name: string;
  arguments: string;
  state: "Streaming" | "Waiting" | "Running" | "Confirm" | "Done" | "Declined" | "Failed";
  result: string;
  browser: boolean;
  page: string | null;
}

export interface Message {
  role: Role;
  content: string;
  reasoning: string;
  /** What to show instead of content (a message carrying a whole page shows only the question). */
  shown: string | null;
  error: string | null;
  /** llama-server's timings: [per second, cached, prompt, predicted]. */
  stats: [number, number, number, number] | null;
  /** Images, as data URLs. */
  images: string[];
  /** For a tool's result: the call it answers. */
  toolCallId: string | null;
  /** Sent by the app, not typed: not shown. */
  auto: boolean;
  toolCalls: ToolCallRecord[];
  /** An answer: the model that wrote it, and whether it ran in someone's cloud (src/cloud.ts); unknown in older chats. */
  model?: string;
  cloud?: boolean;
  /** A step's thinking, no longer sent back to the model: the context needed the room (src/context.ts). */
  forgot?: boolean;
}

/**
 * What a chat made by `llama-chat ask` keeps of its request (src/ask.ts). Android ignores it, and drops it when it
 * saves the chat: then it's a chat like the others.
 */
export interface Ask {
  /** Who asked: "Claude Code". */
  from: string;
  status: "queued" | "running" | "done" | "failed" | "cancelled" | "interrupted";
  model: string;
  /** The model's server (its address). */
  server: string;
  /** The effort asked for, or "". */
  effort: string;
  /** Its groups of tools. */
  tools: string[];
  started: number;
  ended: number | null;
  error: string | null;
  result?: { answer: string; sources: { title: string; url: string }[]; toolCalls: number };
  /** The user went on with it themself: no program reaches it any more. */
  taken?: boolean;
}

export interface Chat {
  id: string;
  /** Android's task (Chat, Ask, Share…): every desktop chat is "Chat" so far. */
  task: string;
  /** Its title: the one the model gave it, or the user's. */
  name: string | null;
  /** The user named it: the model's title never replaces theirs. */
  named?: boolean;
  mailed: boolean;
  /** The answer took many steps and waits for the user to let it go on (src/steps.ts). */
  paused?: boolean;
  /** Made by another program's request. */
  ask?: Ask;
  messages: Message[];
}

export interface ChatInfo {
  id: string;
  title: string;
  updated: number;
  /** In the Pinned group, at the top of the list. */
  pinned: boolean;
  /** Which program asked for it; absent for the user's own. */
  from?: string;
}

export function message(role: Role, content = "", more: Partial<Message> = {}): Message {
  return {
    role,
    content,
    reasoning: "",
    shown: null,
    error: null,
    stats: null,
    images: [],
    toolCallId: null,
    auto: false,
    toolCalls: [],
    ...more,
  };
}

/** The chat's title: its name, else the start of its first request. */
export function title(chat: Chat): string {
  if (chat.name) return chat.name;
  const first = chat.messages.find((m) => m.role === "User" && !m.auto);
  const text = (first?.shown ?? first?.content ?? "").replace(/\s+/g, " ").trim();
  return text.length > 60 ? `${text.slice(0, 59)}…` : text || "New chat";
}

/** A chat read from a file written by either app: missing fields get their defaults. */
function fromJson(j: Partial<Chat> & { id: string }): Chat {
  return {
    id: j.id,
    task: j.task ?? "Chat",
    name: j.name || null,
    named: Boolean(j.named),
    mailed: Boolean(j.mailed),
    paused: Boolean(j.paused),
    ...(j.ask && typeof j.ask === "object" ? { ask: j.ask } : {}),
    messages: (j.messages ?? []).map((m) =>
      message(m.role, m.content ?? "", { ...m, toolCalls: m.toolCalls ?? [] }),
    ),
  };
}

export class History {
  #dir: string;
  /** Newest first. */
  chats: ChatInfo[] = [];

  constructor(dir: string) {
    this.#dir = dir;
    mkdirSync(dir, { recursive: true });
    try {
      const list = JSON.parse(readFileSync(join(dir, "index.json"), "utf8")) as Partial<ChatInfo>[];
      // an index written by Android (no pins) or by hand: the pinned ones first, the order kept otherwise
      this.chats = list
        .filter((c): c is ChatInfo => typeof c.id === "string")
        .map((c) => ({
          id: c.id,
          title: String(c.title ?? ""),
          updated: Number(c.updated) || 0,
          pinned: c.pinned === true,
          ...(typeof c.from === "string" ? { from: c.from } : {}),
        }))
        .sort((a, b) => Number(b.pinned) - Number(a.pinned));
    } catch {
      /* no chats yet */
    }
  }

  load(id: string): Chat | null {
    if (!/^[\w-]+$/.test(id)) return null;
    try {
      return fromJson(JSON.parse(readFileSync(join(this.#dir, `${id}.json`), "utf8")) as Chat);
    } catch {
      return null;
    }
  }

  /** Saves the chat (once it has a request in it): a new one on top of the unpinned chats, one listed where it is. */
  save(chat: Chat) {
    if (!chat.messages.some((m) => m.role === "User")) return;
    this.#write(`${chat.id}.json`, JSON.stringify(chat));
    const at = this.chats.findIndex((c) => c.id === chat.id);
    const info = {
      id: chat.id,
      title: title(chat),
      updated: Date.now(),
      pinned: at >= 0 && this.chats[at].pinned,
      ...(chat.ask ? { from: chat.ask.from } : {}),
    };
    if (at >= 0) this.chats[at] = info;
    else this.chats.splice(this.#pinnedCount(), 0, info);
    this.#write("index.json", JSON.stringify(this.chats));
  }

  /**
   * Puts the chat in the Pinned group or the rest, before the chat `before` (null, or one in the other group:
   * at the group's end). Dragging, Pin/Unpin and Alt+Up/Down all come down to this.
   */
  move(id: string, pinned: boolean, before: string | null) {
    const chat = this.chats.find((c) => c.id === id);
    if (!chat || before === id) return;
    const rest = this.chats.filter((c) => c.id !== id);
    let at = before ? rest.findIndex((c) => c.id === before) : -1;
    if (at < 0 || rest[at].pinned !== pinned) at = pinned ? rest.filter((c) => c.pinned).length : rest.length;
    rest.splice(at, 0, { ...chat, pinned });
    this.chats = rest;
    this.#write("index.json", JSON.stringify(this.chats));
  }

  #pinnedCount() {
    return this.chats.filter((c) => c.pinned).length;
  }

  /**
   * The chats whose title or messages contain [query] (case ignored), in the list's order, each with the line
   * it was found in (the title's match: none). As Android's History.search.
   */
  search(query: string): (ChatInfo & { found: string })[] {
    const q = query.trim().toLowerCase();
    if (!q) return [];
    const out: (ChatInfo & { found: string })[] = [];
    for (const info of this.chats) {
      if (info.title.toLowerCase().includes(q)) {
        out.push({ ...info, found: "" });
        continue;
      }
      const chat = this.load(info.id);
      for (const m of chat?.messages ?? []) {
        if (m.auto || m.role === "Tool") continue;
        const text = m.shown ?? m.content;
        const at = text.toLowerCase().indexOf(q);
        if (at < 0) continue;
        // the words around it, on one line
        // a few words before it: the side list shows only the line's start
        const start = Math.max(0, text.lastIndexOf(" ", Math.max(0, at - 14)) + 1);
        // without Markdown's marks
        const line = text
          .slice(start, at + q.length + 60)
          .replace(/\*\*|__|`+|^#+ /gm, "")
          .replace(/\s+/g, " ")
          .trim();
        out.push({
          ...info,
          found: `${start > 0 ? "…" : ""}${line}${at + q.length + 60 < text.length ? "…" : ""}`,
        });
        break;
      }
    }
    return out;
  }

  delete(id: string) {
    this.chats = this.chats.filter((c) => c.id !== id);
    if (/^[\w-]+$/.test(id)) rmSync(join(this.#dir, `${id}.json`), { force: true });
    this.#write("index.json", JSON.stringify(this.chats));
  }

  #write(name: string, text: string) {
    const file = join(this.#dir, name);
    writeFileSync(`${file}.tmp`, text);
    renameSync(`${file}.tmp`, file);
  }
}
