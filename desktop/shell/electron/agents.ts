// The agents' gateway (src/agents.ts) in an Electron utility process of its own (agents-host.ts, packed as
// dist/app/agents-host.mjs): started when the user turns the agents on or downloads their adapters, ended
// when they're turned off or Llama Chat quits, so nothing of it outlives the app. A crash in it shows as
// "failed" in Settings; the window and the chats go on.

import { type UtilityProcess, utilityProcess } from "electron";
import { fileURLToPath } from "node:url";
import type { AgentsHost, AgentsStatus } from "../../src/agents.ts";
import { INSIDE } from "../../src/cli.ts";
import { agentsStatus } from "./agents-status.ts";

/** What the host process says: its status, a line for the journal, or the end of a request. */
export type FromHost =
  | { type: "status"; status: AgentsStatus }
  | { type: "log"; line: string }
  | { type: "done"; id: number; error?: string };

/** What it is asked: start or stop the gateway, download the adapters, end a chat's turn. */
export type ToHost = { id: number } & (
  | { type: "start"; tailnet: boolean; dir: string }
  | { type: "stop" }
  | { type: "install" }
  | { type: "cancel"; conversation: string }
);

/** The shell's AgentsHost: [dir] is where the gateway keeps its state and its agents' empty working folder. */
export function agentsHost(dir: string): AgentsHost {
  let child: UtilityProcess | null = null;
  /** The process stop() is ending: its exit isn't a failure. */
  let ending: UtilityProcess | null = null;
  // read again from the folders whenever the process isn't there to say
  const off = (error: string | null = null): AgentsStatus =>
    agentsStatus({
      state: error ? "failed" : "off",
      port: null,
      tailnet: [],
      installing: false,
      progress: null,
      error,
      listed: 0,
    });
  let status = off();
  let next = 0;
  const waiting = new Map<number, { done: () => void; fail: (e: Error) => void }>();
  const listeners: (() => void)[] = [];
  const changed = (s: AgentsStatus) => {
    status = s;
    for (const l of listeners) l();
  };

  function spawn(): UtilityProcess {
    if (child) return child;
    const file = fileURLToPath(new URL("./agents-host.mjs", import.meta.url));
    const c = utilityProcess.fork(file, [], {
      serviceName: "Llama Chat agents",
      stdio: "pipe",
      // an agent run here can't ask Llama Chat in turn (`llama-chat ask` refuses): it could go round forever
      env: { ...process.env, [INSIDE]: "1" },
    });
    c.stdout?.on("data", (b: Buffer) => console.log(`[agents] ${b.toString().trimEnd()}`));
    c.stderr?.on("data", (b: Buffer) => console.error(`[agents] ${b.toString().trimEnd()}`));
    c.on("message", (m: FromHost) => {
      if (m.type === "status") changed(m.status);
      else if (m.type === "log") console.log(`[agents] ${m.line}`);
      else {
        const w = waiting.get(m.id);
        waiting.delete(m.id);
        if (m.error === undefined) w?.done();
        else w?.fail(new Error(m.error));
      }
    });
    c.on("exit", (code) => {
      if (child !== c) return;
      child = null;
      for (const w of waiting.values()) w.fail(new Error("The agents' process ended"));
      waiting.clear();
      // ended by stop(): off; on its own: failed, with what is known
      changed(
        ending === c || code === 0
          ? off()
          : off(`The agents' process stopped (code ${code}): see journal.log`),
      );
    });
    child = c;
    return c;
  }

  function ask(m: { type: ToHost["type"] } & Record<string, unknown>): Promise<void> {
    const c = spawn();
    const id = ++next;
    return new Promise((done, fail) => {
      waiting.set(id, { done, fail });
      c.postMessage({ ...m, id });
    });
  }

  return {
    start: (o) => ask({ type: "start", tailnet: o.tailnet, dir }),
    async stop() {
      const c = child;
      if (!c) return changed(off());
      // the gateway closes its listeners and its agents, then the process goes
      await ask({ type: "stop" }).catch(() => {});
      ending = c;
      if (child === c) c.kill();
    },
    installAdapters: () => ask({ type: "install" }),
    cancel: (conversation) => (child ? ask({ type: "cancel", conversation }) : Promise.resolve()),
    status: () => status,
    onChange: (l) => void listeners.push(l),
  };
}
