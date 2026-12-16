import { expect, test } from "vite-plus/test";
import { choiceFor, choices, onOff, requestFor } from "../src/thinking.ts";

const qwen4 = { id: "qwen4", efforts: ["off", "low", "high", "xhigh"], thinkingSwitch: true };
const qwen3 = { id: "qwen3", thinkingSwitch: true };
const sonnet = { id: "claude/sonnet", efforts: ["low", "medium", "high", "max"] };
const gemma = { id: "gemma" };

test("thinking: only what the model really does is offered", () => {
  expect(choices(qwen4)).toEqual(["", "low", "high", "xhigh", "off"]);
  // on or off only
  expect(choices(qwen3)).toEqual(["", "off"]);
  expect(onOff(qwen3)).toBe(true);
  // an agent: its levels, no Off (it ignores enable_thinking)
  expect(choices(sonnet)).toEqual(["", "low", "medium", "high", "max"]);
  expect(onOff(sonnet)).toBe(false);
  // an off level alone turns thinking off, without the template's switch
  expect(choices({ id: "inkling", efforts: ["none", "low", "high"] })).toEqual(["", "low", "high", "off"]);
  // no thinking to choose
  expect(choices(gemma)).toEqual([]);
});

test("thinking: what a request sends for each choice", () => {
  expect(requestFor(qwen4, "off")).toEqual({ thinking: false, effort: "off" });
  expect(requestFor(qwen4, "high")).toEqual({ thinking: true, effort: "high" });
  expect(requestFor(qwen4, "")).toEqual({ thinking: true });
  expect(requestFor({ id: "inkling", efforts: ["none", "low"] }, "off")).toEqual({
    thinking: false,
    effort: "none",
  });
  expect(requestFor(qwen3, "off")).toEqual({ thinking: false });
  expect(requestFor(sonnet, "high")).toEqual({ effort: "high" });
  // Off isn't offered to an agent: nothing pretends to turn it off
  expect(requestFor(sonnet, "off")).toEqual({});
  expect(requestFor(gemma, "")).toEqual({});
});

test("thinking: the choice remembered, else the old Thinking switch's, else Default", () => {
  expect(choiceFor(qwen4, "high", null)).toBe("high");
  // a level the model no longer offers: Default
  expect(choiceFor(qwen4, "medium", null)).toBe("");
  // the switch was off for it: Off where Off exists, else Default
  expect(choiceFor(qwen3, undefined, [])).toBe("off");
  expect(choiceFor(sonnet, undefined, [])).toBe("");
  // it was on: Default
  expect(choiceFor(qwen3, undefined, ["qwen3"])).toBe("");
  // picked since (even Default): the switch no longer counts
  expect(choiceFor(qwen3, "", [])).toBe("");
  // a new install: Default
  expect(choiceFor(qwen3, undefined, null)).toBe("");
});
