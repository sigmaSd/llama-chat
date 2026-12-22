// Llama Chat's window: the chats on the left, the open chat on the right, the composer under it, Settings as a
// sheet over everything. All it knows comes from the core over src/server.ts: GET /api/state and
// /api/chat?id=, POST /api/<action>, and /api/events telling it what changed (the open chat several times a
// second while an answer streams in).

import "./desktop.ts";
import MarkdownIt from "markdown-it";
import { type Attached, isEmpty, nothing, takeBack } from "../../src/attach.ts";
import { add, entries } from "./attach.ts";
import { label as toolLabel } from "../../src/tool-labels.ts";
import { AGENTS_SERVER } from "../../src/agents.ts";
import { label, modelKey } from "../../src/picker.ts";
import { taken } from "../../src/steps.ts";
import { choiceFor, choices, onOff } from "../../src/thinking.ts";
import { Picker } from "./picker.ts";
import { ChatList } from "./chat-list.ts";
import { type Efforts, EffortMenu, nameOf } from "./effort.ts";
import { Library } from "./library.ts";
import { Recorder } from "./voice.ts";
import { browserPanel } from "./browser-panel.ts";

interface Model {
  id: string;
  ready: boolean;
  context: number;
  /** Its server's address, and the server's name ("pc"). */
  server: string;
  where: string;
  /** Who serves it ("llamatop"…), the efforts it takes, and acp-chat's agents' details (src/gateway.ts Model). */
  owner: string;
  efforts: string[];
  /** Whose cloud it runs in ("Anthropic", a hosted API's host); "" on the user's own computers. */
  cloud: string;
  /** Its template reads enable_thinking: its thinking can be turned off. */
  thinkingSwitch: boolean;
  title: string;
  description: string;
  agent: string;
  opens: string;
}
interface Server {
  name: string;
  baseUrl: string;
  hasKey: boolean;
}
interface State {
  version: string;
  settings: {
    servers: Server[];
    model: string;
    /** The picked model's server (its address). */
    server: string;
    thinking: string[] | null;
    efforts: Record<string, string>;
    instructions: string;
    theme: "auto" | "light" | "dark";
    searxng: string;
    agents: boolean;
    agentsTailnet: boolean;
    cloudFiles: boolean;
    ask: boolean;
    askModel: string;
    askServer: string;
    askEffort: string;
    askFiles: boolean;
  };
  /** The skill that tells other AIs of `llama-chat ask` is installed. */
  askSkill: boolean;
  models: Model[];
  modelsError: string | null;
  chats: { id: string; title: string; updated: number; pinned: boolean; from?: string }[];
  running: string[];
  /** Of those, the ones whose answer uses the browser. */
  browsing: string[];
  /** The agents' gateway (src/agents.ts AgentsStatus); null in the browser mode. */
  agents: Agents | null;
  /** A server lists a speech-to-text model. */
  voice: boolean;
  /** A newer version (src/core.ts Update): downloaded and ready, or only out (a .rpm or .deb). */
  update: { version: string; ready: boolean } | null;
}
interface Agents {
  state: "off" | "starting" | "on" | "failed";
  port: number | null;
  tailnet: string[];
  agents: { id: string; name: string; ready: boolean; why: string | null }[];
  adapters: { installed: boolean; installing: boolean; progress: string | null };
  error: string | null;
}
interface Message {
  role: "User" | "Assistant" | "Tool";
  content: string;
  reasoning: string;
  shown: string | null;
  error: string | null;
  stats: [number, number, number, number] | null;
  images: string[];
  auto: boolean;
  toolCalls: ToolCall[];
  /** An answer from a model in someone's cloud (unknown in older chats). */
  cloud?: boolean;
}
interface ToolCall {
  id: string;
  name: string;
  arguments: string;
  state: "Streaming" | "Waiting" | "Running" | "Confirm" | "Done" | "Declined" | "Failed";
  result: string;
  /** It used the model's browser, at this page. */
  browser?: boolean;
  page?: string | null;
}
interface Chat {
  id: string;
  name: string | null;
  messages: Message[];
  paused?: boolean;
  /** Another program's request (src/ask.ts). */
  ask?: { from: string; taken?: boolean };
  running: boolean;
  status: string | null;
}

const SOURCE = "https://github.com/sigmaSd/llama-chat";
const ICONS = {
  plus: '<path d="M12 5v14M5 12h14"/>',
  gear: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>',
  send: '<path d="M12 19V5M5 12l7-7 7 7"/>',
  stop: '<rect x="6" y="6" width="12" height="12" rx="2" fill="currentColor"/>',
  trash: '<path d="M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14"/>',
  copy: '<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V5a2 2 0 0 1 2-2h8"/>',
  retry: '<path d="M3 12a9 9 0 1 0 3-6.7L3 8"/><path d="M3 3v5h5"/>',
  close: '<path d="M18 6 6 18M6 6l12 12"/>',
  globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
  edit: '<path d="M12 20h9"/><path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z"/>',
  back: '<path d="M19 12H5M12 19l-7-7 7-7"/>',
  forward: '<path d="M5 12h14M12 5l7 7-7 7"/>',
  reload: '<path d="M21 12a9 9 0 1 1-2.6-6.4L21 8"/><path d="M21 3v5h-5"/>',
  external:
    '<path d="M14 4h6v6M20 4l-9 9"/><path d="M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5"/>',
  cloud: '<path d="M17.5 19H7a5 5 0 1 1 .9-9.9A6 6 0 0 1 19.4 11 4 4 0 0 1 17.5 19z"/>',
  folder: '<path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>',
  mic: '<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/>',
  clip: '<path d="m21 11-8.5 8.5a5 5 0 0 1-7-7L14 4a3.3 3.3 0 0 1 4.7 4.7l-8.5 8.5a1.7 1.7 0 0 1-2.4-2.4L15.5 7"/>',
};
const icon = (name: keyof typeof ICONS) => `<svg viewBox="0 0 24 24">${ICONS[name]}</svg>`;

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const md = new MarkdownIt({ html: false, linkify: true, breaks: false });
// links open in the system browser (the shell's window-open handler), never in place of the window
const defaultLink = md.renderer.rules.link_open ?? ((t, i, o, _e, self) => self.renderToken(t, i, o));
md.renderer.rules.link_open = (tokens, i, options, env, self) => {
  tokens[i].attrSet("target", "_blank");
  tokens[i].attrSet("rel", "noopener");
  return defaultLink(tokens, i, options, env, self);
};

let state: State | null = null;
let chat: Chat | null = null;
/** The open chat; null: a new one (shown empty until its first request is sent). */
let openId: string | null = localStorage.getItem("open");

async function get<T>(path: string): Promise<T> {
  const r = await fetch(`/api/${path}`);
  const body = (await r.json()) as T & { error?: string };
  if (!r.ok) throw new Error(body.error ?? r.statusText);
  return body;
}

async function post<T = unknown>(name: string, body: Record<string, unknown> = {}): Promise<T> {
  const r = await fetch(`/api/${name}`, {
    method: "POST",
    headers: { "content-type": "application/json", "x-llamachat": "1" },
    body: JSON.stringify(body),
  });
  const out = (await r.json()) as T & { error?: string };
  if (!r.ok) throw new Error(out.error ?? r.statusText);
  return out;
}

let toastTimer: ReturnType<typeof setTimeout> | undefined;
function toast(text: string) {
  const t = $("toast");
  t.textContent = text;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (t.hidden = true), 4000);
}
const fail = (e: unknown) => toast(e instanceof Error ? e.message : String(e));

function el<K extends keyof HTMLElementTagNameMap>(tag: K, cls = "", html = ""): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (html) e.innerHTML = html;
  return e;
}

function setOpen(id: string | null) {
  stopEditing();
  openId = id;
  if (id) localStorage.setItem("open", id);
  else localStorage.removeItem("open");
  chat = null;
  renderSide();
  renderMessages();
  if (id) void loadChat();
  panel.view(id ?? "").catch(fail);
  $("input").focus();
}

async function loadChat() {
  const id = openId;
  if (!id) return;
  try {
    const c = await get<Chat>(`chat?id=${encodeURIComponent(id)}`);
    if (openId === id) {
      chat = c;
      renderMessages();
      renderComposer();
    }
  } catch {
    setOpen(null); // deleted meanwhile
  }
}

async function loadState() {
  state = await get<State>("state");
  const theme = state.settings.theme;
  if (theme === "auto") delete document.documentElement.dataset.theme;
  else document.documentElement.dataset.theme = theme;
  $("version").textContent = state.version;
  renderUpdate();
  renderModels();
  renderSide();
  renderComposer();
  if (!$("settings").hidden) {
    renderAgents();
    renderAsk();
    return renderServers();
  }
  // nothing to answer yet: Settings, to add a server or turn the agents on
  if (!state.settings.servers.length && !state.settings.agents) openSettings();
}

/**
 * The model picked, as its server lists it (undefined while it isn't listed). Another server's model of the
 * same name stands in only when the picked server is gone from Settings, as the core does (#serverOf).
 */
const picked = () => {
  if (!state) return undefined;
  const { model, server, servers } = state.settings;
  const exact = state.models.find((m) => m.id === model && m.server === server);
  if (exact || servers.some((s) => s.baseUrl === server)) return exact;
  return state.models.find((m) => m.id === model);
};

const picker = new Picker($<HTMLButtonElement>("model"), (m) =>
  post("settings", { model: m.id, server: m.server }).catch(fail),
);
// the side list: open, rename, pin, reorder, delete
const chatList = new ChatList($("side"), {
  open: (id) => setOpen(id),
  rename: (id, name) => post("chat-rename", { chat: id, name }).catch(fail),
  move: (id, pinned, before) => post("chat-move", { chat: id, pinned, before }).catch(fail),
  search: (query) => post<(State["chats"][number] & { found: string })[]>("chat-search", { query }),
  delete: (c) => {
    if (!confirm(`Delete “${c.title}”?`)) return;
    post("chat-delete", { chat: c.id })
      .then(() => openId === c.id && setOpen(null))
      .catch(fail);
  },
});
// how the model picked thinks, beside it: the one thinking control (remembered per model by the core)
const effortMenu = new EffortMenu($<HTMLButtonElement>("effort"), (effort) => {
  const m = picked();
  if (m) post("effort", { model: m.id, effort }).catch(fail);
});

/** The picked model's thinking choices for the Thinking menu (src/thinking.ts). */
function efforts(m: { id: string; efforts?: string[]; thinkingSwitch?: boolean }): Efforts {
  return {
    options: choices(m),
    current: choiceFor(m, state?.settings.efforts[m.id], state?.settings.thinking ?? null),
    onOff: onOff(m),
  };
}

/** Under an empty chat: which model will answer ("Answers come from Sonnet · Claude."). */
function answeredBy(): string {
  if (!state?.settings.model) return "";
  const m = picked();
  if (!m) return `Answers come from ${escape(state.settings.model)}.`;
  const { name, where } = label(m, state.models, AGENTS_SERVER);
  return `Answers come from ${escape(name)} · ${escape(where)}.`;
}

function renderModels() {
  if (!state) return;
  const { models, settings } = state;
  const current = picked();
  // none picked yet: the one the core will take (the first running model)
  const first = models.find((m) => m.ready) ?? models[0];
  const where = settings.servers.find((x) => x.baseUrl === settings.server)?.name;
  picker.update({
    models,
    picked: current
      ? { key: modelKey(current.server, current.id), name: current.id, where: current.where }
      : settings.model
        ? // the one picked, while its server isn't listing it
          { key: modelKey(settings.server, settings.model), name: settings.model, where: where ?? "" }
        : first
          ? { key: modelKey(first.server, first.id), name: first.id, where: first.where }
          : null,
    empty: state.modelsError ? "Server not reached" : "No models",
    error: state.modelsError,
    agentsServer: AGENTS_SERVER,
  });
  const m = picked();
  effortMenu.update(m ? efforts(m) : null);
}

function renderSide() {
  if (state) chatList.render(state.chats, openId, { running: state.running, browsing: state.browsing });
}

const atBottom = (box: HTMLElement) => box.scrollHeight - box.scrollTop - box.clientHeight < 40;

function messageView(m: Message, last: boolean): HTMLElement {
  if (m.role === "User") {
    const row = el("div", "msg user");
    const bubble = el("div", "bubble");
    bubble.dir = "auto";
    if (m.images.length) {
      const pics = el("div", "pics");
      for (const url of m.images) {
        const img = document.createElement("img");
        img.src = url;
        img.alt = "";
        pics.append(img);
      }
      bubble.append(pics);
    }
    bubble.append(m.shown ?? m.content);
    const text = m.shown ?? m.content;
    const meta = el("div", "meta");
    if (chat?.ask && !chat.ask.taken) {
      const who = el("div", "asker");
      who.textContent = `${chat.ask.from} asked`;
      row.append(who);
    }
    if (text) {
      const copy = el("button", "ghost", `${icon("copy")}Copy`);
      copy.onclick = () => navigator.clipboard.writeText(text).then(() => toast("Copied"), fail);
      meta.append(copy);
    }
    const change = el("button", "ghost edit", `${icon("edit")}Edit`);
    change.title = "Change it and send it again: what came after it goes";
    // by its place in the chat: the chat is read again after each answer, as new objects
    const at = chat?.messages.indexOf(m) ?? -1;
    change.onclick = () => startEditing(at);
    meta.append(change);
    row.append(bubble, meta);
    return row;
  }
  const box = el("div", "msg answer");
  box.dir = "auto";
  if (m.reasoning) {
    const d = el("details", "reasoning");
    // open while the model is still thinking (nothing written yet), closed once it answers
    d.open = Boolean(last && chat?.running && !m.content);
    d.append(el("summary", "", chat?.running && last && !m.content ? "Thinking…" : "Thought"));
    const t = el("div", "text");
    t.textContent = m.reasoning;
    d.append(t);
    box.append(d);
  }
  if (m.content) box.append(el("div", "md", md.render(m.content)));
  for (const c of m.toolCalls) box.append(toolView(c));
  if (last && chat?.status) {
    const s = el("div", "status");
    s.textContent = chat.status;
    box.append(s);
  }
  if (m.error) {
    const e = el("div", "error");
    e.textContent = m.error;
    box.append(e);
  }
  // a step that only called tools has no Copy, Retry or speed of its own: the answer after it does
  if (!(last && chat?.running) && (last || m.content || !m.toolCalls.length)) {
    const meta = el("div", "meta");
    if (m.content) {
      const copy = el("button", "ghost", `${icon("copy")}Copy`);
      copy.onclick = () => navigator.clipboard.writeText(m.content).then(() => toast("Copied"), fail);
      meta.append(copy);
    }
    if (last) {
      const retry = el("button", "ghost", `${icon("retry")}Retry`);
      retry.onclick = () => post("retry", { chat: chat?.id }).catch(fail);
      meta.append(retry);
    }
    if (m.stats) meta.append(el("span", "", `${m.stats[0].toFixed(1)} tokens/s`));
    box.append(meta);
  }
  return box;
}

const TOOL_STATES: Record<ToolCall["state"], string> = {
  Streaming: "…",
  Waiting: "Waiting",
  Running: "Running…",
  Confirm: "",
  Done: "",
  Declined: "Declined",
  Failed: "Failed",
};

/** A tool call's card: what it does, its state, Allow / Decline while it waits, its result when opened. */
function toolView(c: ToolCall): HTMLElement {
  const card = el("details", `tool ${c.state.toLowerCase()}`);
  const head = el("summary");
  head.append(el("span", "name"), el("span", "state", TOOL_STATES[c.state]));
  head.firstChild!.textContent = toolLabel(c as Parameters<typeof toolLabel>[0]);
  card.append(head);
  if (c.state === "Confirm") {
    card.open = true;
    const row = el("div", "buttons");
    const allow = el("button", "primary", "Allow");
    const decline = el("button", "", "Decline");
    const decide = (yes: boolean) => post("tool-decide", { chat: chat?.id, call: c.id, yes }).catch(fail);
    allow.onclick = () => decide(true);
    decline.onclick = () => decide(false);
    row.append(allow, decline);
    card.append(row);
  }
  // a step in the model's browser: its page, on screen (to pass a site's check, or to see what it saw)
  if (c.browser && c.state !== "Running") {
    const row = el("div", "buttons");
    const view = el("button", "", "View page");
    view.onclick = () => post("browser-show", { chat: chat?.id ?? "", url: c.page ?? "" }).catch(fail);
    row.append(view);
    card.append(row);
  }
  if (c.result) {
    const pre = el("pre", "result");
    pre.textContent = c.result.length > 4000 ? `${c.result.slice(0, 4000)}…` : c.result;
    card.append(pre);
  }
  return card;
}

function renderMessages() {
  const box = $("messages");
  const stick = atBottom(box);
  const shown = (chat?.messages ?? []).filter((m) => m.role !== "Tool" && !m.auto);
  if (!shown.length) {
    box.replaceChildren(el("div", "empty", `<h1>What can I help with?</h1><p>${answeredBy()}</p>`));
    return;
  }
  // no Edit while an answer is coming
  box.classList.toggle("running", Boolean(chat?.running));
  // while an answer streams in, only its own view is redrawn: the rest of the chat stays as it is
  const views = box.querySelectorAll(":scope > .msg");
  if (views.length === shown.length && box.dataset.chat === chat?.id) {
    views[views.length - 1].replaceWith(messageView(shown[shown.length - 1], true));
    // the answer before it loses its Retry once a new request is in
  } else {
    box.replaceChildren(...shown.map((m, i) => messageView(m, i === shown.length - 1)));
    box.dataset.chat = chat?.id ?? "";
  }
  if (stick) box.scrollTop = box.scrollHeight;
}

const escape = (s: string) => s.replace(/[&<>"]/g, (c) => `&#${c.charCodeAt(0)};`);

/** Over the box, when the answer took many steps and waits (src/steps.ts): how many, and Continue. */
function renderPausedNote() {
  const note = $("paused-note");
  note.hidden = !chat?.paused || chat.running;
  if (note.hidden || !chat) return;
  const id = chat.id;
  const on = el("button", "", "Continue");
  on.type = "button";
  on.onclick = () => post("go-on", { chat: id }).catch(fail);
  note.replaceChildren(
    el("span", "text", `Paused after ${taken(chat.messages)} steps. It isn't done yet.`),
    on,
  );
}

/** Chats whose warning was put away, with the model it was about (chat id → model key). */
const cloudSeen = new Map<string, string>();

/**
 * Over the box, before a chat that stayed on the user's own computers goes to a model in someone's cloud: what
 * sending will share, and a new chat instead. Not a question: Enter still sends.
 */
function renderCloudNote() {
  const note = $("cloud-note");
  const m = picked();
  const answers = chat?.messages.filter((x) => x.role === "Assistant" && x.cloud !== undefined) ?? [];
  const key = m ? modelKey(m.server, m.id) : "";
  const show =
    Boolean(chat && m?.cloud && answers.length && answers.every((a) => !a.cloud)) &&
    !chat!.running &&
    cloudSeen.get(chat!.id) !== key;
  note.hidden = !show;
  if (!show || !m || !state || !chat) return;
  const id = chat.id;
  const name = label(m, state.models, AGENTS_SERVER).name;
  note.replaceChildren();
  note.insertAdjacentHTML("beforeend", icon("cloud"));
  const text = el("span", "text");
  text.append(
    "This chat has stayed on your computers. ",
    Object.assign(document.createElement("b"), { textContent: name }),
    ` runs on ${m.cloud}'s servers: sending shares the whole chat with them, attachments included.`,
  );
  const fresh = el("button", "", "New chat instead");
  fresh.type = "button";
  fresh.title = "Start a new chat with this model; what you typed stays";
  fresh.onclick = () => setOpen(null);
  const ok = el("button", "icon-button", icon("close"));
  ok.type = "button";
  ok.title = "Got it";
  ok.setAttribute("aria-label", "Dismiss");
  ok.onclick = () => {
    cloudSeen.set(id, key);
    renderCloudNote();
  };
  note.append(text, fresh, ok);
}

/** The version put off with Later: its notice stays away until the next launch. */
let laterFor = "";

/**
 * A newer version, under the top bar: once downloaded, "Restart to update" (or it installs itself when Llama
 * Chat is closed); for a .rpm, a .deb or a Mac, a button to its release page. Never a restart the user didn't ask for.
 */
function renderUpdate() {
  const u = state?.update;
  const box = $("update");
  box.hidden = !u || laterFor === u.version;
  if (!u || box.hidden) return;
  box.innerHTML = u.ready
    ? `<span>Llama Chat ${escape(u.version)} is ready. It's installed when you close Llama Chat, or now:</span>
       <button class="primary" id="update-take">Restart to update</button>`
    : `<span>Llama Chat ${escape(u.version)} is out.</span><button class="primary" id="update-take">Download</button>`;
  box.insertAdjacentHTML("beforeend", `<button class="ghost" id="update-later">Later</button>`);
  $("update-take").onclick = () => post("update").catch(fail);
  $("update-later").onclick = () => {
    laterFor = u.version;
    box.hidden = true;
  };
}

function renderComposer() {
  renderPausedNote();
  renderCloudNote();
  $("voice").hidden = !state?.voice && !recorder.recording;
  const running = Boolean(chat?.running);
  const send = $("send");
  send.innerHTML = running ? icon("stop") : icon("send");
  send.title = running ? "Stop" : "Send (Enter)";
  // how full the model's context is, from the last answer's numbers
  const last = chat?.messages.findLast((m) => m.stats);
  const context = picked()?.context ?? 0;
  const used = last?.stats ? last.stats[1] + last.stats[2] + last.stats[3] : 0;
  const k = (n: number) => (n >= 1000 ? `${(n / 1000).toFixed(n >= 10000 ? 0 : 1)}k` : String(n));
  $("context").textContent = used
    ? context
      ? `${k(used)} / ${k(context)} tokens`
      : `${k(used)} tokens`
    : "";
}

function grow() {
  const t = $<HTMLTextAreaElement>("input");
  t.style.height = "auto";
  t.style.height = `${t.scrollHeight}px`;
}

/** What goes with the next message. */
let attached: Attached = nothing();
/** One of the user's requests being changed (its index in the chat): sending replaces it and what came after. */
let changing: number | null = null;

/** Edit on one of the user's requests: back in the box, with what went with it. */
function startEditing(at: number) {
  if (!chat || chat.running) return;
  const m = chat.messages[at];
  if (!m || m.role !== "User" || m.auto) return toast("That message is gone");
  const back = takeBack(m);
  changing = at;
  const input = $<HTMLTextAreaElement>("input");
  input.value = back.text;
  attached = back.attached;
  renderAttached();
  renderEditing();
  grow();
  input.focus();
  input.setSelectionRange(input.value.length, input.value.length);
}

/** Cancel: the box as it was before, empty. */
function stopEditing(clear = true) {
  if (changing === null) return;
  changing = null;
  if (clear) {
    $<HTMLTextAreaElement>("input").value = "";
    attached = nothing();
    renderAttached();
    grow();
  }
  renderEditing();
}

function renderEditing() {
  const bar = $("editing");
  const after = changing === null || !chat ? 0 : chat.messages.length - changing - 1;
  bar.hidden = changing === null;
  if (changing === null) return;
  bar.replaceChildren(
    el("span", "", `Editing your message${after > 0 ? ": sending it drops what came after it." : "."}`),
  );
  const cancel = el("button", "ghost", "Cancel");
  cancel.type = "button";
  cancel.title = "Cancel (Esc)";
  cancel.onclick = () => stopEditing();
  bar.append(cancel);
}
/** Files being read (a PDF takes a moment): sending waits for them. */
let reading: Promise<unknown> = Promise.resolve();

function renderAttached() {
  const box = $("attached");
  const list = entries(attached);
  box.hidden = !list.length;
  box.replaceChildren(
    ...list.map((e) => {
      const b = el("button", "attachment");
      b.type = "button";
      b.title = `Remove ${e.label}`;
      if (e.image) {
        const img = document.createElement("img");
        img.src = e.image;
        img.alt = "";
        b.append(img);
      } else b.append(el("span", "", `${icon("clip")}`), e.label);
      b.append(el("span", "x", icon("close")));
      b.onclick = () => {
        e.remove();
        renderAttached();
      };
      return b;
    }),
  );
}

function attach(files: Iterable<File>) {
  const all = [...files];
  if (!all.length) return;
  reading = Promise.all([
    reading,
    ...all.map((f) =>
      add(attached, f)
        .then(renderAttached)
        .catch((e: Error) => toast(e.message)),
    ),
  ]);
}

async function submit() {
  await reading;
  if (chat?.running) return void post("stop", { chat: chat.id }).catch(fail);
  const input = $<HTMLTextAreaElement>("input");
  const text = input.value;
  if (!text.trim() && isEmpty(attached)) return;
  try {
    const from = changing ?? undefined;
    const { id } = await post<{ id: string }>("send", { chat: openId, text, attached, from });
    stopEditing(false);
    // the chat is drawn again whole: the message edited isn't the last one, which alone is redrawn as it streams
    if (from !== undefined) delete $("messages").dataset.chat;
    input.value = "";
    attached = nothing();
    renderAttached();
    grow();
    if (id !== openId) setOpen(id);
    else void loadChat();
    $("messages").scrollTop = $("messages").scrollHeight;
  } catch (e) {
    fail(e);
  }
}

function openSettings() {
  if (!state) return;
  const s = state.settings;
  const sheet = $("settings");
  sheet.innerHTML = `
    <header><h1>Settings</h1><span class="spacer"></span><button type="button" class="icon-button" id="settings-close" title="Close (Esc)" aria-label="Close settings">${icon("close")}</button></header>
    <h2>Servers</h2>
    <p class="hint">Their models are all in the picker, each with where it runs.</p>
    <div id="set-servers"></div>
    <label for="set-url" id="set-url-label">Add a server</label>
    <input id="set-url" placeholder="http://my-pc.tailnet-name.ts.net:9931/v1" spellcheck="false" />
    <p class="hint">Any OpenAI-compatible server, with its /v1: llamatop's gateway (Settings → Gateway shows it; 9931), acp-chat's gateway (Claude, Codex, opencode; 9932), llama-server, Ollama, vLLM or a hosted API.</p>
    <label for="set-key">Key</label>
    <input id="set-key" type="password" spellcheck="false" />
    <p class="hint">The server's API key, if it asks for one (llamatop's gateway key). Kept encrypted by your system's keyring.</p>
    <label for="set-name">Name</label>
    <input id="set-name" spellcheck="false" />
    <p class="hint">Shown after its models: “Qwen4-35B-A3B · pc”. Empty: the host's name.</p>
    <div class="buttons"><button id="set-add">Add</button><button class="ghost" id="set-new" hidden>Cancel</button></div>
    <p class="hint" id="set-models"></p>
    <section id="set-agents-box">
      <h2>Agents</h2>
      <label class="switch"><input type="checkbox" id="set-agents" /> Claude Code, Codex and opencode, from this computer</label>
      <p class="hint">Llama Chat runs them while it's open, on your own subscriptions, with only Llama Chat's tools (their shell and files are off). They show up in the picker as “claude · this PC”.</p>
      <p class="hint" id="set-agents-status"></p>
      <div class="buttons" id="set-adapters-row" hidden><button id="set-adapters">Get the adapters</button></div>
      <label class="switch"><input type="checkbox" id="set-agents-tailnet" /> Share them with my devices on my tailnet</label>
      <p class="hint" id="set-agents-share">Your phone can then use them while Llama Chat is open here. Only devices signed in to your own Tailscale account get in.</p>
    </section>
    <section id="set-ask-box">
      <h2>Other AIs</h2>
      <label class="switch"><input type="checkbox" id="set-ask" /> Other AIs can ask my models</label>
      <p class="hint">Claude Code, Codex or a script runs <code>llama-chat ask</code> in a terminal of this computer and gets the answer. Each request is a chat in your list, with who asked. It can search the web, calculate and use Llama Chat's browser, with the sites you're signed in to there.</p>
      <div id="set-ask-more">
        <label for="set-ask-model">Model, when they don't name one</label>
        <select id="set-ask-model"></select>
        <div id="set-ask-effort-row">
          <label for="set-ask-effort">Thinking, when they don't say</label>
          <select id="set-ask-effort"></select>
        </div>
        <label class="switch"><input type="checkbox" id="set-ask-files" /> They can use my files too</label>
        <p class="hint">Your notes and skills, the clipboard, reminders and scheduled tasks, when they ask for them. Nothing asks you first.</p>
        <div class="buttons"><button id="set-ask-skill"></button></div>
        <p class="hint">A short guide that Claude Code, Codex and opencode read, so “ask Opus with Llama Chat” just works. It goes in ~/.agents/skills and ~/.claude/skills.</p>
      </div>
    </section>
    <h2>Privacy</h2>
    <label class="switch"><input type="checkbox" id="set-cloud-files" /> Cloud models can use my files and skills</label>
    <p class="hint">Models on your own computers read and write the Library's files (notes, pages, skills). Cloud models (Claude, a hosted API) get those tools only with this on; they still search the web and calculate.</p>
    <label for="set-instructions">Your instructions</label>
    <textarea id="set-instructions" dir="auto" placeholder="Anything the model should always know or do: your name, your language, how you like answers"></textarea>
    <label for="set-searxng">Web search</label>
    <input id="set-searxng" placeholder="DuckDuckGo" spellcheck="false" />
    <p class="hint">The model searches the web with DuckDuckGo, which asks for a check after many quick searches. The address of your own SearXNG searches there instead (its settings.yml needs “json” in search.formats).</p>
    <label for="set-theme">Look</label>
    <select id="set-theme"><option value="auto">As the system</option><option value="light">Light</option><option value="dark">Dark</option></select>
    <div class="buttons"><button class="primary" id="set-save">Save</button><button id="set-cancel">Cancel</button></div>
    <div class="about">Llama Chat ${escape(state.version)} · <a href="${SOURCE}" target="_blank" rel="noopener">Source</a> · <a href="${SOURCE}/issues" target="_blank" rel="noopener">Report a problem</a> · GPL-3.0-or-later</div>`;
  $<HTMLTextAreaElement>("set-instructions").value = s.instructions;
  $<HTMLSelectElement>("set-theme").value = s.theme;
  $<HTMLInputElement>("set-searxng").value = s.searxng;
  $<HTMLInputElement>("set-cloud-files").checked = s.cloudFiles;
  editServer(null);
  renderServers();
  renderAgents();
  renderAsk();
  for (const [id, key] of [
    ["set-ask", "ask"],
    ["set-ask-files", "askFiles"],
  ] as const)
    $<HTMLInputElement>(id).onchange = (e) =>
      post("settings", { [key]: (e.target as HTMLInputElement).checked }).catch(fail);
  $<HTMLSelectElement>("set-ask-model").onchange = (e) => {
    const [askServer, askModel] = JSON.parse((e.target as HTMLSelectElement).value) as [string, string];
    post("settings", { askModel, askServer }).catch(fail);
  };
  $<HTMLSelectElement>("set-ask-effort").onchange = (e) =>
    post("settings", { askEffort: (e.target as HTMLSelectElement).value }).catch(fail);
  $("set-ask-skill").onclick = () =>
    post("ask-skill").then(
      () => toast("Added: new sessions of Claude Code, Codex and opencode read it"),
      fail,
    );
  $<HTMLInputElement>("set-agents").onchange = (e) =>
    post("agents", { on: (e.target as HTMLInputElement).checked }).catch(fail);
  $<HTMLInputElement>("set-agents-tailnet").onchange = (e) =>
    post("agents", { tailnet: (e.target as HTMLInputElement).checked }).catch(fail);
  $("set-adapters").onclick = () => post("agents-install").catch(fail);
  const close = () => {
    sheet.hidden = true;
    $("input").focus();
  };
  $("settings-close").onclick = close;
  $("set-cancel").onclick = close;
  $("set-add").onclick = () => saveServer().catch(fail);
  $("set-new").onclick = () => editServer(null);
  $("set-save").onclick = async () => {
    try {
      // an address typed and not added yet is added with the rest
      if ($<HTMLInputElement>("set-url").value.trim()) await saveServer();
      await post("settings", {
        instructions: $<HTMLTextAreaElement>("set-instructions").value,
        theme: $<HTMLSelectElement>("set-theme").value,
        searxng: $<HTMLInputElement>("set-searxng").value,
        cloudFiles: $<HTMLInputElement>("set-cloud-files").checked,
      });
      close();
    } catch (e) {
      fail(e);
    }
  };
  sheet.hidden = false;
  $("set-url").focus();
}

/** The server being changed in the form (its address), or null: the form adds one. */
let editing: string | null = null;

function editServer(server: Server | null) {
  editing = server?.baseUrl ?? null;
  $<HTMLInputElement>("set-url").value = server?.baseUrl ?? "";
  $<HTMLInputElement>("set-key").value = "";
  $<HTMLInputElement>("set-key").placeholder = server?.hasKey ? "Saved (type to change)" : "None";
  $<HTMLInputElement>("set-name").value = server?.name ?? "";
  $("set-url-label").textContent = server ? `Change ${server.name}` : "Add a server";
  $("set-add").textContent = server ? "Save" : "Add";
  $("set-new").hidden = !server;
}

async function saveServer() {
  const body: Record<string, unknown> = {
    baseUrl: $<HTMLInputElement>("set-url").value,
    name: $<HTMLInputElement>("set-name").value,
    was: editing,
  };
  const key = $<HTMLInputElement>("set-key").value;
  if (key) body.apiKey = key;
  await post("server-save", body);
  editServer(null);
}

/** The agents' part of the open Settings: the switches, which agents are ready, the adapters, where to reach them. */
function renderAgents() {
  if (!state || !$("set-agents-box")) return;
  const a = state.agents;
  $("set-agents-box").hidden = !a;
  if (!a) return;
  const { agents: on, agentsTailnet: shared } = state.settings;
  $<HTMLInputElement>("set-agents").checked = on;
  $<HTMLInputElement>("set-agents-tailnet").checked = shared;
  $<HTMLInputElement>("set-agents-tailnet").disabled = !on;
  const status = $("set-agents-status");
  const lines: string[] = [];
  if (a.adapters.installing) lines.push(`Getting the adapters… ${a.adapters.progress ?? ""}`);
  else if (!a.adapters.installed)
    lines.push("They need acp-chat's adapters first: about 80 MB, downloaded once.");
  if (on && a.state === "starting") lines.push("Starting…");
  if (on && a.state === "on")
    lines.push(
      a.agents.map((x) => (x.ready ? `${x.name}: ready` : `${x.name}: ${x.why ?? "not ready"}`)).join(" · "),
    );
  if (a.error) lines.push(a.error);
  status.textContent = lines.join("\n");
  status.classList.toggle("error", Boolean(a.error));
  $("set-adapters-row").hidden = a.adapters.installed || a.adapters.installing;
  const share = $("set-agents-share");
  const where = a.tailnet[0];
  share.textContent =
    on && shared && a.state === "on" && where && a.port
      ? `On your phone, add the server http://${where}:${a.port}/v1 (no key). Only devices signed in to your own Tailscale account get in.`
      : shared && on && a.state === "on"
        ? "Waiting for Tailscale: is it running on this computer?"
        : "Your phone can then use them while Llama Chat is open here. Only devices signed in to your own Tailscale account get in.";
}

/** The open Settings' part on other AIs' requests (`llama-chat ask`): the switches, their model, the skill. */
function renderAsk() {
  if (!state || !$("set-ask-box")) return;
  // only the app takes requests, not the browser mode
  $("set-ask-box").hidden = !state.agents;
  const s = state.settings;
  $<HTMLInputElement>("set-ask").checked = s.ask;
  $<HTMLInputElement>("set-ask-files").checked = s.askFiles;
  $("set-ask-more").hidden = !s.ask;
  const select = $<HTMLSelectElement>("set-ask-model");
  const now = s.askModel ? modelKey(s.askServer, s.askModel) : modelKey("", "");
  const options = [new Option("The one I picked", modelKey("", ""))];
  for (const m of state.models) {
    const { name, where } = label(m, state.models, AGENTS_SERVER);
    options.push(new Option(`${name} · ${where}`, modelKey(m.server, m.id)));
  }
  // its server isn't listing it now: still the one chosen
  if (!options.some((o) => o.value === now)) options.push(new Option(s.askModel, now));
  // not while it's open under the pointer
  if (document.activeElement !== select || select.value !== now) {
    select.replaceChildren(...options);
    select.value = now;
  }
  // the chosen model's own levels; "The one I picked" thinks as the window's Thinking menu says
  const m = state.models.find((m) => m.id === s.askModel && m.server === s.askServer);
  const e = m ? efforts(m) : null;
  $("set-ask-effort-row").hidden = !e?.options.length;
  const effort = $<HTMLSelectElement>("set-ask-effort");
  if (e && (document.activeElement !== effort || effort.value !== s.askEffort)) {
    effort.replaceChildren(
      new Option(`As in the window (${nameOf(e.current, e.onOff)})`, ""),
      ...e.options.filter(Boolean).map((o) => new Option(nameOf(o, e.onOff), o)),
    );
    effort.value = e.options.includes(s.askEffort) ? s.askEffort : "";
  }
  const skill = $<HTMLButtonElement>("set-ask-skill");
  skill.textContent = state.askSkill ? "The skill is added" : "Add the skill";
  skill.disabled = state.askSkill;
}

/** The servers in the open Settings, each with its number of models (or why it can't be reached). */
function renderServers() {
  if (!state) return;
  const { servers } = state.settings;
  const box = $("set-servers");
  if (!box) return;
  box.replaceChildren(
    ...servers.map((x) => {
      const row = el("div", "server");
      const text = el("div", "server-text");
      const name = el("strong");
      name.textContent = x.name;
      const count = state!.models.filter((m) => m.server === x.baseUrl).length;
      const detail = el("span", "hint");
      detail.textContent = `${x.baseUrl}${x.hasKey ? " · key saved" : ""}${count ? ` · ${count} model${count === 1 ? "" : "s"}` : ""}`;
      text.append(name, detail);
      const change = el("button", "ghost", "Change");
      change.onclick = () => editServer(x);
      const remove = el("button", "ghost", "Remove");
      remove.onclick = () => {
        if (!confirm(`Remove ${x.name} (${x.baseUrl})?`)) return;
        post("server-remove", { baseUrl: x.baseUrl })
          .then(() => editing === x.baseUrl && editServer(null))
          .catch(fail);
      };
      row.append(text, change, remove);
      return row;
    }),
  );
  if (!servers.length) box.append(el("p", "hint", "None yet: add your server's address below."));
  $("set-models").textContent = state.modelsError ?? "";
  $("set-models").classList.toggle("error", Boolean(state.modelsError));
}

$("new-chat").innerHTML = icon("plus");
$("new-chat").onclick = () => setOpen(null);
$("settings-button").innerHTML = icon("gear");
$("settings-button").onclick = openSettings;
const library = new Library($("library"), {
  post,
  fail,
  icon,
  runSkill: (name) => {
    const input = $<HTMLTextAreaElement>("input");
    input.value = `/${name} `;
    input.focus();
    input.dispatchEvent(new Event("input"));
  },
  openPage: (path) => void post("page-open", { path }).catch(fail),
});
$("library-button").innerHTML = icon("folder");
$("library-button").onclick = () => void library.open();
$("composer").onsubmit = (e) => {
  e.preventDefault();
  void submit();
};
// voice: click to speak, click again to have it written down in the composer (Esc while speaking drops it)
const recorder = new Recorder();
const voice = $<HTMLButtonElement>("voice");
voice.innerHTML = icon("mic");
recorder.onLevel = (level) => voice.style.setProperty("--level", String(level));
const voiceState = (s: "idle" | "listening" | "writing") => {
  voice.dataset.state = s;
  voice.title =
    s === "listening"
      ? "Listening: click when done (Esc drops it)"
      : s === "writing"
        ? "Writing it down…"
        : "Speak";
  voice.setAttribute("aria-pressed", String(s === "listening"));
  voice.disabled = s === "writing";
};
voiceState("idle");
voice.onclick = async () => {
  if (!recorder.recording) {
    try {
      await recorder.start();
      voiceState("listening");
    } catch (e) {
      fail(
        e instanceof Error && e.name === "NotAllowedError" ? new Error("The microphone can't be used") : e,
      );
    }
    return;
  }
  const audio = await recorder.stop();
  if (!audio) return voiceState("idle");
  voiceState("writing");
  try {
    let bin = "";
    for (let i = 0; i < audio.length; i += 0x8000)
      bin += String.fromCharCode(...audio.subarray(i, i + 0x8000));
    const { text } = await post<{ text: string }>("transcribe", { audio: btoa(bin) });
    if (text) {
      const input = $<HTMLTextAreaElement>("input");
      const at = input.selectionStart ?? input.value.length;
      const before = input.value.slice(0, at);
      const glue = before && !/\s$/.test(before) ? " " : "";
      input.value = before + glue + text + input.value.slice(input.selectionEnd ?? at);
      input.focus();
      input.selectionStart = input.selectionEnd = at + glue.length + text.length;
      input.dispatchEvent(new Event("input"));
    }
  } catch (e) {
    fail(e);
  } finally {
    voiceState("idle");
    renderComposer();
  }
};
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape" && recorder.recording) {
    e.stopPropagation();
    void recorder.stop().then(() => voiceState("idle"));
  }
});

$("attach").innerHTML = icon("clip");
$("attach").onclick = () => $("files").click();
$<HTMLInputElement>("files").onchange = (e) => {
  const f = e.target as HTMLInputElement;
  attach(f.files ?? []);
  f.value = "";
};
// a file dropped anywhere on the window, or an image pasted into the composer, is attached
window.addEventListener("drop", (e) => {
  if ($("settings").hidden) attach(e.dataTransfer?.files ?? []);
});
const input = $<HTMLTextAreaElement>("input");
input.onpaste = (e) => {
  const files = [...(e.clipboardData?.files ?? [])];
  if (!files.length) return;
  e.preventDefault();
  attach(files);
};
input.oninput = grow;
input.onkeydown = (e) => {
  // Enter sends, Shift+Enter is a new line; not while an input method is composing a word
  if (e.key === "Enter" && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    void submit();
  }
};
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape" && !$("settings").hidden) $("settings").hidden = true;
  else if (e.key === "Escape" && changing !== null && !library.isOpen) stopEditing();
  if (e.key === "Escape" && library.isOpen) library.close();
  // Ctrl+L: the library (files and skills)
  if (e.ctrlKey && e.key.toLowerCase() === "l") {
    e.preventDefault();
    if (library.isOpen) library.close();
    else void library.open();
  }
  // Ctrl+K: the model picker
  if (e.ctrlKey && e.key.toLowerCase() === "k" && $("settings").hidden) {
    e.preventDefault();
    if (picker.isOpen) picker.close();
    else picker.open();
  }
  if (e.ctrlKey && e.key.toLowerCase() === "n") {
    e.preventDefault();
    setOpen(null);
  }
  // Ctrl+F: search the chats
  if (e.ctrlKey && e.key.toLowerCase() === "f" && $("settings").hidden) {
    e.preventDefault();
    chatList.focusSearch();
  }
});

$("browser-button").innerHTML = icon("globe");
const panel = browserPanel({ get, post, icon, fail, chat: () => openId ?? "" });
void panel.view(openId ?? "").catch(fail);

const events = new EventSource("/api/events");
events.onmessage = (e) => {
  const c = JSON.parse(String(e.data)) as
    | { what: "state" }
    | { what: "library" }
    | { what: "browser" }
    | { what: "chat" | "open"; id: string };
  if (c.what === "state") loadState().catch(fail);
  else if (c.what === "browser") panel.refresh().catch(fail);
  else if (c.what === "library") void library.refresh();
  else if (c.what === "open") {
    // a notification was clicked: its chat, over whatever sheet was open
    if (library.isOpen) library.close();
    $("settings").hidden = true;
    setOpen(c.id);
  } else if (c.id === openId) void loadChat();
};
renderMessages();
if (openId) void loadChat();
