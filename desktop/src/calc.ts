// The `calculate` tool: runs the model's JavaScript in QuickJS (calc-run.ts), in a worker thread of its own
// (calc-worker.ts), so a script that runs its full 3 seconds doesn't hold the window and the server meanwhile.
// QuickJS stops a script past its deadline itself; the thread is also ended from here a little later, in case
// it doesn't.

import { Worker } from "node:worker_threads";

const SECONDS = 3;

/**
 * The worker's file: beside this one when run as TypeScript (tests, `vp dev`); packed, calc-worker.mjs beside
 * electron.mjs, outside the asar archive with the chunks it loads (builder.yml asarUnpack: a worker thread
 * can't load from it).
 */
function workerFile(): URL {
  const here = import.meta.url;
  if (here.endsWith(".ts")) return new URL("./calc-worker.ts", here);
  return new URL(new URL("./calc-worker.mjs", here).href.replace("/app.asar/", "/app.asar.unpacked/"));
}

/** Runs [code]: what it printed, then "→ value" (or the value alone). Throws what went wrong. */
export function calculate(code: string): Promise<string> {
  return new Promise((done, fail) => {
    const worker = new Worker(workerFile());
    const end = () => {
      clearTimeout(timer);
      void worker.terminate();
    };
    const timer = setTimeout(
      () => {
        end();
        fail(new Error(`it ran longer than ${SECONDS} seconds`));
      },
      (SECONDS + 2) * 1000,
    );
    worker.once("message", (m: { result?: string; error?: string }) => {
      end();
      if (m.error !== undefined) fail(new Error(m.error));
      else done(m.result ?? "");
    });
    worker.once("error", (e) => {
      end();
      fail(e);
    });
    worker.postMessage({ code, seconds: SECONDS });
  });
}
