// The worker thread `calculate` runs in (calc.ts starts one per call): it runs the code it is sent with
// calc-run.ts and posts back the result or what went wrong. Packed into its own file (vite.config.ts `pack`).

import { parentPort } from "node:worker_threads";
import { run } from "./calc-run.ts";

parentPort?.once("message", ({ code, seconds }: { code: string; seconds: number }) => {
  run(code, seconds).then(
    (result) => parentPort?.postMessage({ result }),
    (e: unknown) => parentPort?.postMessage({ error: e instanceof Error ? e.message : String(e) }),
  );
});
