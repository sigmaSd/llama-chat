import { expect, test } from "vite-plus/test";
import { budget, clearOld, contextFull, cutResults } from "../src/context.ts";
import { type Message, message } from "../src/history.ts";

/** A chat whose last answer counted [tokens], then tool results of these lengths. */
function chat(tokens: number, results: number[]): Message[] {
  const answer = message("Assistant", "", {
    stats: [10, 0, tokens, 0],
    toolCalls: results.map((_, i) => ({
      id: `t${i}`,
      name: "read_page",
      arguments: `{"url":"https://x/${i}"}`,
      state: "Done" as const,
      result: "",
      browser: false,
      page: null,
    })),
  });
  return [
    message("User", "q"),
    answer,
    ...results.map((n, i) => message("Tool", "w".repeat(n), { toolCallId: `t${i}` })),
  ];
}

test("context: the model is told how full it is, and to answer when there's no room for more", () => {
  expect(budget(chat(1000, [300]), 32768)).toBeNull();
  expect(budget(chat(14000, [3000]), 32768)).toMatch(
    /^\[Context: about 15000 of 32768 tokens used \(46%\); your results take up to 1000 each\.\]$/,
  );
  expect(budget(chat(28000, [6000]), 32768)).toMatch(/no room for more\. Use no more tools/);
  // unknown size or count: nothing said
  expect(budget(chat(28000, [6000]), 0)).toBeNull();
});

test("context: past half, all but the last three results are cut to their start, saying what to call again", () => {
  const m = chat(20000, [3000, 3000, 3000, 3000, 500]);
  clearOld(m, 32768);
  const results = m.filter((x) => x.role === "Tool").map((x) => x.content);
  expect(results[0]).toMatch(
    /^w{300}\n\[…cleared to make room in the context: call read_page \{"url":"https:\/\/x\/0"\} again if you need the rest\]$/,
  );
  expect(results[1]).toMatch(/cleared/);
  expect(results.slice(2).map((r) => r.length)).toEqual([3000, 3000, 500]);
  // under half: nothing cut
  const small = chat(1000, [3000, 3000, 3000, 3000]);
  clearOld(small, 32768);
  expect(small.filter((x) => x.role === "Tool").every((x) => x.content.length === 3000)).toBe(true);
});

test("context: the thinking of the steps whose results are cut isn't sent any more, but stays in the chat", () => {
  const steps = () => {
    const m = [message("User", "q")];
    for (let i = 0; i < 5; i++) {
      const [, answer, result] = chat(20000, [3000]);
      answer.toolCalls[0].id = `s${i}`;
      m.push({ ...answer, reasoning: "why" }, { ...result, toolCallId: `s${i}` });
    }
    return m;
  };
  const forgotten = (m: Message[]) => m.filter((x) => x.role === "Assistant").map((x) => !!x.forgot);
  const m = steps();
  clearOld(m, 32768);
  expect(forgotten(m)).toEqual([true, true, false, false, false]);
  expect(m[1].reasoning).toBe("why");
  const full = steps();
  cutResults(full);
  expect(forgotten(full)).toEqual([true, true, true, true, true]);
});

test("context: a server's refusal for length is recognised, with the size it says", () => {
  expect(
    contextFull(
      "400: the request (9000 tokens) exceeds the available context size (8192 tokens), try increasing it",
    ),
  ).toEqual({ full: true, size: 8192 });
  expect(contextFull("This model's maximum context length is 128000 tokens")).toEqual({
    full: true,
    size: 128000,
  });
  expect(contextFull("500: model failed to load")).toEqual({ full: false, size: null });
});
