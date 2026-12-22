// The settings, in <data>/settings.json. The servers' API keys are kept encrypted when the shell can
// (Electron's safeStorage: the system keyring), the way the Android app keeps them in the Android Keystore;
// without one (tests, the browser mode) they are written as they are.

import { readFileSync, writeFileSync } from "node:fs";

export type Theme = "auto" | "light" | "dark";

/** A server the models come from: llamatop's gateway, acp-chat's gateway, llama-server… */
export interface Server {
  /** Where it runs, shown after each of its models ("Qwen4-35B-A3B · pc"): the host's name unless given one. */
  name: string;
  /** Its address, with its /v1 (llamatop's gateway: http://<pc>.<tailnet>.ts.net:9931/v1). Tells servers apart. */
  baseUrl: string;
  apiKey: string;
}

export interface Settings {
  servers: Server[];
  /** The model requests go to; empty until one is picked (or the first one listed is taken). */
  model: string;
  /** The address of the server [model] is on (two servers may list the same model). */
  server: string;
  /**
   * The Thinking switch that came before the Thinking menu: the models it was on for (off for the others), or
   * null (a file without it). Read only for the models nothing was picked for since (src/thinking.ts choiceFor).
   */
  thinking: string[] | null;
  /** The thinking picked for each model (model → "high", "off"…; "" its Default, or On); absent: none yet. */
  efforts: Record<string, string>;
  /** The user's own instructions, put on top of the system prompt. */
  instructions: string;
  theme: Theme;
  /** The user's SearXNG for web searches (its address); empty: DuckDuckGo. */
  searxng: string;
  /** Claude Code, Codex and opencode served while Llama Chat is open (src/agents.ts); off by default. */
  agents: boolean;
  /** …and shared with the user's own devices on their tailnet (Tailscale); off by default. */
  agentsTailnet: boolean;
  /** Cloud models get the tools that read and change the user's files and skills (src/tools.ts PRIVATE). */
  cloudFiles: boolean;
  /** Other programs may ask the user's models (`llama-chat ask`, src/ask.ts); off by default. */
  ask: boolean;
  /** The model that answers them when they name none, and its server; empty: the one picked in the window. */
  askModel: string;
  askServer: string;
  /** How hard that model thinks for them when they don't say; empty: as picked for it in the window. */
  askEffort: string;
  /** They may also use the user's files, clipboard and reminders; off by default. */
  askFiles: boolean;
}

export const defaults: Settings = {
  servers: [],
  model: "",
  server: "",
  thinking: null,
  efforts: {},
  instructions: "",
  theme: "auto",
  searxng: "",
  agents: false,
  agentsTailnet: false,
  cloudFiles: false,
  ask: false,
  askModel: "",
  askServer: "",
  askEffort: "",
  askFiles: false,
};

/** A server's name from its address: the host's first label ("my-pc.tailnet.ts.net" → "my-pc"), an IP whole. */
export function serverName(baseUrl: string): string {
  const host = baseUrl
    .trim()
    .replace(/^\w+:\/\//, "")
    .split(/[/?#]/)[0]
    .replace(/:\d+$/, "");
  if (!host) return "server";
  if (/^[\d.]+$/.test(host) || host.startsWith("[")) return host;
  return host.split(".")[0];
}

/** Encrypts and decrypts the keys (the shell's safeStorage); absent, the keys are stored as they are. */
export interface Protect {
  encrypt(text: string): Promise<string>;
  decrypt(text: string): Promise<string>;
}

/** A key as stored: `apiKeyProtected` (encrypted) or `apiKey`. A keyring that changed gives "": asked again. */
async function readKey(raw: Record<string, unknown>, protect?: Protect): Promise<string> {
  if (typeof raw.apiKeyProtected === "string" && protect) {
    try {
      return await protect.decrypt(raw.apiKeyProtected);
    } catch {
      return "";
    }
  }
  return typeof raw.apiKey === "string" ? raw.apiKey : "";
}

/**
 * The settings from the file, cleaned: anything missing or of the wrong type gets its default. A file from
 * before the list (one `baseUrl` and its key) gives a list of one.
 */
export async function readSettings(file: string, protect?: Protect): Promise<Settings> {
  let raw: Record<string, unknown> = {};
  try {
    raw = JSON.parse(readFileSync(file, "utf8")) as Record<string, unknown>;
  } catch {
    /* first start */
  }
  const str = (k: string) => (typeof raw[k] === "string" ? (raw[k] as string) : "");
  const listed = Array.isArray(raw.servers)
    ? raw.servers.filter((x): x is Record<string, unknown> => typeof x === "object" && x !== null)
    : str("baseUrl")
      ? [raw]
      : [];
  const servers: Server[] = [];
  for (const x of listed) {
    const baseUrl = typeof x.baseUrl === "string" ? x.baseUrl.trim() : "";
    if (!baseUrl || servers.some((s) => s.baseUrl === baseUrl)) continue;
    const name = typeof x.name === "string" && x.name.trim() ? x.name.trim() : serverName(baseUrl);
    servers.push({ name, baseUrl, apiKey: await readKey(x, protect) });
  }
  const theme = raw.theme === "light" || raw.theme === "dark" ? raw.theme : "auto";
  return {
    servers,
    model: str("model"),
    // an old file's model is on its one server
    server: str("server") || (str("model") && servers.length === 1 ? servers[0].baseUrl : ""),
    thinking: Array.isArray(raw.thinking) ? raw.thinking.map(String) : null,
    efforts:
      typeof raw.efforts === "object" && raw.efforts !== null && !Array.isArray(raw.efforts)
        ? Object.fromEntries(
            Object.entries(raw.efforts).filter((e): e is [string, string] => typeof e[1] === "string"),
          )
        : {},
    instructions: str("instructions"),
    theme,
    searxng: str("searxng"),
    agents: raw.agents === true,
    agentsTailnet: raw.agentsTailnet === true,
    cloudFiles: raw.cloudFiles === true,
    ask: raw.ask === true,
    askModel: str("askModel"),
    askServer: str("askServer"),
    askEffort: str("askEffort"),
    askFiles: raw.askFiles === true,
  };
}

export async function writeSettings(file: string, s: Settings, protect?: Protect) {
  const servers = await Promise.all(
    s.servers.map(async ({ apiKey, ...rest }) =>
      protect && apiKey ? { ...rest, apiKeyProtected: await protect.encrypt(apiKey) } : { ...rest, apiKey },
    ),
  );
  writeFileSync(file, JSON.stringify({ ...s, servers }, null, 2));
}
