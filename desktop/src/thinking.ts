// How hard a model thinks, as one choice per model: what the window's Thinking menu offers (app/ui/effort.ts),
// what it says, and what a request sends (core.ts). Offered only what really happens:
// - a model with efforts (meta.efforts): Default, then its levels least to most, then Off if it can stop thinking;
// - a model that can only think or not (its template reads enable_thinking, no levels): On and Off;
// - a model that can't stop thinking and has no levels (most agents), or doesn't think: nothing to choose.
// A model can stop thinking when its template reads enable_thinking (llama-server's chat_template_kwargs) or it
// has an effort that turns it off ("off": Qwen4; "none": Inkling 2). acp-chat's agents ignore enable_thinking.

/** The efforts that turn thinking off, as templates name them. */
export const OFF = ["off", "none"];

/** What the choice needs to know of a model. */
export interface Thinker {
  id: string;
  efforts?: string[];
  thinkingSwitch?: boolean;
}

/** The levels a model takes, least first, without the ones that turn thinking off. */
export const levels = (m: Thinker) => (m.efforts ?? []).filter((e) => !OFF.includes(e));

/** Its effort that turns thinking off ("off", "none"), if it has one. */
const offLevel = (m: Thinker) => (m.efforts ?? []).find((e) => OFF.includes(e));

/** Whether a model's thinking can really be turned off. */
export const canStop = (m: Thinker) => Boolean(m.thinkingSwitch || offLevel(m));

/**
 * The choices offered for a model, in order: "" (Default; for an on/off model, On), its levels, "off" when it can
 * stop thinking. Empty: nothing to choose (no menu).
 */
export function choices(m: Thinker): string[] {
  const l = levels(m);
  const off = canStop(m) ? ["off"] : [];
  if (l.length) return ["", ...l, ...off];
  return off.length ? ["", "off"] : [];
}

/** Only On and Off: no levels to pick between. */
export const onOff = (m: Thinker) => !levels(m).length && canStop(m);

/**
 * The model's choice now: the one picked for it (settings.efforts), if it still offers it; else, from the
 * Thinking switch that came before this menu (settings.thinking listed the models it was on for, off for the
 * others), Off where Off is offered; else Default.
 */
export function choiceFor(m: Thinker, picked: string | undefined, thinkingOn: string[] | null): string {
  const offered = choices(m);
  const p = picked !== undefined && OFF.includes(picked) ? "off" : picked;
  if (p !== undefined && offered.includes(p)) return p;
  if (p === undefined && thinkingOn && !thinkingOn.includes(m.id) && offered.includes("off")) return "off";
  return "";
}

/**
 * What a request sends for a choice: `thinking` for chat_template_kwargs.enable_thinking (left out for a model
 * whose template doesn't read it), `effort` for reasoning_effort (its off level when turned off).
 */
export function requestFor(m: Thinker, choice: string): { thinking?: boolean; effort?: string } {
  if (choice === "off" && canStop(m)) return { thinking: false, effort: offLevel(m) };
  const said = m.thinkingSwitch ? { thinking: true } : {};
  return levels(m).includes(choice) ? { ...said, effort: choice } : said;
}
