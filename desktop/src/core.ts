// Llama Chat's core on the desktop: the settings, the servers' models, the chats and the answers being
// written. No Electron in here (node:* and web standards only): shell/electron/main.ts runs it in the main
// process and gives it what only the shell can do (the keyring, the theme); tools/dev.ts runs it on plain Node.
// The window reaches it through src/server.ts and hears of changes through onChange.

import { join } from "node:path";
import { AGENTS_SERVER, type AgentsHost, agentsUrl } from "./agents.ts";
import { type Attached, isEmpty, nothing, request as withAttached } from "./attach.ts";
import { type ApiMessage, type Event as GatewayEvent, Gateway, GatewayError, type Model } from "./gateway.ts";
import { cloudOf } from "./cloud.ts";
import { budget, clearOld, contextFull, CUT_NOTE, cutResults } from "./context.ts";
import { ALONE, LAST_NOTE, NOT_RUN, PAUSE, Repeats } from "./steps.ts";
import { choiceFor, choices, requestFor } from "./thinking.ts";
import { type Chat, type ChatInfo, History, message, type Message, type ToolCallRecord } from "./history.ts";
import {
  defaults,
  type Protect,
  readSettings,
  type Server,
  serverName,
  type Settings,
  type Theme,
  writeSettings,
} from "./settings.ts";
import { Artifacts } from "./artifacts.ts";
import { Files, MAX as MAX_FILE } from "./files.ts";
import { next as nextRun, type Schedule, Schedules, title as scheduleTitle, whenText } from "./schedules.ts";
import {
  DIR as SKILLS_DIR,
  HOW as SKILLS_HOW,
  install as installSkill,
  list as listSkills,
  setManual,
  message as skillMessage,
  prompt as skillsPrompt,
} from "./skills.ts";
import { askNote, Asks, toolsOf } from "./ask.ts";
import { install as installAskSkill, installed as skillInstalled } from "./ask-skill.ts";
import type { Browser, BrowserPlace } from "./browser.ts";
import { definitions, run as runTool, TOOL_NOTE, type ToolEnv } from "./tools.ts";

/** What the shell does for the core (absent in tests and the browser mode). */
export interface Shell {
  protect?: Protect;
  setTheme?: (theme: Theme) => void;
  /** For the tools: the system clipboard, and a link opened in the user's browser. */
  copy?: (text: string) => void;
  openExternal?: (url: string) => void;
  /** The agents' gateway (src/agents.ts), where the shell can run it. */
  agents?: AgentsHost;
  /** The model's browser, a window out of sight (src/browser.ts, shell/electron/browser.ts). */
  browser?: Browser;
  /** Windows for the model's pages and the user's artifacts (shell/electron/pages.ts). */
  /** Brings the app's window up (opening it if it's closed), at this chat. */
  front?: (chat: string) => void;
  pages?: {
    open: (target: { path: string } | { artifact: string }) => void;
    check: (path: string) => Promise<string>;
  };
  /** A system notification (a scheduled task's answer, a reminder); clicking it opens [chat] if given. */
  notify?: (n: { title: string; body: string; chat?: string; urgent?: boolean }) => void;
  /** Restart into the update downloaded (shell/electron/updates.ts), when the user asks to. */
  installUpdate?: () => void;
}

/**
 * A newer version: downloaded and ready (the AppImage, Windows, macOS: "Restart to update"), or only out (a .rpm
 * or .deb: the user downloads it from its release page).
 */
export interface Update {
  version: string;
  ready: boolean;
  page: string;
}

/** A model as the picker lists it: on which server ([server], its address), shown as "id · [where]". */
export interface Listed extends Model {
  server: string;
  where: string;
}

/** A mistake of the user's or the server's, shown in the window as it is (not a crash). */
export class UserError extends Error {}

/** What changed: the state (settings, models, the list of chats), or one chat. */
export type Change =
  | { what: "state" }
  /** the Library's lists: files, skills, scheduled tasks, reminders */
  | { what: "library" }
  | { what: "chat"; id: string }
  /** show this chat (a notification was clicked) */
  | { what: "open"; id: string }
  /** the browser panel's state (GET /api/browser) */
  | { what: "browser" };

const SYSTEM = `You are a helpful assistant the user talks to from their computer. Answer directly and
concisely; give detail when asked for it. Use Markdown only where it helps (lists, code).`;

const NAMING = `You give chats short titles, like “Fajr times in Tunis” or “Fixing a leaking tap”: 2 to 6 words naming the topic, in the chat's language. Reply with the title only: no quotes, no full stop.`;

/**
 * The system prompt as sent: the user's own instructions on top, what the tools are for below, and the user's
 * skills at the end (null: the model doesn't get the user's files, so it isn't told of skills either). [note]:
 * what's said of the tools (another program's request has its own, src/ask.ts).
 */
export function systemPrompt(
  instructions: string,
  skills: string | null = null,
  note: string = TOOL_NOTE,
): string {
  const own = instructions.trim();
  const flat = (s: string) => s.replace(/\n/g, " ");
  return (
    (own ? `The user's own instructions:\n${own}\n\n` : "") +
    `${flat(SYSTEM)}\n\n${flat(note)}` +
    (skills === null ? "" : `\n\n${flat(SKILLS_HOW)}${skills ? `\n\n${skills}` : ""}`)
  );
}

/** "[Tue 15 Dec 2026, 13:05]": put before each request, so the system prompt stays the same (Android's too). */
export function stamp(now = new Date()): string {
  const day = now.toLocaleDateString("en-GB", {
    weekday: "short",
    day: "numeric",
    month: "short",
    year: "numeric",
  });
  const time = now.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit", hour12: false });
  return `[${day.replace(/,/g, "")}, ${time}]`;
}

/** The arguments as sent back: JSON, or {} when the model's were cut off (the server would refuse the chat). */
function sentArguments(call: ToolCallRecord): string {
  try {
    JSON.parse(call.arguments || "{}");
    return call.arguments || "{}";
  } catch {
    return "{}";
  }
}

/**
 * The chat as the server takes it: answers that failed before writing anything are left out. The steps [model] took
 * go with what it thought before them, in later answers too: taken out then, the server would read again all that
 * follows them.
 */
export function apiMessages(system: string, messages: Message[], model?: string): ApiMessage[] {
  const out: ApiMessage[] = [{ role: "system", content: system }];
  for (const m of messages) {
    if (m.role === "Tool") out.push({ role: "tool", tool_call_id: m.toolCallId ?? "", content: m.content });
    else if (m.role === "Assistant") {
      if (!m.content && !m.toolCalls.length) continue;
      out.push(
        m.toolCalls.length
          ? {
              role: "assistant",
              content: m.content,
              ...(m.reasoning && !m.forgot && model && m.model === model
                ? { reasoning_content: m.reasoning }
                : {}),
              tool_calls: m.toolCalls.map((c) => ({
                id: c.id,
                type: "function" as const,
                function: { name: c.name, arguments: sentArguments(c) },
              })),
            }
          : { role: "assistant", content: m.content },
      );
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

/**
 * After a stop: calls cut off while being written go (their half arguments would make the server refuse the
 * chat), the ones that never ran are Declined, and each call has its result, so the chat can go on.
 */
export function mend(chat: Chat) {
  for (let i = 0; i < chat.messages.length; i++) {
    const m = chat.messages[i];
    if (m.role !== "Assistant" || !m.toolCalls.length) continue;
    m.toolCalls = m.toolCalls.filter((c) => c.state !== "Streaming" && c.name);
    let end = i + 1;
    while (end < chat.messages.length && chat.messages[end].role === "Tool") end++;
    for (const c of m.toolCalls) {
      if (chat.messages.slice(i + 1, end).some((t) => t.toolCallId === c.id)) continue;
      if (c.state !== "Done" && c.state !== "Failed") c.state = "Declined";
      c.result ||= STOPPED;
      chat.messages.splice(end++, 0, message("Tool", c.result, { toolCallId: c.id }));
    }
  }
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

const STOPPED = "Stopped by the user.";

/** What it gives, or null as soon as the user presses Stop. */
function untilStopped<T>(work: Promise<T>, signal: AbortSignal): Promise<T | null> {
  return new Promise((done, fail) => {
    const stop = () => done(null);
    if (signal.aborted) return stop();
    signal.addEventListener("abort", stop, { once: true });
    work.then(done, fail).finally(() => signal.removeEventListener("abort", stop));
  });
}

export class Core {
  appVersion = "dev";
  shell: Shell = {};
  /** A newer version found by the shell, or null. */
  update: Update | null = null;
  settings: Settings = { ...defaults };
  /** Every server's models, in the servers' order. */
  models: Listed[] = [];
  /** Why some server's models couldn't be listed (shown in the window), or null. */
  modelsError: string | null = null;
  history: History;
  /** The model's storage (notes, data, pages, skills). */
  files: Files;
  /** Pages the user keeps (save_artifact). */
  artifacts: Artifacts;
  /** Scheduled tasks and reminders; their clock starts with init(). */
  schedules: Schedules;
  /** Other programs' requests (`llama-chat ask`). */
  asks: Asks;
  /** Chats a scheduled task or a program's request answers, with no one there: what asks the user is declined. */
  #unattended = new Set<string>();

  #dir: string;
  #gateway = new Gateway();
  /** Chats in memory: the ones opened or answering. */
  #chats = new Map<string, Chat>();
  /** Chats deleted while their answer still ran: its end mustn't write them back. */
  #deleted = new Set<string>();
  /** The chats whose answer is being written by the agents' gateway (Stop tells it). */
  #onAgents = new Set<string>();
  /** The chats whose answer has used the browser so far (their row says so). */
  #browsing = new Set<string>();
  /** The answers being written, by chat: their stop. */
  #running = new Map<string, AbortController>();
  /** Calls waiting for the user's OK, by "<chat>/<call id>": their answer. */
  #asking = new Map<string, (yes: boolean) => void>();
  /** What an answer waits for before its first word ("Starting the model…"), by chat. */
  #status = new Map<string, string>();
  #listeners = new Set<(c: Change) => void>();
  #pending = new Map<string, ReturnType<typeof setTimeout>>();
  /** The servers were asked for their models, and answered or not. */
  #listedOnce = false;
  /** Which listing is the latest: an older one finishing late (the servers changed meanwhile) is dropped. */
  #listing = 0;
  /** The settings' writes, one after the other (the key is encrypted on the way: a later write can't overtake). */
  #saving: Promise<void> = Promise.resolve();

  constructor(dir: string) {
    this.#dir = dir;
    this.history = new History(join(dir, "chats"));
    this.files = new Files(join(dir, "files"));
    this.files.onChange(() => this.#notify({ what: "library" }));
    this.artifacts = new Artifacts(join(dir, "artifacts"), this.files, () =>
      this.#notify({ what: "library" }),
    );
    this.schedules = new Schedules(join(dir, "schedules.json"), {
      run: (s) => this.#runTask(s),
      remind: (r) => this.shell.notify?.({ title: r.group || "Reminder", body: r.text, urgent: r.alarm }),
      changed: () => this.#notify({ what: "library" }),
    });
    this.asks = new Asks({
      settings: () => this.settings,
      models: () => this.#allListed(),
      usual: () => this.askModel(),
      missing: () => this.missing(),
      cloud: (m) => Boolean(cloudOf(m)),
      effort: (m, effort) => {
        const offered = choices(m).filter(Boolean);
        if (offered.includes(effort) || (effort === "none" && offered.includes("off"))) return null;
        return offered.length
          ? `${m.id} takes these efforts: ${offered.join(", ")}`
          : `${m.id} has no efforts to choose from: leave --effort out`;
      },
      usualEffort: (m) => {
        const { askModel, askServer, askEffort } = this.settings;
        // chosen for that model; it may have stopped offering it
        return m.id === askModel && m.server === askServer && choices(m).includes(askEffort) ? askEffort : "";
      },
      list: () => this.history.chats,
      load: (id) => this.#chats.get(id) ?? this.history.load(id),
      put: (old, prompt, ask) => {
        const chat = old ?? { id: this.#newId(), task: "Chat", name: null, mailed: false, messages: [] };
        chat.ask = ask;
        // the shown text is the prompt: no "/skill" here, that's the user's
        chat.messages.push(message("User", `${stamp()}\n${prompt}`, { shown: prompt }));
        this.#chats.set(chat.id, chat);
        this.#keep(chat);
        this.#notify({ what: "state" });
        return chat;
      },
      answer: async (chat) => {
        this.#unattended.add(chat.id);
        try {
          return await this.#answer(chat);
        } finally {
          this.#unattended.delete(chat.id);
        }
      },
      stop: (id) => this.stop(id),
      changed: (chat) => {
        // deleted meanwhile: not written back
        if (this.history.chats.some((c) => c.id === chat.id)) this.#keep(chat);
        this.#notify({ what: "chat", id: chat.id });
        this.#notify({ what: "state" });
      },
      show: (id) => this.shell.front?.(id),
    });
  }

  /** A chat's id whose start no other has: `llama-chat ask` calls it by that (src/ask.ts shortId). */
  #newId(): string {
    for (;;) {
      const id = crypto.randomUUID();
      if (!this.history.chats.some((c) => c.id.startsWith(id.slice(0, 8)))) return id;
    }
  }

  /**
   * The models once they're all listed: after a start, the agents take a while to list theirs (up to 45 s here),
   * and a name could mean another model meanwhile.
   */
  async #allListed(): Promise<Listed[]> {
    const end = Date.now() + 45_000;
    const coming = () => {
      if (!this.#listedOnce) return true;
      const host = this.shell.agents;
      if (!this.settings.agents || !host) return false;
      const { state, agents } = host.status();
      if (state === "failed") return false;
      if (state !== "on") return true;
      return agents.some((a) => a.ready) && !this.models.some((m) => m.where === AGENTS_SERVER);
    };
    while (coming() && Date.now() < end) await new Promise((r) => setTimeout(r, 100));
    return this.models;
  }

  /** The models, all listed, and the one a program's request gets when it names none. */
  listedModels() {
    return this.#allListed();
  }

  askModel(): Listed | null {
    const { askModel, askServer, model, server } = this.settings;
    const at = (id: string, address: string) =>
      id ? this.models.find((m) => m.id === id && m.server === address) : undefined;
    const chat = this.models.filter((m) => m.kind !== "transcribe");
    return at(askModel, askServer) ?? at(model, server) ?? chat.find((m) => m.ready) ?? chat[0] ?? null;
  }

  /** Why some models aren't listed: what the servers, or the agents, said. */
  missing(): string {
    const agents = this.settings.agents ? this.shell.agents?.status().error : null;
    return [this.modelsError, agents].filter(Boolean).join("\n");
  }

  /** What a chat's answer waits for ("Starting the model…"), if anything. */
  statusOf(id: string): string | null {
    return this.#status.get(id) ?? null;
  }

  /** Something is being answered: the app stays until it's done, even with no window. */
  get busy(): boolean {
    return this.#running.size > 0 || this.asks.busy || this.schedules.running.size > 0;
  }

  async init() {
    this.settings = await readSettings(this.#settingsFile, this.shell.protect);
    this.shell.setTheme?.(this.settings.theme);
    const agents = this.shell.agents;
    // the gateway's models come and go with it: listed again each time it starts or stops, and each time an
    // agent becomes ready or not (the adapters downloaded while it runs)
    let seen = "";
    agents?.onChange(() => {
      const now = agents.status();
      const key = JSON.stringify([
        now.state === "on" ? now.port : null,
        now.adapters.installed,
        now.agents.filter((a) => a.ready).map((a) => a.id),
        now.listed,
      ]);
      if (key !== seen) {
        seen = key;
        void this.refreshModels();
      }
      this.#notify({ what: "state" });
    });
    void this.refreshModels();
    if (this.settings.agents) void this.#startAgents();
    this.schedules.start();
    // chats deleted while the app was closed (moved away, say) leave their tabs behind
    const listed = new Set(this.history.chats.map((c) => c.id));
    for (const id of this.shell.browser?.chats?.() ?? [])
      if (id && !listed.has(id)) this.shell.browser?.forget?.(id);
  }

  /**
   * A scheduled task's run, as on Android: a new chat with the request, answered with the tools (what needs the
   * user's OK is declined: no one is there), then a notification that opens the chat.
   */
  async #runTask(s: Schedule) {
    const chat: Chat = {
      id: crypto.randomUUID(),
      task: "Chat",
      name: `⏰ ${scheduleTitle(s)}`,
      mailed: false,
      messages: [message("User", `${stamp()}\n${s.prompt}`, { shown: s.prompt })],
    };
    this.#chats.set(chat.id, chat);
    this.#unattended.add(chat.id);
    this.#keep(chat);
    this.#notify({ what: "state" });
    try {
      await this.#answer(chat);
    } finally {
      this.#unattended.delete(chat.id);
    }
    const answer = chat.messages.findLast((m) => m.role === "Assistant");
    const text = answer?.error ? `Couldn't run: ${answer.error}` : answer?.content.trim() || "No answer.";
    this.shell.notify?.({ title: scheduleTitle(s), body: text.slice(0, 400), chat: chat.id });
  }

  /**
   * A call from a page's `window.llamachat` (src/pages.ts): its files, ask (the picked model answers for it,
   * without thinking), tool (a tool that needs no one's OK) and notify. [from]: the artifact's name, if one.
   */
  async pageCall(op: string, b: Record<string, unknown>, from?: string): Promise<unknown> {
    const str = (k: string) => (typeof b[k] === "string" ? (b[k] as string) : "");
    switch (op) {
      case "read":
        return this.files.text(str("path"));
      case "write":
        this.files.write(str("path"), str("text"));
        return true;
      case "list":
        return JSON.stringify(this.files.all());
      case "remove":
        return this.files.delete(str("path"));
      case "notify":
        this.shell.notify?.({ title: str("title") || from || "Llama Chat", body: str("text") });
        return true;
      case "ask": {
        const { model, server } = await this.#model();
        const messages: ApiMessage[] = [
          ...(str("system") ? [{ role: "system" as const, content: str("system") }] : []),
          { role: "user", content: str("prompt") },
        ];
        let reply = "";
        for await (const e of this.#gateway.stream(
          server,
          { model, messages, thinking: false, oneShot: true },
          AbortSignal.timeout(180_000),
        ))
          if (e.type === "text") reply += e.content ?? "";
        return reply.trim();
      }
      case "tool": {
        const call: ToolCallRecord = {
          id: "page",
          name: str("name"),
          arguments: str("arguments") || "{}",
          state: "Running",
          result: "",
          browser: false,
          page: null,
        };
        const result = await runTool(call, {
          searxng: this.settings.searxng,
          copy: this.shell.copy,
          confirm: async () => false,
          files: this.files,
          schedules: this.schedules,
          artifacts: this.artifacts,
          unattended: true,
        });
        if (call.state !== "Done")
          throw new Error(
            call.state === "Declined" ? `${call.name} needs the user's OK: not from a page` : result,
          );
        return result;
      }
      default:
        throw new Error(`no such call: ${op}`);
    }
  }

  /** The Library's Pages tab: the artifacts. */
  artifactsState() {
    return this.artifacts.list.map((a) => ({ ...a, versions: this.artifacts.versions(a) }));
  }

  /** A browser step's View page, or the top bar's button: the chat's browser panel ("" the new chat's), at [url]. */
  showBrowser(chat: string, url?: string) {
    this.#browser().of(chat).show(url);
  }

  /** The window shows this chat ("" the new one): the browser panel is that chat's. */
  browserView(chat: string) {
    this.shell.browser?.view?.(chat);
  }

  /** The browser panel as the window draws it; null where there's no browser (the browser mode). */
  browserState() {
    return this.shell.browser?.state?.() ?? null;
  }

  /** The browser panel's buttons and address bar, and where the window has room for its page. */
  browserDo(what: "close" | "back" | "forward" | "reload" | "external" | "newTab") {
    this.#browser()[what]?.();
  }

  browserTab(what: "pickTab" | "closeTab", tab: number) {
    this.#browser()[what]?.(tab);
  }

  browserGo(input: string) {
    this.#browser().go?.(input);
  }

  browserPlace(at: BrowserPlace) {
    this.#browser().place?.(at);
  }

  /** The shell's browser moved, loaded or closed: the window redraws its panel. */
  browserChanged() {
    this.#notify({ what: "browser" });
  }

  #browser(): Browser {
    if (!this.shell.browser) throw new UserError("There's no browser here");
    return this.shell.browser;
  }

  /** An answer is being written in the chat. */
  answering(id: string): boolean {
    return this.#running.has(id);
  }

  /** Opens an artifact, or a page of the files, in a window of its own. */
  openPage(target: { path: string } | { artifact: string }) {
    if (!this.shell.pages) throw new UserError("Pages open only in the desktop app");
    this.shell.pages.open(target);
  }

  /** Writes down what the user said (a WAV from the window's microphone) with a server's speech-to-text model. */
  async transcribe(wav: Uint8Array): Promise<string> {
    const m = this.models.find((x) => x.kind === "transcribe");
    if (!m)
      throw new UserError(
        "No server lists a speech-to-text model (llamatop's gateway does, with one set up)",
      );
    const server = this.#servers().find((s) => s.baseUrl === m.server);
    if (!server) throw new UserError("The speech-to-text model's server is gone");
    try {
      return await this.#gateway.transcribe(server, wav, m.id, "", AbortSignal.timeout(120_000));
    } catch (e) {
      throw new UserError(`Couldn't write it down: ${e instanceof Error ? e.message : String(e)}`);
    }
  }

  /** Shows a chat in the window (its notification was clicked). */
  show(id: string) {
    this.#notify({ what: "open", id });
  }

  /** The Library's Scheduled tab: the tasks (with when, and whether running) and the reminders. */
  schedulesState() {
    const sc = this.schedules;
    return {
      tasks: sc.list
        .filter((s) => !s.artifact)
        .map((s) => ({
          ...s,
          when: whenText(s),
          title: scheduleTitle(s),
          next: s.enabled ? nextRun(s).getTime() : null,
          running: sc.running.has(s.id),
        })),
      reminders: sc.reminders,
    };
  }

  /** The servers asked for models: the user's, then the agents' gateway while it runs. */
  #servers(): Server[] {
    const servers = [...this.settings.servers];
    const a = this.shell.agents?.status();
    if (a?.state === "on" && a.port) {
      const baseUrl = agentsUrl(a.port);
      if (!servers.some((s) => s.baseUrl === baseUrl))
        servers.push({ name: AGENTS_SERVER, baseUrl, apiKey: "" });
    }
    return servers;
  }

  #startAgents() {
    return this.shell.agents?.start({ tailnet: this.settings.agentsTailnet }).catch(() => {
      /* the status says what went wrong */
    });
  }

  /** The agents on or off, shared on the tailnet or not (Settings). */
  async setAgents(patch: Record<string, unknown>) {
    const host = this.shell.agents;
    if (!host) throw new UserError("The agents run only in the desktop app");
    const was = this.settings;
    const on = typeof patch.on === "boolean" ? patch.on : was.agents;
    const tailnet = typeof patch.tailnet === "boolean" ? patch.tailnet : was.agentsTailnet;
    this.settings = { ...was, agents: on, agentsTailnet: tailnet };
    this.#notify({ what: "state" });
    await this.#save();
    if (!on) await host.stop();
    else if (!was.agents || tailnet !== was.agentsTailnet || host.status().state !== "on")
      await this.#startAgents();
  }

  /**
   * Downloads the agents' adapters, then starts the gateway if it's on and not running (it failed without them).
   * One already running takes the new agents itself (the shell's setAgents), and says so in its status' `listed`.
   */
  async installAdapters() {
    const host = this.shell.agents;
    if (!host) throw new UserError("The agents run only in the desktop app");
    await host.installAdapters();
    if (this.settings.agents && host.status().state !== "on") {
      await host.stop();
      await this.#startAgents();
    }
  }

  get #settingsFile() {
    return join(this.#dir, "settings.json");
  }

  /** Tells the window. A chat's notices are spaced 50 ms apart: one per word would flood it. */
  #notify(c: Change) {
    const key = c.what === "chat" ? c.id : c.what;
    if (this.#pending.has(key)) return;
    this.#pending.set(
      key,
      setTimeout(() => {
        this.#pending.delete(key);
        for (const l of this.#listeners) l(c);
      }, 50),
    );
  }

  /** The shell found a newer version (downloaded, or out): the window offers it. */
  setUpdate(update: Update) {
    this.update = update;
    this.#notify({ what: "state" });
  }

  /** "Restart to update", or for a .rpm or .deb its release page in the browser. */
  takeUpdate() {
    const u = this.update;
    if (!u) return;
    if (u.ready) this.shell.installUpdate?.();
    else this.shell.openExternal?.(u.page);
  }

  onChange(listener: (c: Change) => void): () => void {
    this.#listeners.add(listener);
    return () => this.#listeners.delete(listener);
  }

  /** What the window shows besides the chats themselves. Keys never leave the core: only whether there is one. */
  state() {
    const servers = this.settings.servers.map(({ apiKey, ...s }) => ({ ...s, hasKey: Boolean(apiKey) }));
    return {
      version: this.appVersion,
      update: this.update,
      settings: { ...this.settings, servers },
      // each with whose cloud it runs in ("" on the user's own computers)
      models: this.models.filter((m) => m.kind !== "transcribe").map((m) => ({ ...m, cloud: cloudOf(m) })),
      modelsError: this.modelsError,
      chats: this.history.chats satisfies ChatInfo[],
      running: [...this.#running.keys()],
      browsing: [...this.#browsing],
      /** the skill that tells other AIs of `llama-chat ask` is installed */
      askSkill: skillInstalled(),
      /** null where the agents can't run (the browser mode) */
      agents: this.shell.agents?.status() ?? null,
      /** a server lists a speech-to-text model: the composer's microphone works */
      voice: this.models.some((m) => m.kind === "transcribe"),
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

  /** The model picked (`model`, with `server`: its server's address), the instructions, the theme. */
  async setSettings(patch: Record<string, unknown>) {
    const s = { ...this.settings };
    for (const k of ["model", "server", "instructions", "searxng"] as const)
      if (typeof patch[k] === "string") s[k] = (patch[k] as string).trim();
    if (patch.theme === "auto" || patch.theme === "light" || patch.theme === "dark") s.theme = patch.theme;
    for (const k of ["askModel", "askServer", "askEffort"] as const)
      if (typeof patch[k] === "string") s[k] = (patch[k] as string).trim();
    // the effort was the other model's
    const other = s.askModel !== this.settings.askModel || s.askServer !== this.settings.askServer;
    if (other && typeof patch.askEffort !== "string") s.askEffort = "";
    for (const k of ["cloudFiles", "ask", "askFiles"] as const)
      if (typeof patch[k] === "boolean") s[k] = patch[k] as boolean;
    this.settings = s;
    this.shell.setTheme?.(s.theme);
    this.#notify({ what: "state" });
    await this.#save();
  }

  /**
   * Adds a server, or changes the one at [was] (its old address) or at the same address. A key left out
   * keeps the one saved; a name left empty is the host's. Its models are listed again.
   */
  async saveServer(b: Record<string, unknown>) {
    const str = (v: unknown) => (typeof v === "string" ? v.trim() : "");
    const baseUrl = str(b.baseUrl).replace(/\/+$/, "");
    if (!/^https?:\/\/[^/]/i.test(baseUrl))
      throw new UserError("The address starts with http:// or https://, like http://my-pc:9931/v1");
    const was = str(b.was) || baseUrl;
    const servers = [...this.settings.servers];
    const at = servers.findIndex((x) => x.baseUrl === was);
    const old = at >= 0 ? servers[at] : undefined;
    if (servers.some((x, i) => i !== at && x.baseUrl === baseUrl))
      throw new UserError("That server is already in the list");
    const server: Server = {
      name: str(b.name) || (old && old.baseUrl === baseUrl ? old.name : serverName(baseUrl)),
      baseUrl,
      apiKey: typeof b.apiKey === "string" ? b.apiKey.trim() : (old?.apiKey ?? ""),
    };
    if (at >= 0) servers[at] = server;
    else servers.push(server);
    // the picked model stays on its server when the address changes
    const picked = this.settings.server === was ? baseUrl : this.settings.server;
    this.settings = { ...this.settings, servers, server: picked };
    this.#notify({ what: "state" });
    void this.refreshModels();
    await this.#save();
  }

  /** Takes a server out of the list; its models go, and the model picked if it was one of them. */
  async removeServer(baseUrl: string) {
    const servers = this.settings.servers.filter((x) => x.baseUrl !== baseUrl);
    const gone = this.settings.server === baseUrl;
    this.settings = {
      ...this.settings,
      servers,
      ...(gone ? { model: "", server: "" } : {}),
    };
    this.models = this.models.filter((m) => m.server !== baseUrl);
    this.#notify({ what: "state" });
    void this.refreshModels();
    await this.#save();
  }

  /** How a model thinks in its next answers: "" (Default, or On), a level, or "off"; remembered per model. */
  async setEffort(model: string, effort: string) {
    // kept even when "": the Thinking switch that came before (settings.thinking) no longer speaks for it
    const efforts = { ...this.settings.efforts, [model]: effort };
    this.settings = { ...this.settings, efforts };
    this.#notify({ what: "state" });
    await this.#save();
  }

  /** Lists every server's models, all at once: one that can't be reached leaves the others' models listed. */
  async refreshModels() {
    const listing = ++this.#listing;
    const servers = this.#servers();
    const lists = await Promise.allSettled(
      // (the agents' gateway, on its first start, waits up to 15 s for the agents to list their models)
      servers.map((s) => this.#gateway.models(s, AbortSignal.timeout(20_000))),
    );
    if (listing !== this.#listing) return;
    const errors: string[] = [];
    this.models = lists.flatMap((r, i) => {
      const { baseUrl, name } = servers[i];
      if (r.status === "fulfilled") return r.value.map((m) => ({ ...m, server: baseUrl, where: name }));
      const why = r.reason instanceof Error ? r.reason.message : String(r.reason);
      errors.push(servers.length > 1 ? `${name}: ${why}` : why);
      return [];
    });
    this.modelsError = errors.length ? errors.join("\n") : null;
    this.#listedOnce = true;
    this.#notify({ what: "state" });
  }

  /** The server a model is on: the one picked with it, else the first that lists it, else the first. */
  #serverOf(model: string, address: string): Server {
    const servers = this.#servers();
    const listed = this.models.find((m) => m.id === model)?.server;
    const server =
      servers.find((s) => s.baseUrl === address) ?? servers.find((s) => s.baseUrl === listed) ?? servers[0];
    if (!server) throw new GatewayError("No server yet: add one in Settings");
    return server;
  }

  /** The model to use and its server: the one picked, else the first running one (and remember it). */
  async #model(): Promise<{ model: string; server: Server }> {
    const { model, server } = this.settings;
    if (model) return { model, server: this.#serverOf(model, server) };
    if (!this.models.length) await this.refreshModels();
    const chat = this.models.filter((m) => m.kind !== "transcribe");
    const m = chat.find((x) => x.ready) ?? chat[0];
    if (!m) throw new GatewayError(this.modelsError ?? "The servers list no models");
    void this.setSettings({ model: m.id, server: m.server });
    return { model: m.id, server: this.#serverOf(m.id, m.server) };
  }

  /**
   * Sends a request: into the chat [id], or a new chat. Returns the chat's id; the answer streams in. [from]:
   * the index of one of the user's requests, edited: it and all that came after it go, and this takes its place.
   */
  send(id: string | null, text: string, attached: Attached = nothing(), from?: number): { id: string } {
    if (!text.trim() && isEmpty(attached)) throw new UserError("Write something first");
    if (!this.#servers().length)
      throw new UserError(
        this.shell.agents
          ? "Add a server in Settings first, or turn on the agents"
          : "Add a server in Settings first",
      );
    const chat: Chat = id
      ? this.#open(id)
      : { id: crypto.randomUUID(), task: "Chat", name: null, mailed: false, messages: [] };
    if (this.#running.has(chat.id)) throw new UserError("Wait for the answer, or stop it");
    if (from !== undefined) {
      const old = chat.messages[from];
      if (!old || old.role !== "User" || old.auto) throw new UserError("That message is gone");
      chat.messages.splice(from);
    }
    // what the user had open in the new chat's browser is this chat's from now on
    if (!id) this.shell.browser?.adopt?.(chat.id);
    this.shell.browser?.turn?.(chat.id);
    // another program's request the user goes on with is theirs now
    this.asks.taken(chat);
    this.#chats.set(chat.id, chat);
    // the chat shows what was typed; the model also reads when (stamp) and the files' text
    const m = withAttached(text, attached);
    // "/name": the user runs a skill, and the model reads it whole
    const skill = skillMessage(this.files, m.content);
    chat.messages.push(
      message("User", `${stamp()}\n${skill ?? m.content}`, { images: m.images, shown: m.shown ?? m.content }),
    );
    this.#keep(chat);
    this.#notify({ what: "state" });
    void this.#answer(chat);
    return { id: chat.id };
  }

  /** The Files sheet: the model's files (skills' apart), its skills, and a file's text when asked. */
  filesState() {
    return {
      files: this.files.all().filter((f) => !f.path.startsWith(`${SKILLS_DIR}/`)),
      skills: listSkills(this.files),
    };
  }

  readFile(path: string): { path: string; text: string | null; size: number } {
    const clean = this.files.clean(path);
    const f = this.files.all().find((x) => x.path === clean);
    if (!f) throw new UserError(`There is no file ${clean}`);
    const text = f.size > MAX_FILE ? null : this.files.text(clean);
    // not text (a NUL byte): shown as such
    return { path: clean, text: text?.includes("\0") ? null : text, size: f.size };
  }

  deleteFile(path: string) {
    this.files.delete(path);
  }

  /** A skill the user added from a file (.zip or SKILL.md), as base64. */
  installSkill(base64: string) {
    try {
      return installSkill(this.files, { bytes: Buffer.from(base64, "base64") });
    } catch (e) {
      throw new UserError(`Couldn't add the skill: ${e instanceof Error ? e.message : String(e)}`);
    }
  }

  /** The model may start the skill by itself, or only the user (/name). */
  setSkillManual(name: string, manual: boolean) {
    const s = listSkills(this.files).find((x) => x.name === name);
    if (!s) throw new UserError(`There is no skill ${name}`);
    setManual(this.files, s, manual);
  }

  /** Writes the answer again: the last answer (and anything after the last request) goes. */
  retry(id: string) {
    const chat = this.#open(id);
    if (this.#running.has(id)) return;
    const last = chat.messages.findLastIndex((m) => m.role === "User" && !m.auto);
    if (last < 0) return;
    chat.messages.splice(last + 1);
    if (chat.ask && !chat.ask.taken) return this.asks.again(chat);
    void this.#answer(chat);
  }

  /** Takes the answer that paused (Chat.paused) up again where it was, its tools with it. */
  goOn(id: string) {
    const chat = this.#open(id);
    if (chat.paused && !this.#running.has(id)) void this.#answer(chat);
  }

  stop(id: string) {
    this.#running.get(id)?.abort();
    // the agent may be holding a turn open for the tools' results: the gateway ends it now
    if (this.#onAgents.delete(id)) void this.shell.agents?.cancel(id).catch(() => {});
  }

  /** The user's answer to a call waiting for an OK (its card's Allow or Decline). */
  decide(id: string, call: string, yes: boolean) {
    this.#asking.get(`${id}/${call}`)?.(yes);
  }

  /** The user's name for the chat; the model's title never replaces it. */
  renameChat(id: string, name: string) {
    const clean = name.replace(/\s+/g, " ").trim().slice(0, 120);
    if (!clean) throw new UserError("Give the chat a name");
    if (!this.history.chats.some((c) => c.id === id)) throw new UserError("That chat is gone");
    const chat = this.#open(id);
    chat.name = clean;
    chat.named = true;
    this.history.save(chat);
    this.#notify({ what: "state" });
  }

  /** Pins, unpins or reorders a chat: into the Pinned group or the rest, before `before` (null: at its end). */
  moveChat(id: string, pinned: boolean, before: string | null) {
    this.history.move(id, pinned, before);
    this.#notify({ what: "state" });
  }

  deleteChat(id: string) {
    if (this.#running.has(id)) this.#deleted.add(id);
    this.stop(id);
    this.asks.forget(id);
    this.#chats.delete(id);
    this.history.delete(id);
    this.shell.browser?.forget?.(id);
    this.#notify({ what: "state" });
  }

  /**
   * Streams an answer; when it calls tools, runs them (a link opened once the user allows it) and streams
   * the next answer with their results, until one calls none. As on Android (Conversation.answer). Another
   * program's request has a model and tools of its own (chat.ask). True when it was stopped.
   */
  async #answer(chat: Chat): Promise<boolean> {
    const ask = chat.ask && !chat.ask.taken ? chat.ask : null;
    const stop = new AbortController();
    this.#running.set(chat.id, stop);
    chat.paused = false;
    let answer = message("Assistant");
    chat.messages.push(answer);
    this.#status.set(chat.id, "Waiting for the server…");
    this.#notify({ what: "chat", id: chat.id });
    this.#notify({ what: "state" });
    // the model and server stay the same for the whole answer and its title, whatever is picked meanwhile
    let picked: { model: string; server: Server } | null = null;
    try {
      picked = ask
        ? { model: ask.model, server: this.#serverOf(ask.model, ask.server) }
        : await this.#model();
      const { model, server } = picked;
      const listed = this.models.find((m) => m.id === model && m.server === server.baseUrl);
      const cloud = Boolean(cloudOf(listed ?? { id: model, server: server.baseUrl }));
      // the user's files and skills: for their own computers' models, and the cloud's when they allow it
      const lets = !cloud || this.settings.cloudFiles;
      const allow = ask ? toolsOf(ask.tools, lets) : undefined;
      const own = allow ? allow.has("read_file") : lets;
      const offered = definitions(lets).filter((d) => !allow || allow.has(d.function.name));
      answer.model = model;
      answer.cloud = cloud;
      if (server.name === AGENTS_SERVER && !this.settings.servers.includes(server))
        this.#onAgents.add(chat.id);
      if (!this.models.find((m) => m.id === model && m.server === server.baseUrl)?.ready)
        this.#status.set(chat.id, "Starting the model (the first answer can take a while)…");
      this.#notify({ what: "chat", id: chat.id });
      const { thinking, effort } = requestFor(
        listed ?? { id: model },
        choiceFor(
          listed ?? { id: model },
          ask?.effort || this.settings.efforts[model],
          this.settings.thinking,
        ),
      );
      // the model's context: as listed, else as the server said when it refused a request
      let size = listed?.context || 0;
      // the server said the context is full: results cut, one last answer without tools
      let cut = false;
      // asked again after the cut, into a fresh answer: the round doesn't count
      let again = false;
      const alone = this.#unattended.has(chat.id);
      const repeats = new Repeats();
      for (let round = 0; ; round++) {
        // with nobody to ask, the last step has no tools, so a long search still ends in an answer
        const last = cut || (alone && round === ALONE - 1);
        if (round > 0 && !cut) clearOld(chat.messages, size);
        if (round > 0 && !again) {
          if (last && !cut) chat.messages.push(message("User", LAST_NOTE, { auto: true }));
          answer = message("Assistant", "", { model, cloud });
          chat.messages.push(answer);
          this.#keep(chat);
        }
        again = false;
        const system = systemPrompt(
          this.settings.instructions,
          own ? (skillsPrompt(this.files) ?? "") : null,
          ask && allow ? askNote(ask.from, allow) : undefined,
        );
        const messages = apiMessages(system, chat.messages.slice(0, -1), model);
        const stream = this.#gateway.stream(
          server,
          {
            model,
            messages,
            thinking,
            effort,
            conversation: chat.id,
            tools: last || !offered.length ? undefined : offered,
          },
          stop.signal,
        );
        try {
          await this.#read(stream, chat, answer, round);
        } catch (e) {
          const full = contextFull(e instanceof Error ? e.message : String(e));
          if (cut || !full.full || answer.content || answer.toolCalls.length) throw e;
          // the server says it's full: keep the start of each result and ask for the answer
          size = full.size ?? size;
          chat.messages.pop();
          cutResults(chat.messages);
          chat.messages.push(message("User", CUT_NOTE, { auto: true }));
          answer = message("Assistant", "", { model, cloud });
          chat.messages.push(answer);
          this.#notify({ what: "chat", id: chat.id });
          cut = true;
          again = true;
          round--;
          continue;
        }
        // Qwen answers start with a blank line after thinking
        answer.content = answer.content.trim();
        if (!answer.toolCalls.length) break;
        if (last) {
          // asked to answer without tools, it called some anyway: they don't run, and the answer ends here
          for (const c of answer.toolCalls) {
            c.state = "Declined";
            c.result = NOT_RUN;
            chat.messages.push(message("Tool", c.result, { toolCallId: c.id }));
          }
          break;
        }
        for (const c of answer.toolCalls) c.state = "Waiting"; // they run one after another
        this.#notify({ what: "chat", id: chat.id });
        const shots: string[] = [];
        // a request without the browser's tools doesn't reach it through read_page either
        const browser = !allow || allow.has("browse") ? this.shell.browser?.of(chat.id) : undefined;
        for (const call of answer.toolCalls) {
          if (stop.signal.aborted) break; // the rest get "Stopped by the user." from mend()
          call.state = "Running";
          const shotsBefore = shots.length;
          if (browser && call.name.startsWith("brows") && !this.#browsing.has(chat.id)) {
            this.#browsing.add(chat.id);
            this.#notify({ what: "state" });
          }
          this.#notify({ what: "chat", id: chat.id });
          const env: ToolEnv = {
            searxng: this.settings.searxng,
            copy: this.shell.copy,
            openExternal: this.shell.openExternal,
            signal: stop.signal,
            confirm: (c) => this.#ask(chat, c, stop.signal),
            // a cloud model calling a file tool it wasn't given (the chat had a local model before) gets none
            files: own ? this.files : undefined,
            allow,
            schedules: this.schedules,
            artifacts: this.artifacts,
            pages: this.shell.pages,
            unattended: this.#unattended.has(chat.id),
            browser,
            image: (shot) => shots.push(shot),
          };
          // Stop doesn't wait for a page: a copy of the call goes on, and nobody reads it
          if (browser && call.name.startsWith("brows")) {
            const c = { ...call };
            const result = await untilStopped(runTool(c, env), stop.signal);
            Object.assign(call, result === null ? { state: "Failed", result: STOPPED } : { ...c, result });
          } else call.result = await runTool(call, env);
          const note = repeats.note(call, shots.slice(shotsBefore));
          chat.messages.push(
            message("Tool", note ? `${call.result}\n\n${note}` : call.result, { toolCallId: call.id }),
          );
          this.#notify({ what: "chat", id: chat.id });
        }
        // Tool results carry text only: a screenshot follows as a message of its own, and only the latest is
        // kept (each is thousands of tokens).
        if (shots.length) {
          for (let i = chat.messages.length - 1; i >= 0; i--)
            if (chat.messages[i].auto && chat.messages[i].images.length) chat.messages.splice(i, 1);
          chat.messages.push(
            message("User", "[The screenshot you asked for.]", { images: shots.slice(-1), auto: true }),
          );
        }
        // how full the context is now, after the round's last result (the model stops browsing in time)
        const note = budget(chat.messages, size);
        const lastResult = chat.messages.at(-1);
        if (note && lastResult?.role === "Tool") lastResult.content += `\n\n${note}`;
        this.#keep(chat);
        if (stop.signal.aborted) break;
        if (!alone && round + 1 >= PAUSE) {
          chat.paused = true;
          break;
        }
      }
    } catch (e) {
      // stopped by the user: what was written stays, no error
      if (!stop.signal.aborted) answer.error = e instanceof Error ? e.message : String(e);
    } finally {
      if (stop.signal.aborted) mend(chat);
      this.#running.delete(chat.id);
      this.#browsing.delete(chat.id);
      this.#onAgents.delete(chat.id);
      this.#status.delete(chat.id);
      this.#keep(chat);
      this.#notify({ what: "chat", id: chat.id });
      this.#notify({ what: "state" });
    }
    // (a program's request keeps the start of its text as its title: another call isn't worth it)
    if (!ask && picked && !chat.name && answer.content && !answer.error && !this.#deleted.has(chat.id))
      void this.#name(chat, answer.content, picked);
    this.#deleted.delete(chat.id);
    return stop.signal.aborted;
  }

  /** Reads one answer's stream into [answer]: its text and thinking, the tools it calls, the server's numbers. */
  async #read(stream: AsyncGenerator<GatewayEvent>, chat: Chat, answer: Message, round: number) {
    for await (const e of stream) {
      if (e.type === "text") {
        this.#status.delete(chat.id);
        answer.reasoning += e.reasoning ?? "";
        answer.content += e.content ?? "";
      } else if (e.type === "tool") {
        this.#status.delete(chat.id);
        const calls = answer.toolCalls;
        while (calls.length <= e.index)
          calls.push({
            id: `call_${round}_${calls.length}`,
            name: "",
            arguments: "",
            state: "Streaming",
            result: "",
            browser: false,
            page: null,
          });
        const c = calls[e.index];
        if (e.id) c.id = e.id;
        if (e.name) c.name += e.name;
        if (e.arguments) c.arguments += e.arguments;
      } else if (e.type === "stats") answer.stats = [e.perSecond, e.cached, e.prompt, e.predicted];
      this.#notify({ what: "chat", id: chat.id });
    }
  }

  /** Shows the call's Allow / Decline and waits for the user (a stop declines it). */
  #ask(chat: Chat, call: ToolCallRecord, signal: AbortSignal): Promise<boolean> {
    if (this.#unattended.has(chat.id)) return Promise.resolve(false);
    const key = `${chat.id}/${call.id}`;
    this.#notify({ what: "chat", id: chat.id });
    return new Promise((done) => {
      const end = (yes: boolean) => {
        this.#asking.delete(key);
        signal.removeEventListener("abort", no);
        done(yes);
      };
      const no = () => end(false);
      if (signal.aborted) return no();
      this.#asking.set(key, end);
      signal.addEventListener("abort", no);
    });
  }

  /**
   * Names the chat with the model. The chat goes in as quoted material: given as a conversation, the model
   * judges the answer ("The assistant's response appears to be…") instead of naming the topic. As on Android.
   */
  async #name(chat: Chat, answer: string, { model, server }: { model: string; server: Server }) {
    const first = chat.messages.find((m) => m.role === "User");
    if (!first) return;
    const request = (first.shown ?? first.content).slice(0, 600);
    const ask = `Title this chat.\n\n<request>\n${request}\n</request>\n\n<start of the answer>\n${answer.slice(0, 300)}\n</start of the answer>`;
    try {
      let reply = "";
      const messages: ApiMessage[] = [
        { role: "system", content: NAMING },
        { role: "user", content: ask },
      ];
      for await (const e of this.#gateway.stream(
        server,
        { model, messages, thinking: false, oneShot: true },
        AbortSignal.timeout(60_000),
      ))
        if (e.type === "text") reply += e.content ?? "";
      const name = cleanTitle(reply);
      // renamed by the user meanwhile: theirs stays
      if (!name || chat.named || !this.history.chats.some((c) => c.id === chat.id)) return;
      chat.name = name;
      this.#keep(chat);
      this.#notify({ what: "state" });
    } catch {
      /* no title: the start of the request stands in */
    }
  }

  /** Saves the chat, unless it was deleted while its answer ran. */
  #keep(chat: Chat) {
    if (!this.#deleted.has(chat.id)) this.history.save(chat);
  }

  /** Settings → Other AIs → Add the skill: Claude Code, Codex and opencode learn of `llama-chat ask`. */
  addAskSkill() {
    try {
      installAskSkill();
    } catch (e) {
      throw new UserError(e instanceof Error ? e.message : String(e));
    }
    this.#notify({ what: "state" });
  }

  /** Stops every answer being written (quitting). */
  stopAll() {
    this.schedules.stop();
    for (const s of this.#running.values()) s.abort();
  }
}
