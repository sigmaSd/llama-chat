// How long an answer goes on by itself, as on Android (Steps.kt): a step is one turn of the model, with the
// tools it calls in it.

import type { Message } from "./history.ts";

/** In a chat: it pauses there, tools kept, until the user lets it go on (Core.goOn). */
export const PAUSE = 100;

/** With nobody to ask (a scheduled task): the last one has no tools, so it ends in an answer. */
export const ALONE = 50;

export const LAST_NOTE =
  "[The steps for this answer are used up, so it has no more tools: answer now with what you have, and say what is left undone.]";

/** What a call made without tools gets. */
export const NOT_RUN = "Not run: this answer has no more tools.";

/** The steps taken since the user's last message. */
export function taken(messages: Pick<Message, "role" | "auto">[]): number {
  const from = messages.findLastIndex((m) => m.role === "User" && !m.auto);
  return messages.slice(from + 1).filter((m) => m.role === "Assistant").length;
}

const TIMES = 3;
const WINDOW = 10;

/** The latest calls of an answer, to tell a model that goes in circles: same call, same result, again and again. */
export class Repeats {
  #seen: string[] = [];

  /** What to add to the call's result, once it's the third time among the last ten calls; null before. */
  note(call: { name: string; arguments: string; result: string }, images: string[] = []): string | null {
    const key = JSON.stringify([call.name, call.arguments.trim(), call.result, images]);
    this.#seen = [...this.#seen, key].slice(-WINDOW);
    const times = this.#seen.filter((k) => k === key).length;
    if (times < TIMES) return null;
    return `[You made this same call ${times} times lately and got the same result each time. Don't make it again: try something else, or answer with what you have.]`;
  }
}
