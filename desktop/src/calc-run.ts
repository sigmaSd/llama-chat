// The `calculate` tool's engine: the model's JavaScript, for exact sums and dates instead of working them out in
// its head (the Android app's Calc.kt). It runs in QuickJS compiled to WebAssembly, not in Node: nothing of this
// computer is reachable from it (no files, no network, no process), its memory is capped, and it is stopped
// after a few seconds. It runs in a worker thread (calc-worker.ts, started by calc.ts), so a long script
// doesn't hold the window and its server meanwhile.

import {
  newQuickJSWASMModuleFromVariant,
  type QuickJSWASMModule,
  shouldInterruptAfterDeadline,
} from "quickjs-emscripten-core";
import variant from "@jitl/quickjs-singlefile-mjs-release-sync";

let engine: Promise<QuickJSWASMModule> | undefined;

// console.log lines collected; the last expression's value shown as JSON (strings as they are)
const PRELUDE = `
var __out = [];
var __show = function (x) { if (typeof x === 'string') return x; try { var j = JSON.stringify(x); return j === undefined ? String(x) : j } catch (e) { return String(x) } };
var console = { log: function () { __out.push(Array.prototype.map.call(arguments, __show).join(' ')) } };
console.info = console.warn = console.error = console.log;
`;

/** Runs [code], stopped after [seconds]: what it printed, then "→ value" (or the value alone). Throws what went wrong. */
export async function run(code: string, seconds: number): Promise<string> {
  const qjs = await (engine ??= newQuickJSWASMModuleFromVariant(variant));
  const runtime = qjs.newRuntime();
  runtime.setMemoryLimit(64 << 20);
  runtime.setMaxStackSize(1 << 20);
  runtime.setInterruptHandler(shouldInterruptAfterDeadline(Date.now() + seconds * 1000));
  const vm = runtime.newContext();
  try {
    vm.unwrapResult(vm.evalCode(PRELUDE)).dispose();
    const result = vm.evalCode(code, "calculate.js");
    const outHandle = vm.unwrapResult(vm.evalCode("JSON.stringify(__out)"));
    const out = JSON.parse(vm.getString(outHandle)) as string[];
    outHandle.dispose();
    if (result.error) {
      const e = vm.dump(result.error) as { name?: string; message?: string } | string;
      result.error.dispose();
      let why = typeof e === "string" ? e : `${e.name ?? "Error"}: ${e.message ?? ""}`;
      if (/interrupted/i.test(why)) why = `it ran longer than ${seconds} seconds`;
      throw new Error(why + (out.length ? `\nPrinted before:\n${out.join("\n")}` : ""));
    }
    vm.setProp(vm.global, "__value", result.value);
    result.value.dispose();
    const shown = vm.unwrapResult(vm.evalCode("__value === undefined ? null : __show(__value)"));
    const value = vm.dump(shown) as string | null;
    shown.dispose();
    const lines = [...out, ...(value === null ? [] : [out.length ? `→ ${value}` : value])];
    return (lines.join("\n") || "(no value: end with the expression to return, or console.log it)").slice(
      0,
      12_000,
    );
  } finally {
    vm.dispose();
    runtime.dispose();
  }
}
