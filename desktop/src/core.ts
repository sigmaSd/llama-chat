// Llama Chat's core on the desktop: the settings, the server's models, the chats and the answers being
// written. No Electron in here (node:* and web standards only): shell/electron/main.ts runs it in the main
// process and gives it what only the shell can do (the keyring, the theme); tools/dev.ts runs it on plain Node.
// The window reaches it through src/server.ts and hears of changes through onChange.

import { join } from "node:path";
import { type ApiMessage, type Endpoint, Gateway, GatewayError, type Model } from "./gateway.ts";
import { type Chat, type ChatInfo, History, message, type Message } from "./history.ts";
import {
  defaults,
  type Protect,
  readSettings,
  type Settings,
  type Theme,
  writeSettings,
} from "./settings.ts";

/** What the shell does for the core (absent in tests and the browser mode). */
export interface Shell {
  protect?: Protect;
  setTheme?: (theme: Theme) => void;
}

/** A mistake of the user's or the server's, shown in the window as it is (not a crash). */
export class UserError extends Error {}

/** What changed: the state (settings, models, the list of chats), or one chat. */
export type Change = { what: "state" } | { what: "chat"; id: string };

const SYSTEM = `You are a helpful assistant the user talks to from their computer. Answer directly and
concisely; give detail when asked for it. Use Markdown only where it helps (lists, code).`;

const NAMING = `You give chats short titles, like “Fajr times in Tunis” or “Fixing a leaking tap”: 2 to 6 words naming the topic, in the chat's language. Reply with the title only: no quotes, no full stop.`;

/** The system prompt as sent: the user's own instructions on top. */
export function systemPrompt(instructions: string): string {
  const own = instructions.trim();
  return (own ? `The user's own instructions:\n${own}\n\n` : "") + SYSTEM.replace(/\n/g, " ");
}

/** The chat as the server takes it: answers that failed before writing anything are left out. */
export function apiMessages(system: string, messages: Message[]): ApiMessage[] {
  const out: ApiMessage[] = [{ role: "system", content: system }];
  for (const m of messages) {
    if (m.role === "Tool") out.push({ role: "tool", tool_call_id: m.toolCallId ?? "", content: m.content });
    else if (m.role === "Assistant") {
      if (!m.content && !m.toolCalls.length) continue;
      out.push({ role: "assistant", content: m.content });
    } else if (m.images.length)
      out.push({
        role: "user",
        content: [
          ...m.images.map((url) => ({ type: "image_url" as const, image_url: { url } })),
          { type: "text" as const, text: m.content },
        ],
      });
    else out.push({ role: "user", content: m.content });
  }
  return out;
}

/** A title from the model's reply: its first line without markdown, labels or quotes; null if it's no title. */
export function cleanTitle(reply: string): string | null {
  const t = reply
    .replace(/[*`]|^#+\s*/g, "")
    .trim()
    .replace(/^title\s*:\s*/i, "")
    .replace(/^["“”.\s]+|["“”.\s]+$/g, "")
    .split("\n")[0]
    ?.slice(0, 60);
  if (!t || !/^[\p{L}\p{N}]/u.test(t) || /^(the )?(assistant|user|ai)\b/i.test(t)) return null;
  return t;
}

export class Core {
  appVersion = "dev";
  shell: Shell = {};
  settings: Settings = { ...defaults };
  models: Model[] = [];
  /** Why the models couldn't be listed (shown in the window), or null. */
  modelsError: string | null = null;
  history: History;

  #dir: string;
  #gateway = new Gateway();
  /** Chats in memory: the ones opened or answering. */
  #chats = new Map<string, Chat>();
  /** The answers being written, by chat: their stop. */
  #running = new Map<string, AbortController>();
  /** What an answer waits for before its first word ("Starting the model…"), by chat. */
  #status = new Map<string, string>();
  #listeners = new Set<(c: Change) => void>();
  #pending = new Map<string, ReturnType<typeof setTimeout>>();
  /** The settings' writes, one after the other (the key is encrypted on the way: a later write can't overtake). */
  #saving: Promise<void> = Promise.resolve();

  constructor(dir: string) {
    this.#dir = dir;
    this.history = new History(join(dir, "chats"));
  }

  async init() {
    this.settings = await readSettings(this.#settingsFile, this.shell.protect);
    this.shell.setTheme?.(this.settings.theme);
    void this.refreshModels();
  }

  get #settingsFile() {
    return join(this.#dir, "settings.json");
  }

  get #endpoint(): Endpoint {
    return { baseUrl: this.settings.baseUrl, apiKey: this.settings.apiKey };
  }

  /** Tells the window. A chat's notices are spaced 50 ms apart: one per word would flood it. */
  #notify(c: Change) {
    const key = c.what === "chat" ? c.id : "state";
    if (this.#pending.has(key)) return;
    this.#pending.set(
      key,
      setTimeout(() => {
        this.#pending.delete(key);
        for (const l of this.#listeners) l(c);
      }, 50),
    );
  }

  onChange(listener: (c: Change) => void): () => void {
    this.#listeners.add(listener);
    return () => this.#listeners.delete(listener);
  }

  /** What the window shows besides the chats themselves. The key never leaves the core: only whether there is one. */
  state() {
    const { apiKey, ...settings } = this.settings;
    return {
      version: this.appVersion,
      settings: { ...settings, hasKey: Boolean(apiKey) },
      models: this.models.filter((m) => m.kind !== "transcribe"),
      modelsError: this.modelsError,
      chats: this.history.chats satisfies ChatInfo[],
      running: [...this.#running.keys()],
    };
  }

  /** A chat as the window shows it, with whether it is answering and what it waits for. */
  chat(id: string) {
    const chat = this.#open(id);
    return { ...chat, running: this.#running.has(id), status: this.#status.get(id) ?? null };
  }

  #open(id: string): Chat {
    const chat = this.#chats.get(id) ?? this.history.load(id);
    if (!chat) throw new UserError("That chat is gone");
    this.#chats.set(id, chat);
    return chat;
  }

  #save(): Promise<void> {
    const s = this.settings;
    this.#saving = this.#saving
      .then(() => writeSettings(this.#settingsFile, s, this.shell.protect))
      .catch((e) => console.error(e));
    return this.#saving;
  }

  async setSettings(patch: Record<string, unknown>) {
    const s = { ...this.settings };
    const serverChanged = (k: "baseUrl" | "apiKey") => typeof patch[k] === "string" && patch[k] !== s[k];
    const refresh = serverChanged("baseUrl") || serverChanged("apiKey");
    for (const k of ["baseUrl", "apiKey", "model", "instructions"] as const)
      if (typeof patch[k] === "string") s[k] = (patch[k] as string).trim();
    if (patch.theme === "auto" || patch.theme === "light" || patch.theme === "dark") s.theme = patch.theme;
    this.settings = s;
    this.shell.setTheme?.(s.theme);
    this.#notify({ what: "state" });
    if (refresh) void this.refreshModels();
    await this.#save();
  }

  /** Thinking on or off for a model's next answers (remembered per model). */
  async setThinking(model: string, on: boolean) {
    const set = new Set(this.settings.thinking);
    if (on) set.add(model);
    else set.delete(model);
    this.settings = { ...this.settings, thinking: [...set] };
    this.#notify({ what: "state" });
    await this.#save();
  }

  async refreshModels() {
    if (!this.settings.baseUrl) {
      this.models = [];
      this.modelsError = null;
      return this.#notify({ what: "state" });
    }
    try {
      this.models = await this.#gateway.models(this.#endpoint, AbortSignal.timeout(15_000));
      this.modelsError = null;
    } catch (e) {
      this.models = [];
      this.modelsError = e instanceof Error ? e.message : String(e);
    }
    this.#notify({ what: "state" });
  }

  /** The model to use: the one picked, else the first running one (and remember it). */
  async #model(): Promise<string> {
    if (this.settings.model) return this.settings.model;
    if (!this.models.length) await this.refreshModels();
    if (this.modelsError) throw new GatewayError(this.modelsError);
    const chat = this.models.filter((m) => m.kind !== "transcribe");
    const m = (chat.find((x) => x.ready) ?? chat[0])?.id;
    if (!m) throw new GatewayError("The server lists no models");
    void this.setSettings({ model: m });
    return m;
  }

  /** Sends a request: into the chat [id], or a new chat. Returns the chat's id; the answer streams in. */
  send(id: string | null, text: string): { id: string } {
    const request = text.trim();
    if (!request) throw new UserError("Write something first");
    if (!this.settings.baseUrl) throw new UserError("Add your server's address in Settings first");
    const chat: Chat = id
      ? this.#open(id)
      : { id: crypto.randomUUID(), task: "Chat", name: null, mailed: false, messages: [] };
    if (this.#running.has(chat.id)) throw new UserError("Wait for the answer, or stop it");
    this.#chats.set(chat.id, chat);
    chat.messages.push(message("User", request));
    this.history.save(chat);
    this.#notify({ what: "state" });
    void this.#answer(chat);
    return { id: chat.id };
  }

  /** Writes the answer again: the last answer (and anything after the last request) goes. */
  retry(id: string) {
    const chat = this.#open(id);
    if (this.#running.has(id)) return;
    const last = chat.messages.findLastIndex((m) => m.role === "User");
    if (last < 0) return;
    chat.messages.splice(last + 1);
    void this.#answer(chat);
  }

  stop(id: string) {
    this.#running.get(id)?.abort();
  }

  deleteChat(id: string) {
    this.stop(id);
    this.#chats.delete(id);
    this.history.delete(id);
    this.#notify({ what: "state" });
  }

  async #answer(chat: Chat) {
    const stop = new AbortController();
    this.#running.set(chat.id, stop);
    const answer = message("Assistant");
    chat.messages.push(answer);
    this.#status.set(chat.id, "Waiting for the server…");
    this.#notify({ what: "chat", id: chat.id });
    this.#notify({ what: "state" });
    try {
      const model = await this.#model();
      if (!this.models.find((m) => m.id === model)?.ready)
        this.#status.set(chat.id, "Starting the model (the first answer can take a while)…");
      this.#notify({ what: "chat", id: chat.id });
      const messages = apiMessages(systemPrompt(this.settings.instructions), chat.messages.slice(0, -1));
      const thinking = this.settings.thinking.includes(model);
      for await (const e of this.#gateway.stream(
        this.#endpoint,
        { model, messages, thinking, conversation: chat.id },
        stop.signal,
      )) {
        if (e.type === "text") {
          this.#status.delete(chat.id);
          answer.reasoning += e.reasoning ?? "";
          answer.content += e.content ?? "";
        } else if (e.type === "stats") answer.stats = [e.perSecond, e.cached, e.prompt, e.predicted];
        this.#notify({ what: "chat", id: chat.id });
      }
    } catch (e) {
      // stopped by the user: what was written stays, no error
      if (!stop.signal.aborted) answer.error = e instanceof Error ? e.message : String(e);
    } finally {
      this.#running.delete(chat.id);
      this.#status.delete(chat.id);
      this.history.save(chat);
      this.#notify({ what: "chat", id: chat.id });
      this.#notify({ what: "state" });
    }
    if (!chat.name && answer.content && !answer.error) void this.#name(chat, answer.content);
  }

  /**
   * Names the chat with the model. The chat goes in as quoted material: given as a conversation, the model
   * judges the answer ("The assistant's response appears to be…") instead of naming the topic. As on Android.
   */
  async #name(chat: Chat, answer: string) {
    const first = chat.messages.find((m) => m.role === "User");
    if (!first) return;
    const request = (first.shown ?? first.content).slice(0, 600);
    const ask = `Title this chat.\n\n<request>\n${request}\n</request>\n\n<start of the answer>\n${answer.slice(0, 300)}\n</start of the answer>`;
    try {
      let reply = "";
      const model = await this.#model();
      const messages: ApiMessage[] = [
        { role: "system", content: NAMING },
        { role: "user", content: ask },
      ];
      for await (const e of this.#gateway.stream(
        this.#endpoint,
        { model, messages, thinking: false, oneShot: true },
        AbortSignal.timeout(60_000),
      ))
        if (e.type === "text") reply += e.content ?? "";
      const name = cleanTitle(reply);
      if (!name || !this.history.chats.some((c) => c.id === chat.id)) return;
      chat.name = name;
      this.history.save(chat);
      this.#notify({ what: "state" });
    } catch {
      /* no title: the start of the request stands in */
    }
  }

  /** Stops every answer being written (quitting). */
  stopAll() {
    for (const s of this.#running.values()) s.abort();
  }
}
