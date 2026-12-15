// The chats, one JSON file each in <data>/chats/, plus index.json (id, title, updated; newest first) for the
// side list. The same files, field for field, as the Android app's History.kt: a chat can move between the
// two (and later sync) as it is. Written whole to a .tmp file then renamed, so a crash never leaves half a chat.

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
}

export interface Chat {
  id: string;
  /** Android's task (Chat, Ask, Share…): every desktop chat is "Chat" so far. */
  task: string;
  /** The title the model gave it, once it has one. */
  name: string | null;
  mailed: boolean;
  messages: Message[];
}

export interface ChatInfo {
  id: string;
  title: string;
  updated: number;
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
    mailed: Boolean(j.mailed),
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
      this.chats = JSON.parse(readFileSync(join(dir, "index.json"), "utf8")) as ChatInfo[];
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

  /** Saves the chat (once it has a request in it) and moves it to the top of the list. */
  save(chat: Chat) {
    if (!chat.messages.some((m) => m.role === "User")) return;
    this.#write(`${chat.id}.json`, JSON.stringify(chat));
    this.chats = [
      { id: chat.id, title: title(chat), updated: Date.now() },
      ...this.chats.filter((c) => c.id !== chat.id),
    ];
    this.#write("index.json", JSON.stringify(this.chats));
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
