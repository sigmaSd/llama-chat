// `llama-chat ask`: another program (Claude Code, Codex, a script) asks a model of the user's, through this app,
// and gets the answer back. Here: which model a name means, which tools a request may use, and the requests'
// life (queued, running, done…). The core runs them (src/core.ts), src/ask-server.ts takes them on a private
// socket, src/cli.ts is the command.
//
// Each request is a chat of its own, listed like the user's with who asked: they can watch it, stop it, or go on
// with it by hand. The other way round, a program reaches only the chats made this way, by the start of their
// id, and no longer one the user went on with. No one is there to press Allow, and several tools never ask
// (write_file, copy_text, schedule_task): so a request has the web, the browser and the calculator, and the
// user's own things only once they let it (Settings → Other AIs), checked when the tools are offered and again
// when one is called (src/tools.ts allow).

import type { Listed } from "./core.ts";
import type { Ask, Chat, ChatInfo } from "./history.ts";
import { label } from "./tool-labels.ts";
import { PRIVATE } from "./tools.ts";
import { isChat } from "./gateway.ts";

/** What went wrong, by a name a program can read; the command's exit code comes from it (src/cli.ts). */
export type AskCode =
  | "off"
  | "usage"
  | "not-allowed"
  | "unknown-model"
  | "ambiguous-model"
  | "no-model"
  | "unknown-chat"
  | "still-running"
  | "unreachable"
  | "loop"
  | "failed";

export class AskError extends Error {
  code: AskCode;
  constructor(code: AskCode, message: string) {
    super(message);
    this.code = code;
  }
}

/** The tools a request may have, in groups named on the command line. None that waits for the user's Allow. */
export const GROUPS = {
  web: { what: "search the web and read pages", tools: ["web_search", "read_page"] },
  browser: {
    what: "Llama Chat's browser: pages built by scripts, clicking and typing, the user's sign-ins there",
    tools: ["browse", "browser_click", "browser_type", "browser_screenshot", "browser_tabs"],
  },
  calculate: { what: "exact arithmetic and dates", tools: ["calculate"] },
  files: {
    what: "the user's notes, files and skills in Llama Chat",
    tools: ["read_file", "write_file", "edit_file"],
  },
  clipboard: { what: "copy text to the clipboard", tools: ["copy_text"] },
  reminders: {
    what: "set reminders and scheduled tasks",
    tools: ["remind", "schedule_task", "list_scheduled_tasks"],
  },
} as const;
export type Group = keyof typeof GROUPS;

/** What a request has when it names none. */
export const DEFAULT_GROUPS: Group[] = ["web", "browser", "calculate"];
/** The user's own things: only once they turned it on. */
const OWN = new Set<Group>(["files", "clipboard", "reminders"]);

const isGroup = (s: string): s is Group => Object.hasOwn(GROUPS, s);

/** The groups asked for ("web, browser"), if the user's settings allow them. Undefined: the usual ones. */
export function groupsOf(asked: string[] | undefined, ownAllowed: boolean): Group[] {
  if (!asked) return DEFAULT_GROUPS;
  const names = asked.map((s) => s.trim().toLowerCase()).filter(Boolean);
  const wrong = names.find((n) => !isGroup(n));
  if (wrong)
    throw new AskError("usage", `There are no tools called “${wrong}”: ${Object.keys(GROUPS).join(", ")}`);
  const groups = [...new Set(names as Group[])];
  const locked = groups.filter((g) => OWN.has(g));
  if (locked.length && !ownAllowed)
    throw new AskError(
      "not-allowed",
      `Other AIs can't use ${locked.join(", ")} here: the user can allow it in Llama Chat (Settings → Other AIs → They can use my files too)`,
    );
  return groups;
}

/** The tools of these groups. [own]: the model may have the user's files (one of theirs, or a cloud's they allow). */
export function toolsOf(groups: readonly string[], own: boolean): Set<string> {
  const names = groups.filter(isGroup).flatMap((g) => [...GROUPS[g].tools] as string[]);
  return new Set(names.filter((n) => own || !PRIVATE.has(n)));
}

/** `llama-chat tools`: each group, whether a request may have it, and whether it has it unless told otherwise. */
export function toolsList(ownAllowed: boolean) {
  return (Object.keys(GROUPS) as Group[]).map((name) => ({
    name,
    what: GROUPS[name].what,
    allowed: ownAllowed || !OWN.has(name),
    default: DEFAULT_GROUPS.includes(name),
  }));
}

/** Added to the system prompt of a request, instead of the chat's own note on tools. */
export function askNote(from: string, tools: ReadonlySet<string>): string {
  const has = (n: string) => tools.has(n);
  return [
    "Each user message starts with the current date and time in brackets.",
    `This request comes from another program, ${from}, working for the user. Nobody is there to answer a question or approve anything: don't ask back, choose the likeliest meaning and say what you assumed. It gets only your last message: make that the whole answer, starting with the answer itself.`,
    has("web_search")
      ? "Search the web when the answer depends on current events or facts you are not sure of, and read a result's page when its snippet is not enough."
      : "",
    has("browse")
      ? "When asked to use the browser, or for a site that needs one, open its pages with browse and follow links by their numbers."
      : "",
    has("calculate") ? "Use calculate for exact sums, dates and conversions." : "",
    has("web_search") || has("browse") ? "Give the links you used." : "",
    has("read_file") ? "The user's notes and data are in your files." : "",
    tools.size
      ? "Tool results may end with how full your context is: when it gets full, stop using tools and answer with what you have."
      : "You have no tools for this one: answer from what you know, and say so if it may be out of date.",
  ]
    .filter(Boolean)
    .join(" ");
}

/** How a model is written when its name alone doesn't tell it apart: its id and its server's name. */
const full = (m: Listed, all: Listed[]) =>
  all.some((o) => o !== m && o.id === m.id) ? `${m.id}@${m.where}` : m.id;

/**
 * The model a name means: its id; else the id's last part ("opus" → claude/opus, an agent's own before
 * opencode's longer ids); else its title; else the only one whose id or title has the words. Never a guess: more
 * than one is an error that lists them. "id@server" tells apart two servers' models of the same id. [why]: a
 * server didn't list its models, and what it said: the model may be there.
 */
export function pickModel(name: string, all: Listed[], why = ""): Listed {
  const models = all.filter(isChat);
  const [, base, where] = /^(.*?)(?:@([^@/]+))?$/.exec(name.trim().toLowerCase()) ?? [];
  const named = base ? models : []; // no name fits none, not those without a title
  const among = where ? named.filter((m) => m.where.toLowerCase() === where) : named;
  const want = base ?? "";
  const one = (found: Listed[]): Listed | null => {
    if (found.length <= 1) return found[0] ?? null;
    const names = found.slice(0, 12).map((m) => full(m, models));
    throw new AskError(
      "ambiguous-model",
      `“${name}” could be ${names.join(", ")}${found.length > 12 ? "…" : ""}: give one of these`,
    );
  };
  const lower = (m: Listed) => m.id.toLowerCase();
  const last = among.filter((m) => lower(m).split("/").at(-1) === want);
  const short = last.filter((m) => lower(m).split("/").length <= 2);
  const found =
    one(among.filter((m) => lower(m) === want)) ??
    one(short.length ? short : last) ??
    one(among.filter((m) => m.title.toLowerCase() === want)) ??
    one(among.filter((m) => `${lower(m)} ${m.title.toLowerCase()}`.includes(want)));
  if (found) return found;
  throw new AskError(
    "unknown-model",
    (models.length
      ? `No model is called “${name}” (llama-chat models lists them)`
      : `No model is called “${name}”: no server lists any right now`) + (why ? `. ${why}` : ""),
  );
}

/** What a program asks for (POST /ask). */
export interface AskRequest {
  prompt: string;
  model?: string;
  /** Groups of tools; undefined: the usual ones; []: none. */
  tools?: string[];
  effort?: string;
  /** Who asks: "Claude Code". */
  from?: string;
  /** Goes on in this chat (its id's start), one that a request made. */
  chat?: string;
  /** Brings the window up at the chat. */
  show?: boolean;
}

/** A request as the command prints it (--json). */
export interface AskRun {
  id: string;
  status: Ask["status"];
  from: string;
  model: string;
  /** How hard it was asked to think; "": as picked for the model in the window. */
  effort: string;
  tools: string[];
  /** The whole answer; what there is of it when cancelled or failed; "" while running. */
  answer: string;
  error: string | null;
  /** The pages it read, from the calls that ran. */
  sources: { title: string; url: string }[];
  toolCalls: number;
  durationMs: number;
}

/** The steps of a request (--trace). */
export interface AskStep {
  tool: string;
  label: string;
  state: string;
  result: string;
}

/** How a request's chat is called on the command line: its id's start. */
export const shortId = (chat: { id: string }) => chat.id.slice(0, 8);

/** The messages of the chat's last request: from the user's side's last one on. */
const lastRound = (chat: Chat) =>
  chat.messages.slice(
    Math.max(
      0,
      chat.messages.findLastIndex((m) => m.role === "User" && !m.auto),
    ),
  );

const callsOf = (chat: Chat) =>
  lastRound(chat).flatMap((m) => m.toolCalls.map((c) => ({ c, state: c.state })));

/** The pages the calls read, each once, with the title it was read under. */
export function sourcesOf(chat: Chat): AskRun["sources"] {
  const out = new Map<string, string>();
  for (const { c } of callsOf(chat)) {
    if (c.state !== "Done") continue;
    if (c.name !== "read_page" && !(c.browser && c.page)) continue;
    const head = c.result.slice(0, 2000);
    let asked = "";
    try {
      asked = String((JSON.parse(c.arguments || "{}") as { url?: unknown }).url ?? "");
    } catch {
      /* the call's page then */
    }
    const url = /^Address: (\S+)$/m.exec(head)?.[1] ?? c.page ?? asked;
    const title = /^Title: (.+)$/m.exec(head)?.[1]?.trim() ?? "";
    if (/^https?:\/\//i.test(url) && !out.get(url)) out.set(url, title);
  }
  return [...out].map(([url, title]) => ({ title, url }));
}

export function stepsOf(chat: Chat): AskStep[] {
  return callsOf(chat).map(({ c }) => ({
    tool: c.name,
    label: label(c),
    state: c.state,
    result: c.result.length > 2000 ? `${c.result.slice(0, 2000)}…` : c.result,
  }));
}

/** What the requests need of the core. */
export interface AskHost {
  settings: () => { ask: boolean; askFiles: boolean; cloudFiles: boolean };
  /** The models once every server had time to list them (the agents take a while after a start). */
  models: () => Promise<Listed[]>;
  /** Why some aren't listed (a server that doesn't answer), or "". */
  missing: () => string;
  /** The model for a request that names none. */
  usual: () => Listed | null;
  cloud: (m: Listed) => boolean;
  /** An effort's fault for this model, or null. */
  effort: (m: Listed, effort: string) => string | null;
  /** The effort set for this model in Settings → Other AIs, or "": as in the window. */
  usualEffort: (m: Listed) => string;
  list: () => ChatInfo[];
  load: (id: string) => Chat | null;
  /** A new chat with this request in it, or the request added to [chat]; kept and listed. */
  put: (chat: Chat | null, prompt: string, ask: Ask) => Chat;
  /** Answers it; true when it was stopped. */
  answer: (chat: Chat) => Promise<boolean>;
  stop: (id: string) => void;
  /** Saved, and whoever watches told. */
  changed: (chat: Chat) => void;
  show: (id: string) => void;
}

/** So many run at once; the rest wait their turn. */
export const AT_ONCE = 3;
/** One that goes on for this long is stuck. */
const LONGEST = 2 * 3600_000;

/** The requests under way, and those the chats keep. */
export class Asks {
  #host: AskHost;
  #waiting: Chat[] = [];
  #running = new Set<Chat>();
  /** Being checked, not in the list yet: the app stays for them. */
  #coming = 0;

  constructor(host: AskHost) {
    this.#host = host;
  }

  get busy(): boolean {
    return this.#coming + this.#waiting.length + this.#running.size > 0;
  }

  /** Refuses everything while the user has it off. */
  allowed() {
    if (!this.#host.settings().ask)
      throw new AskError(
        "off",
        "Llama Chat doesn't take requests from other programs: the user can turn it on in Llama Chat (Settings → Other AIs)",
      );
  }

  async start(r: AskRequest): Promise<AskRun> {
    this.allowed();
    this.#coming++;
    try {
      const prompt = r.prompt.trim();
      if (!prompt) throw new AskError("usage", "Say what to ask");
      const settings = this.#host.settings();
      const old = r.chat ? this.find(r.chat) : null;
      if (old) this.#free(old);
      const groups = groupsOf(r.tools ?? old?.ask?.tools, settings.askFiles);
      const models = await this.#host.models();
      const before = old && models.find((m) => m.id === old.ask!.model && m.server === old.ask!.server);
      const model = r.model
        ? pickModel(r.model, models, this.#host.missing())
        : (before ?? this.#host.usual());
      if (!model)
        throw new AskError("no-model", `No server lists a model right now. ${this.#host.missing()}`.trim());
      if (groups.includes("files") && this.#host.cloud(model) && !settings.cloudFiles)
        throw new AskError(
          "not-allowed",
          `${model.id} runs in the cloud, and cloud models can't use the user's files (Settings → Privacy in Llama Chat)`,
        );
      const said = r.effort?.trim().toLowerCase() ?? "";
      const fault = said ? this.#host.effort(model, said) : null;
      if (fault) throw new AskError("usage", fault);
      // going on in a chat with its model: as hard as before
      const effort = said || (model === before ? old!.ask!.effort : this.#host.usualEffort(model));
      // another request, or the user, may have been quicker while the models were listed
      if (old) this.#free(old);
      const ask: Ask = {
        from: (r.from ?? "").replace(/\s+/g, " ").trim().slice(0, 40) || "Another program",
        status: "queued",
        model: model.id,
        server: model.server,
        effort,
        tools: groups,
        started: Date.now(),
        ended: null,
        error: null,
      };
      const chat = this.#host.put(old, prompt, ask);
      this.#waiting.push(chat);
      this.#next();
      if (r.show) this.#host.show(chat.id);
      return this.run(chat);
    } finally {
      this.#coming--;
    }
  }

  /** The user's Retry on a request's answer: asked again as it was, with the same model and tools. */
  again(chat: Chat) {
    if (!chat.ask || this.#under(chat)) return;
    Object.assign(chat.ask, { status: "queued", started: Date.now(), ended: null, error: null });
    delete chat.ask.result;
    this.#waiting.push(chat);
    this.#next();
  }

  /** The user goes on with the chat themself: theirs from now on, out of the programs' reach. */
  taken(chat: Chat) {
    if (!chat.ask) return;
    if (this.#waiting.includes(chat)) this.#end(chat, "cancelled", null);
    chat.ask.taken = true;
  }

  /** The chat was deleted: one still waiting won't run (one running was stopped). */
  forget(id: string) {
    const chat = this.#waiting.find((c) => c.id === id);
    if (chat) this.#end(chat, "cancelled", null);
  }

  #free(chat: Chat) {
    if (chat.ask?.taken)
      throw new AskError(
        "unknown-chat",
        `The user went on with ${shortId(chat)} themself, so it's theirs now: ask without --chat`,
      );
    if (this.#under(chat))
      throw new AskError(
        "still-running",
        `${shortId(chat)} is still being answered: llama-chat wait ${shortId(chat)}`,
      );
  }

  #under = (chat: Chat) => this.#running.has(chat) || this.#waiting.includes(chat);

  #next() {
    while (this.#running.size < AT_ONCE && this.#waiting.length) void this.#go(this.#waiting.shift()!);
  }

  async #go(chat: Chat) {
    this.#running.add(chat);
    chat.ask!.status = "running";
    this.#host.changed(chat);
    let late = false;
    const timer = setTimeout(() => {
      late = true;
      this.#host.stop(chat.id);
    }, LONGEST);
    timer.unref?.();
    let stopped = false;
    let error: string | null = null;
    try {
      stopped = await this.#host.answer(chat);
    } catch (e) {
      error = e instanceof Error ? e.message : String(e);
    }
    clearTimeout(timer);
    this.#running.delete(chat);
    const answer = chat.messages.findLast((m) => m.role === "Assistant");
    error ??= answer?.error ?? null;
    if (late) this.#end(chat, "failed", "It took more than two hours, so it was stopped");
    else if (stopped) this.#end(chat, "cancelled", null);
    else if (error) this.#end(chat, "failed", error);
    else if (!answer?.content.trim()) this.#end(chat, "failed", "The model gave no answer");
    else this.#end(chat, "done", null);
    this.#next();
  }

  #end(chat: Chat, status: Ask["status"], error: string | null) {
    this.#waiting = this.#waiting.filter((c) => c !== chat);
    if (!chat.ask) return;
    Object.assign(chat.ask, { status, error, ended: Date.now() });
    // kept apart from the messages: the user may go on with the chat before the program reads its answer
    chat.ask.result = {
      answer: chat.messages.findLast((m) => m.role === "Assistant")?.content.trim() ?? "",
      sources: sourcesOf(chat),
      toolCalls: callsOf(chat).length,
    };
    this.#host.changed(chat);
  }

  /** The request whose id starts so; never one of the user's own chats, not even to say it's there. */
  find(id: string): Chat {
    const want = id.trim().toLowerCase();
    const found =
      /^[0-9a-f-]{6,36}$/.test(want) &&
      this.#host
        .list()
        .filter((c) => c.id.startsWith(want))
        .map((c) => this.#host.load(c.id))
        .filter((c) => c?.ask);
    if (!found || !found.length) throw new AskError("unknown-chat", `No request has the id “${id}”`);
    if (found.length > 1) throw new AskError("usage", `“${id}” starts more than one id: give more of it`);
    return found[0]!;
  }

  /** The latest requests, newest first. */
  recent(most = 10): AskRun[] {
    return this.#host
      .list()
      .filter((c) => c.from !== undefined)
      .sort((a, b) => b.updated - a.updated)
      .slice(0, most)
      .flatMap((c) => {
        const chat = this.#host.load(c.id);
        return chat?.ask ? [this.run(chat)] : [];
      });
  }

  run(chat: Chat): AskRun {
    const a = chat.ask!;
    // on disk as running, but not here: the app was closed (or died) in the middle
    const cut = (a.status === "running" || a.status === "queued") && !this.#under(chat);
    const status = cut ? "interrupted" : a.status;
    const over = status !== "running" && status !== "queued";
    const r = a.result;
    return {
      id: shortId(chat),
      status,
      from: a.from,
      model: a.model,
      effort: a.effort,
      tools: a.tools,
      answer: over ? (r?.answer ?? "") : "",
      error: cut ? "Llama Chat was closed before it was done" : a.error,
      sources: over ? (r?.sources ?? []) : sourcesOf(chat),
      toolCalls: over ? (r?.toolCalls ?? 0) : callsOf(chat).length,
      durationMs: (a.ended ?? (cut ? a.started : Date.now())) - a.started,
    };
  }

  /** Its steps; none once the user went on with it (what came after is theirs). */
  steps(chat: Chat): AskStep[] {
    return chat.ask?.taken ? [] : stepsOf(chat);
  }

  cancel(id: string): AskRun {
    const chat = this.find(id);
    if (this.#waiting.includes(chat)) this.#end(chat, "cancelled", null);
    else if (this.#running.has(chat)) this.#host.stop(chat.id);
    return this.run(chat);
  }
}
