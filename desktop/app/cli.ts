// The `llama-chat ask`, `wait`, `models`… command (src/cli.ts): packed as dist/app/cli.mjs, and run as it is from
// the checkout (tools/install-dev.ts). Plain Node, never Electron.

import process from "node:process";
import { main } from "../src/cli.ts";

const write = (to: { write: (text: string) => unknown }) => (text: string) =>
  void to.write(text.endsWith("\n") ? text : `${text}\n`);
// whoever read the output is gone: nothing left to do
process.stdout.on("error", () => process.exit(0));

process.exitCode = await main(process.argv.slice(2), {
  out: write(process.stdout),
  err: write(process.stderr),
  stdin: async () => {
    let text = "";
    process.stdin.setEncoding("utf8");
    for await (const c of process.stdin) text += c as string;
    return text;
  },
  env: process.env,
});
