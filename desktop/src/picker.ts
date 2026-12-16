// What the window's model picker lists (app/ui/picker.ts draws it): the models in sections by where they come
// from, each with a short name, so hundreds of them stay readable. A server's models make one section (titled
// "llamatop" for llamatop's runs, else the server's name); the agents' gateway (src/agents.ts) makes one per
// agent (Claude, Codex, opencode), its model ids being "<agent>" or "<agent>/<model>". A section with many
// models whose ids name a provider ("opencode/deepseek/…", OpenRouter's "openai/…") puts them in a folder per
// provider. The models used last come first; a search keeps only the models matching every word typed.
// Pure: no DOM, tested in tests/picker.test.ts.

/** A model as the window has it (core.ts Listed). */
export interface PickerModel {
  id: string;
  /** Its server's address, and the server's name. */
  server: string;
  where: string;
  ready: boolean;
  owner?: string;
}

/** One model to pick: [key] tells it apart (its server and id), [name] is what the row shows. */
export interface Row {
  key: string;
  name: string;
  /** Small and muted after the name: "starts when asked"; in Recent, where it comes from. */
  note: string;
  model: PickerModel;
}

/** A provider's models in a section, shown closed until opened (or while searching). */
export interface Folder {
  key: string;
  title: string;
  rows: Row[];
}

export interface Section {
  key: string;
  title: string;
  /** Muted after the title: the server's name when the title is something else ("llamatop · pc"). */
  note: string;
  rows: Row[];
  folders: Folder[];
}

/** The agents' names, by the first part of their model ids. */
const AGENT_NAMES: Record<string, string> = {
  claude: "Claude",
  codex: "Codex",
  opencode: "opencode",
};

/** A section with more models than this puts those whose ids name a provider in folders. */
const FOLDER_ABOVE = 12;

/** How many models Recent shows. */
export const RECENT = 5;

/** A model's key: its server's address and its id (two servers may list the same model). */
export const modelKey = (server: string, id: string) => JSON.stringify([server, id]);

/** Where a model goes: its section, its folder (if it has a provider), and its name there. */
function place(m: PickerModel, agentsServer: string) {
  const parts = m.id.split("/");
  if (m.where === agentsServer) {
    const agent = parts[0];
    const rest = parts.slice(1);
    return {
      section: {
        key: `${m.server} ${agent}`,
        title: AGENT_NAMES[agent] ?? agent,
        note: agentsServer,
      },
      folder: rest.length > 1 ? rest[0] : "",
      // the agent alone: its own model, as it's set up
      name: rest.length > 1 ? rest.slice(1).join("/") : rest[0] || "As set up",
      short: rest.length ? rest.join("/") : `${AGENT_NAMES[agent] ?? agent}, as set up`,
    };
  }
  const llamatop = m.owner === "llamatop";
  return {
    section: {
      key: m.server,
      title: llamatop ? "llamatop" : m.where,
      note: llamatop && m.where !== "llamatop" ? m.where : "",
    },
    folder: parts.length > 1 ? parts[0] : "",
    name: parts.length > 1 ? parts.slice(1).join("/") : m.id,
    short: m.id,
  };
}

/** The words of a search, lowercased. */
const words = (query: string) => query.toLowerCase().split(/\s+/).filter(Boolean);

/**
 * The picker's sections, in the models' order. [recent] are model keys, the last used first; [query] keeps only
 * the models whose name, provider or section has every word of it (and leaves Recent out).
 */
export function sections(
  models: PickerModel[],
  options: { agentsServer: string; recent?: string[]; query?: string },
): Section[] {
  const want = words(options.query ?? "");
  const found = new Map<string, Section & { loose: Row[]; byFolder: Map<string, Row[]> }>();
  const byKey = new Map<string, { row: Row; title: string }>();
  for (const m of models) {
    const p = place(m, options.agentsServer);
    const key = modelKey(m.server, m.id);
    const note = m.ready ? "" : "starts when asked";
    const haystack = `${p.section.title} ${p.section.note} ${p.folder} ${p.name} ${m.id}`.toLowerCase();
    byKey.set(key, { row: { key, name: p.short, note, model: m }, title: p.section.title });
    if (!want.every((w) => haystack.includes(w))) continue;
    let s = found.get(p.section.key);
    if (!s) {
      s = { ...p.section, rows: [], folders: [], loose: [], byFolder: new Map() };
      found.set(p.section.key, s);
    }
    const row = { key, name: p.name, note, model: m };
    if (!p.folder) s.loose.push(row);
    else {
      const list = s.byFolder.get(p.folder) ?? [];
      list.push(row);
      s.byFolder.set(p.folder, list);
    }
  }
  const out: Section[] = [];
  if (!want.length && options.recent?.length) {
    const rows = options.recent
      .map((k) => byKey.get(k))
      .filter((x) => x !== undefined)
      .slice(0, RECENT)
      .map(({ row, title }) => ({ ...row, note: [title, row.note].filter(Boolean).join(" · ") }));
    if (rows.length) out.push({ key: "recent", title: "Recent", note: "", rows, folders: [] });
  }
  for (const s of found.values()) {
    const count = s.loose.length + [...s.byFolder.values()].reduce((n, l) => n + l.length, 0);
    // a few models with providers in their ids stay a plain list, with the provider in their names
    const folders = count > FOLDER_ABOVE || s.note === options.agentsServer;
    const rows = [...s.loose];
    const list: Folder[] = [];
    for (const [title, folderRows] of s.byFolder) {
      if (folders && (s.note === options.agentsServer || folderRows.length > 1))
        list.push({ key: `${s.key} ${title}`, title, rows: folderRows });
      else rows.push(...folderRows.map((r) => ({ ...r, name: `${title}/${r.name}` })));
    }
    out.push({ key: s.key, title: s.title, note: s.note, rows, folders: list });
  }
  return out;
}

/** [recent] with [key] put first, at most [RECENT] kept. */
export function used(recent: string[], key: string): string[] {
  return [key, ...recent.filter((k) => k !== key)].slice(0, RECENT * 2);
}

/** What the picker's button shows for a model: its name, and where it comes from. */
export function label(m: PickerModel, agentsServer: string): { name: string; where: string } {
  const p = place(m, agentsServer);
  return {
    name: p.short,
    where:
      p.section.note && p.section.note !== agentsServer
        ? `${p.section.title} · ${p.section.note}`
        : p.section.title,
  };
}
