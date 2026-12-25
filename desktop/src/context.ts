// Keeping a chat inside its model's context, as on Android (Conversation.kt): tool results (web pages) are what
// fill a long chat. After each round of tools the model reads how full its context is (and, near the end, to
// answer with what it has); once the chat takes half the context, old results are cut to their start; and when
// the server refuses the request as too long, every result is cut and the model asked to answer now. What it thought
// before those steps goes with their results: it stays in the chat, but isn't sent any more. Sizes are
// guessed from the last answer's token count plus what came since, at about 3 characters a token.

import type { Message } from "./history.ts";

/** Results kept whole when old ones are cut. */
const KEEP_RESULTS = 3;

/** About how many tokens the chat takes: the last answer's count plus what came since; null when unknown. */
export function used(messages: Message[]): number | null {
  const at = messages.findLastIndex((m) => m.stats);
  if (at < 0) return null;
  const [, cached, prompt, predicted] = messages[at].stats!;
  const since = messages.slice(at + 1).reduce((n, m) => n + m.content.length + m.images.length * 9000, 0);
  return cached + prompt + predicted + Math.round(since / 3);
}

/**
 * Once the chat takes half the context, cuts all but the last few tool results to their start, saying what to
 * call again for the rest, and forgets what was thought before the steps they came from. A result is cut once, so
 * the server's prompt cache is read again only then.
 */
export function clearOld(messages: Message[], size: number) {
  const u = used(messages);
  if (!size || u === null || u * 2 < size) return;
  const calls = new Map(messages.flatMap((m) => m.toolCalls).map((c) => [c.id, c]));
  const results = messages.filter((m) => m.role === "Tool");
  const kept = new Set(results.slice(-KEEP_RESULTS).map((m) => m.toolCallId));
  forget(messages, (m) => !m.toolCalls.some((c) => kept.has(c.id)));
  for (const m of results.slice(0, -KEEP_RESULTS)) {
    if (m.content.length <= 1200) continue;
    const c = m.toolCallId ? calls.get(m.toolCallId) : undefined;
    const call = c ? `${c.name} ${c.arguments}`.slice(0, 300) : "the tool";
    m.content = `${m.content.slice(0, 300).trimEnd()}\n[…cleared to make room in the context: call ${call} again if you need the rest]`;
  }
}

/** What was thought before [these] steps isn't sent any more. */
function forget(messages: Message[], these: (m: Message) => boolean) {
  for (const m of messages) if (m.toolCalls.length && m.reasoning && these(m)) m.forgot = true;
}

/** Cuts every tool result to its start, and forgets the thinking: what's left of a full context. */
export function cutResults(messages: Message[]) {
  forget(messages, () => true);
  for (const m of messages)
    if (m.role === "Tool" && m.content.length > 800)
      m.content = `${m.content.slice(0, 600).trimEnd()}\n[…cut: the context was full]`;
}

/**
 * How full the context is after a round of tools, for the model to read (it stops browsing and answers before
 * it runs out); null while there's room enough not to mention it.
 */
export function budget(messages: Message[], size: number): string | null {
  const u = used(messages);
  if (!size || u === null) return null;
  const percent = Math.round((u * 100) / size);
  // room for two more results the size of the biggest so far, and the answer
  const biggest = Math.max(
    0,
    ...messages.filter((m) => m.role === "Tool").map((m) => Math.round(m.content.length / 3)),
  );
  const room = size - u;
  const said = `[Context: about ${u} of ${size} tokens used (${percent}%); your results take up to ${biggest} each`;
  if (room < 2 * biggest + 2000)
    return `${said}, so there's no room for more. Use no more tools: answer now with what you found.]`;
  return percent >= 40 ? `${said}.]` : null;
}

/** The server refused the request as longer than its context (llama-server's and OpenAI's wording), and the size it said. */
export function contextFull(error: string): { full: boolean; size: number | null } {
  const n = /context size \((\d+) tokens\)|maximum context length is (\d+)/.exec(error);
  return {
    full: /exceeds the available context|maximum context length|context length exceeded|too many tokens/i.test(
      error,
    ),
    size: n ? Number(n[1] ?? n[2]) : null,
  };
}

/** Added after the results are cut, so the model answers instead of calling for more. */
export const CUT_NOTE =
  "[Your context filled up, so earlier results were cut to their start. Use no more tools: answer now with what you found, and say what you couldn't check.]";
