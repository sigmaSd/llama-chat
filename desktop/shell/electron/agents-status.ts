// What Settings shows of the agents (src/agents.ts AgentsStatus), read from acp-chat's folders: which agents
// can answer, and whether the adapters are there. Used by the agents' process (agents-host.ts) after every
// change, and by the main process (agents.ts) while that process isn't running.

import { adapters, adaptersFolder, agentStatus } from "@sigmasd/acp-chat";
import type { AgentsStatus } from "../../src/agents.ts";

export interface Running {
  state: AgentsStatus["state"];
  port: number | null;
  tailnet: string[];
  installing: boolean;
  progress: string | null;
  error: string | null;
  listed: number;
}

export function agentsStatus(r: Running): AgentsStatus {
  const folder = adaptersFolder();
  const installed = adapters(folder);
  const agents = agentStatus({ folder }).map((a) => ({
    id: a.id,
    name: a.label,
    ready: a.available,
    why: a.available
      ? null
      : !a.program
        ? `not installed${a.install ? ` (${a.install})` : ""}`
        : "its adapter is missing",
  }));
  return {
    state: r.state,
    port: r.port,
    tailnet: r.tailnet,
    agents,
    adapters: {
      installed: installed.every((a) => a.installed !== null),
      installing: r.installing,
      progress: r.progress,
      versions: Object.fromEntries(installed.flatMap((a) => (a.installed ? [[a.package, a.installed]] : []))),
    },
    error: r.error,
    listed: r.listed,
  };
}
