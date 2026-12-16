// What the window's model picker lists (app/ui/picker.ts draws it): the models in sections by where they come
// from, each under the name a person knows it by, so hundreds of them stay readable.
//   - A server's models make one section, titled "llamatop" for llamatop's runs, else the server's name. When
//     some of its models aren't running, the ones that are say "loaded" (the rest start when asked, as usual).
//   - acp-chat's gateway (src/agents.ts) makes a section per agent (Claude, Codex, opencode). Its model ids are
//     "<agent>" (a session as the agent opens one) or "<agent>/<model>". The first row is the agent's default,
//     with the model it resolves to when that's known ("Your default · Sonnet 5"); the agent's own "default"
//     model, the same thing, isn't listed again. Models are shown by the agent's name for them ("Opus"), else
//     their id; Claude's full ids ("claude-opus-4-8", the versions behind its aliases) go in "Other versions".
//   - Many models whose ids name a provider ("opencode/deepseek/…", OpenRouter's "openai/…") go in a folder per
//     provider.
// The models used last come first ("Recent"); a search keeps the models whose name, id, description or section
// has every word typed. Pure: no DOM, tested in tests/picker.test.ts.

/** A model as the window has it (core.ts Listed, src/gateway.ts Model). */
export interface PickerModel {
  id: string;
  /** Its server's address, and the server's name. */
  server: string;
  where: string;
  ready: boolean;
  owner?: string;
  /** acp-chat's agents: the agent's name for it, its line about it, the agent, and (its own entry) the model a session opens with. */
  title?: string;
  description?: string;
  agent?: string;
  opens?: string;
  efforts?: string[];
}

/** One model to pick: [key] tells it apart (its server and id), [name] is what the row shows. */
export interface Row {
  key: string;
  name: string;
  /** Muted after the name: in Recent, where it comes from; else nothing. */
  note: string;
  /** Running already, in a section where some models aren't (llamatop's). */
  loaded: boolean;
  model: PickerModel;
}

/** Models shown closed until opened (or while searching): a provider's, or an agent's other versions. */
export interface Folder {
  key: string;
  title: string;
  rows: Row[];
}

export interface Section {
  key: string;
  title: string;
  /** Muted after the title: where it runs ("127.0.0.1", "this PC"). */
  note: string;
  rows: Row[];
  folders: Folder[];
}

/** The agents' names, by their ids. */
const AGENT_NAMES: Record<string, string> = {
  claude: "Claude",
  codex: "Codex",
  opencode: "opencode",
};

/** A section with more models than this puts those whose ids name a provider in folders. */
const FOLDER_ABOVE = 12;

/** How many models Recent shows. */
export const RECENT = 5;

/** The folder of an agent's full model ids. */
export const VERSIONS = "Other versions";

/** A model's key: its server's address and its id (two servers may list the same model). */
export const modelKey = (server: string, id: string) => JSON.stringify([server, id]);

const agentOf = (m: PickerModel) => m.agent || m.id.split("/")[0];
/** An agent's model's own part of the id ("claude/sonnet" → "sonnet"; "" for the agent's own entry). */
const rest = (m: PickerModel) => m.id.slice(agentOf(m).length + 1);
const capital = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

/** What a model is called: the agent's name for it, else a one-word alias capitalised ("opus" → "Opus"), else its id. */
function nameOf(m: PickerModel, id: string): string {
  if (m.title && !/^default\b/i.test(m.title)) return m.title;
  return /^[a-z]+$/.test(id) ? capital(id) : id;
}

/**
 * The model an agent's default resolves to, as a name: the title of the model a session opens with (the
 * gateway's `opens` and its title on the agent's own entry: "Opus 5.5"), else that model's name in the list,
 * else what the agent's "default" model says of itself (Claude's description is the model: "Opus 5.5"; older
 * ones said "Use the default model (currently Sonnet 5)"); "" when unknown.
 */
function resolved(agent: PickerModel, models: PickerModel[]): string {
  const of = (id: string) => models.find((m) => m.where === agent.where && m.id === id);
  const prefix = agentOf(agent);
  const titled = (t?: string) => (t && !/^default\b/i.test(t) ? t : "");
  if (agent.opens && agent.opens !== "default") {
    if (titled(agent.title)) return withoutProvider(agent.title!, agent.opens);
    const m = of(`${prefix}/${agent.opens}`);
    return m ? nameOf(m, agent.opens) : nameOf({ ...agent, title: "" }, agent.opens);
  }
  const said = of(`${prefix}/default`)?.description || agent.description || "";
  const currently = /currently\s+([^)·,;]+?)\s*(?:[)·,;]|\.\s|\.$|$)/i.exec(said)?.[1]?.trim();
  if (currently) return currently;
  // a short description is the model's name ("Opus 5.5"); a sentence isn't
  return said && said.length <= 32 && !/[.!?]$/.test(said) ? said : "";
}

/** An opencode model's title without its provider ("deepseek/DeepSeek V4 Pro" → "DeepSeek V4 Pro"). */
function withoutProvider(title: string, id: string): string {
  const provider = id.includes("/") ? id.split("/")[0] : "";
  return provider && title.startsWith(`${provider}/`) ? title.slice(provider.length + 1) : title;
}

interface Place {
  section: { key: string; title: string; note: string };
  folder: string;
  /** Its name in its section, and on the button and in Recent (with where it is). */
  name: string;
  label: string;
  /** Not listed (an agent's "default", shown as its own entry). */
  hidden: boolean;
  agent: boolean;
}

/** Where a model goes: its section, its folder, its names. */
function place(m: PickerModel, models: PickerModel[], agentsServer: string): Place {
  if (m.where === agentsServer) {
    const agent = agentOf(m);
    const title = AGENT_NAMES[agent] ?? capital(agent);
    const own = rest(m);
    const section = { key: `${m.server} ${agent}`, title, note: agentsServer };
    if (!own) {
      const to = resolved(m, models);
      return {
        section,
        folder: "",
        name: to ? `Your default · ${to}` : "Your default",
        label: to || `${title}'s default`,
        hidden: false,
        agent: true,
      };
    }
    const hasOwnEntry = models.some((x) => x.where === m.where && x.id === agent);
    const hidden = own === "default" && hasOwnEntry;
    const parts = own.split("/");
    if (parts.length > 1) {
      // a provider's model (opencode's): the agent's name for it, else its id, with the provider on the button
      const id = parts.slice(1).join("/");
      const titled = m.title && !/^default\b/i.test(m.title) ? withoutProvider(m.title, own) : "";
      return { section, folder: parts[0], name: titled || id, label: titled || own, hidden, agent: true };
    }
    const name = own === "default" ? "Your default" : nameOf(m, own);
    // the versions behind the aliases ("claude-opus-4-8" behind "opus")
    const version = own.startsWith(`${agent}-`);
    return { section, folder: version ? VERSIONS : "", name, label: name, hidden, agent: true };
  }
  const llamatop = m.owner === "llamatop";
  const parts = m.id.split("/");
  return {
    section: {
      key: m.server,
      title: llamatop ? "llamatop" : m.where,
      note: llamatop && m.where !== "llamatop" ? m.where : "",
    },
    folder: parts.length > 1 ? parts[0] : "",
    name: parts.length > 1 ? parts.slice(1).join("/") : m.id,
    label: m.id,
    hidden: false,
    agent: false,
  };
}

/** The words of a search, lowercased. */
const words = (query: string) => query.toLowerCase().split(/\s+/).filter(Boolean);

/**
 * The picker's sections, in the models' order. [recent] are model keys, the last used first; [query] keeps only
 * the models whose name, id, description, provider or section has every word of it (and leaves Recent out).
 */
export function sections(
  models: PickerModel[],
  options: { agentsServer: string; recent?: string[]; query?: string },
): Section[] {
  const want = words(options.query ?? "");
  const found = new Map<
    string,
    Section & { loose: Row[]; byFolder: Map<string, Row[]>; agent: boolean; all: Row[] }
  >();
  const byKey = new Map<string, { row: Row; label: string; title: string }>();
  for (const m of models) {
    const p = place(m, models, options.agentsServer);
    if (p.hidden) continue;
    const key = modelKey(m.server, m.id);
    const row: Row = { key, name: p.name, note: "", loaded: false, model: m };
    byKey.set(key, { row, label: p.label, title: p.section.title });
    let s = found.get(p.section.key);
    if (!s) {
      s = { ...p.section, rows: [], folders: [], loose: [], byFolder: new Map(), agent: p.agent, all: [] };
      found.set(p.section.key, s);
    }
    s.all.push(row);
    const haystack =
      `${p.section.title} ${p.folder} ${p.name} ${m.id} ${m.title ?? ""} ${m.description ?? ""}`.toLowerCase();
    if (!want.every((w) => haystack.includes(w))) continue;
    if (!p.folder) s.loose.push(row);
    else {
      const list = s.byFolder.get(p.folder) ?? [];
      list.push(row);
      s.byFolder.set(p.folder, list);
    }
  }
  // "loaded" only says something where some models aren't
  for (const s of found.values())
    if (s.all.some((r) => !r.model.ready)) for (const r of s.all) r.loaded = r.model.ready;
  const out: Section[] = [];
  if (!want.length && options.recent?.length) {
    const rows = options.recent
      .map((k) => byKey.get(k))
      .filter((x) => x !== undefined)
      .slice(0, RECENT)
      .map(({ row, label, title }) => ({ ...row, name: label, note: title }));
    if (rows.length) out.push({ key: "recent", title: "Recent", note: "", rows, folders: [] });
  }
  for (const s of found.values()) {
    const rows = [...s.loose];
    const list: Folder[] = [];
    const count = rows.length + [...s.byFolder.values()].reduce((n, l) => n + l.length, 0);
    for (const [title, folderRows] of s.byFolder) {
      // an agent's providers and versions are always folders; a server's providers only among many models
      if (s.agent || (count > FOLDER_ABOVE && folderRows.length > 1))
        list.push({ key: `${s.key} ${title}`, title, rows: folderRows });
      else rows.push(...folderRows.map((r) => ({ ...r, name: `${title}/${r.name}` })));
    }
    // an agent's versions last, after its providers
    list.sort((a, b) => Number(a.title === VERSIONS) - Number(b.title === VERSIONS));
    if (rows.length || list.length)
      out.push({ key: s.key, title: s.title, note: s.note, rows, folders: list });
  }
  return out;
}

/** [recent] with [key] put first, a few more than [RECENT] kept (some may not be listed now). */
export function used(recent: string[], key: string): string[] {
  return [key, ...recent.filter((k) => k !== key)].slice(0, RECENT * 2);
}

/** What the picker's button shows for a model: its name, and where it comes from. */
export function label(
  m: PickerModel,
  models: PickerModel[],
  agentsServer: string,
): { name: string; where: string } {
  const p = place(m, models, agentsServer);
  return {
    name: p.label,
    where:
      p.section.note && p.section.note !== agentsServer
        ? `${p.section.title} · ${p.section.note}`
        : p.section.title,
  };
}

const EFFORT_NAMES: Record<string, string> = {
  minimal: "Minimal",
  low: "Low",
  medium: "Medium",
  high: "High",
  xhigh: "Extra high",
  max: "Max",
  ultra: "Ultra",
};
/** An effort as the window shows it ("xhigh" → "Extra high"; "" → "Default"). */
export const effortName = (e: string) => (e ? (EFFORT_NAMES[e] ?? capital(e)) : "Default");

/** The efforts that turn thinking off (the Thinking switch does that): not offered as efforts. */
export const OFF = ["off", "none"];
