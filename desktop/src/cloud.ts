// Whether a model runs in someone's cloud, and whose: the window warns before a chat that stayed on the
// user's own computers goes to one (app/ui/main.ts), and the tools that read the user's data are kept from
// them unless the user lets them (core.ts). Local: the user's own computers (this one, the LAN, their tailnet).
// Cloud: acp-chat's agents (Claude, Codex, opencode's providers: they run the model at their company, wherever
// the gateway runs), and any server on a public address (a hosted API).

/** What it takes to place a model. */
export interface Placed {
  id: string;
  /** Who serves it: "acp-chat" for the agents. */
  owner?: string;
  /** acp-chat's agents: whose model it is ("claude"). */
  agent?: string;
  /** Its server's address. */
  server: string;
}

const COMPANIES: Record<string, string> = {
  claude: "Anthropic",
  anthropic: "Anthropic",
  codex: "OpenAI",
  openai: "OpenAI",
  gemini: "Google",
  google: "Google",
  deepseek: "DeepSeek",
  openrouter: "OpenRouter",
  mistral: "Mistral",
  xai: "xAI",
  groq: "Groq",
  moonshotai: "Moonshot AI",
  zai: "Z.ai",
};

/** opencode's providers that are the user's own computers. */
const LOCAL_PROVIDERS = ["ollama", "lmstudio", "llamatop", "llama.cpp", "llamacpp", "local", "vllm"];

/** True for an address on the user's own computers: this one, a private network, their tailnet. */
export function localHost(host: string): boolean {
  const h = host.toLowerCase().replace(/^\[|\]$/g, "");
  if (h === "localhost" || h.endsWith(".localhost") || h === "::1" || h.startsWith("127.")) return true;
  if (h.endsWith(".ts.net") || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa"))
    return true;
  if (!h.includes(".") && !h.includes(":")) return true; // a bare name: MagicDNS, the LAN
  const ip = h.split(".").map(Number);
  if (ip.length === 4 && ip.every((n) => Number.isInteger(n) && n >= 0 && n <= 255)) {
    const [a, b] = ip;
    return (
      a === 10 ||
      (a === 172 && b >= 16 && b <= 31) ||
      (a === 192 && b === 168) ||
      (a === 100 && b >= 64 && b <= 127)
    );
  }
  return h.includes(":") && (/^f[cd]/.test(h) || h.startsWith("fe80:")); // IPv6 private and link-local
}

/**
 * Whose cloud the model runs in ("Anthropic", "api.example.com"), or "" when it runs on the user's own
 * computers.
 */
export function cloudOf(m: Placed): string {
  const agent = m.agent || (m.owner === "acp-chat" ? m.id.split("/")[0] : "");
  if (agent) {
    if (agent !== "opencode") return COMPANIES[agent] ?? capital(agent);
    // opencode/<provider>/<model>: the provider's cloud, unless it is the user's own server
    const provider = m.id.split("/")[1] ?? "";
    if (!provider || LOCAL_PROVIDERS.includes(provider.toLowerCase()))
      return provider ? "" : "opencode's provider";
    return COMPANIES[provider.toLowerCase()] ?? capital(provider);
  }
  try {
    const host = new URL(m.server).hostname;
    return localHost(host) ? "" : host;
  } catch {
    return "";
  }
}

const capital = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);
