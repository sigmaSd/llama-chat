// The agents (Claude Code, Codex, opencode) served on this computer by acp-chat's gateway, which Llama Chat runs
// while it is open and the user turned them on in Settings (off by default). The gateway runs in a process of
// its own (the shell's: shell/electron/agents.ts starts dist/app/agents-host.mjs from src/agents-host.ts), so a
// hang or crash in an agent can't take the window down; the core only sees this interface, and lists the
// gateway as one more server ("claude · this PC"). Sharing on the tailnet is a second switch, also off.

/** One agent the gateway can serve: ready when its program and its adapter are both there. */
export interface AgentInfo {
  id: string;
  name: string;
  ready: boolean;
  /** Why it isn't ready ("Claude Code isn't installed"), or null. */
  why: string | null;
}

export interface AgentsStatus {
  state: "off" | "starting" | "on" | "failed";
  /** The gateway's port on 127.0.0.1, while it runs. */
  port: number | null;
  /** Where the phone reaches it (this computer's tailnet name and addresses), while shared; else empty. */
  tailnet: string[];
  agents: AgentInfo[];
  /** The agents' adapters (acp-chat's, ~80 MB, downloaded once): whether they are there, and a download under way. */
  adapters: {
    installed: boolean;
    installing: boolean;
    progress: string | null;
    versions: Record<string, string>;
  };
  /** What went wrong last (starting, the download), or null. */
  error: string | null;
  /**
   * Goes up each time what the running gateway lists changes (an agent asked for its models, ~10 s for Claude:
   * after adapters are downloaded, or lists saved by an older gateway): the core lists the models again.
   */
  listed: number;
}

/** The shell's side: starts and stops the gateway's process, and downloads the adapters. */
export interface AgentsHost {
  /** Starts the gateway; already running, shares it on the tailnet or stops sharing ([tailnet]). */
  start(options: { tailnet: boolean }): Promise<void>;
  stop(): Promise<void>;
  installAdapters(): Promise<void>;
  /** Ends a chat's turn on the gateway at once (the user pressed Stop), rather than when its tool wait runs out. */
  cancel(conversation: string): Promise<void>;
  status(): AgentsStatus;
  onChange(listener: () => void): void;
}

/** The gateway's place in the server list: on this computer, no key. */
export const AGENTS_SERVER = "this PC";
export const agentsUrl = (port: number) => `http://127.0.0.1:${port}/v1`;
