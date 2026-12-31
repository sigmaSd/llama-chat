// The OpenAI-compatible server the chats go to: llamatop's gateway, llama-server, Ollama, vLLM, a hosted API…
// Lists its models and streams chat completions (server-sent events). The desktop twin of the Android app's
// Gateway.kt: the same requests, the same llamatop extras (a model's meta.ready, meta.n_ctx, meta.kind), the
// same fallback for servers that refuse `chat_template_kwargs`. Each request says which chat it belongs to
// (`x-conversation`) or that it stands alone (`x-one-shot`: a title): acp-chat's gateway keeps an agent's
// session per chat by them, other servers ignore them.

/**
 * A model the server lists: a chat model, or by its kind a speech-to-text model ("transcribe"), a voice ("speak")
 * or one that does something else, such as pictures ("other"). llamatop tags them, Lemonade labels them.
 */
export interface Model {
  id: string;
  ready: boolean;
  context: number;
  kind: string;
  /**
   * The efforts it takes (`reasoning_effort`), least first, as the server lists them in `meta.efforts`
   * (acp-chat's agents; llamatop's runs, from their templates); empty when it lists none. "off" or "none" among
   * them is the one that turns thinking off.
   */
  efforts: string[];
  /**
   * Its template reads `chat_template_kwargs.enable_thinking`, so its thinking can be turned on and off: llamatop
   * lists it (`meta.enable_thinking`, from the template it scans); a llama-server serving one model is asked for
   * its template (/props).
   */
  thinkingSwitch: boolean;
  /** Who serves it (`owned_by`): "llamatop", "acp-chat"…, or "". */
  owner: string;
  /** acp-chat's agents: the agent's name for the model ("Sonnet"), and its line about it; else "". */
  title: string;
  description: string;
  /** acp-chat's agents: whose model it is ("claude"); "" elsewhere. */
  agent: string;
  /** An agent's own entry ("claude"): the model a session opens with ("sonnet"), when the gateway knows. */
  opens: string;
}

/** It can be chatted with. */
export const isChat = (m: { kind: string }): boolean => !["transcribe", "speak", "other"].includes(m.kind);

const OTHER_JOBS =
  "image video 3d audio-generation embeddings embedding reranking classification classifier".split(" ");

/**
 * What a Lemonade model does, by its labels, as Lemonade itself decides it: "chat" wins, and one that names no job
 * chats (versions before August 2026 didn't label chat models).
 */
function kindOf(labels: unknown): string {
  const has = (l: string) => Array.isArray(labels) && labels.includes(l);
  if (has("chat")) return "chat";
  if (has("transcription")) return "transcribe";
  if (has("tts")) return "speak";
  return OTHER_JOBS.some(has) ? "other" : "chat";
}

/** A lone llama-server's voice says that its model gives sound only. */
function soundOnly(m: { architecture?: { output_modalities?: unknown } }): boolean {
  const gives = m.architecture?.output_modalities;
  return Array.isArray(gives) && gives.length === 1 && gives[0] === "audio";
}

/** llama-server's timings: how fast it wrote, and how much of the prompt came from its cache. */
export interface Stats {
  perSecond: number;
  cached: number;
  prompt: number;
  predicted: number;
}

export type Event =
  | { type: "text"; reasoning?: string; content?: string }
  /** A piece of a tool call: its name and id come first, its arguments (JSON text) in pieces. */
  | { type: "tool"; index: number; id?: string; name?: string; arguments?: string }
  | ({ type: "stats" } & Stats);

/** A message as the server takes it. */
export interface ApiMessage {
  role: "system" | "user" | "assistant" | "tool";
  content: string | ({ type: "text"; text: string } | { type: "image_url"; image_url: { url: string } })[];
  /** What the model thought before calling the tools: without it, it works out again why it called them. */
  reasoning_content?: string;
  tool_calls?: { id: string; type: "function"; function: { name: string; arguments: string } }[];
  tool_call_id?: string;
}

/** Where to reach the server. */
export interface Endpoint {
  baseUrl: string;
  apiKey: string;
}

/** A failure to show as it is: the server's own message, or what to check. */
export class GatewayError extends Error {}

const host = (e: Endpoint) => e.baseUrl.replace(/^\w+:\/\//, "").split("/")[0];

function url(e: Endpoint, path: string): string {
  const base = e.baseUrl.trim().replace(/\/+$/, "");
  if (!base) throw new GatewayError("No server yet: add its address in Settings");
  return base + path;
}

function headers(e: Endpoint): Record<string, string> {
  const h: Record<string, string> = { "content-type": "application/json" };
  if (e.apiKey.trim()) h.authorization = `Bearer ${e.apiKey.trim()}`;
  return h;
}

/** What to check when the server can't be reached at all (fetch only says "fetch failed"). */
function friendly(e: Endpoint, err: unknown): Error {
  if (err instanceof GatewayError || (err instanceof Error && err.name === "AbortError")) return err;
  const code = String((err as { cause?: { code?: string } })?.cause?.code ?? "");
  if (code === "ENOTFOUND" || code === "EAI_AGAIN")
    return new GatewayError(
      `Can't find ${host(e)}: check the address (and Tailscale, for an address on your tailnet)`,
    );
  if (code === "ECONNREFUSED" || code === "EHOSTUNREACH" || code === "ENETUNREACH")
    return new GatewayError(
      `Can't reach ${host(e)}: is the server running, and reachable from this computer?`,
    );
  if (code.includes("TIMEOUT")) return new GatewayError(`${host(e)} didn't answer in time`);
  return new GatewayError(`Can't reach ${host(e)}: ${err instanceof Error ? err.message : String(err)}`);
}

/** The server's own error message, from its JSON when it sent one. */
function failure(status: number, text: string): GatewayError {
  let message = "";
  try {
    const e = (JSON.parse(text) as { error?: unknown }).error;
    message =
      typeof e === "object" && e ? String((e as { message?: unknown }).message ?? "") : String(e ?? "");
  } catch {
    /* not JSON: the text itself */
  }
  return new GatewayError(`${status}: ${message.trim() || text.slice(0, 300)}`);
}

const textOf = (v: unknown) => (typeof v === "string" ? v : "");

/** Efforts from the least to the most; others after them, as they come (a template lists them any way). */
const ORDER = ["minimal", "low", "medium", "high", "xhigh", "max"];
const rank = (effort: string) => (ORDER.indexOf(effort) + ORDER.length + 1) % (ORDER.length + 1);

/** A llama-server's chat template, from its /props (at the server's root, beside /v1); "" when it won't say. */
async function template(e: Endpoint, signal?: AbortSignal): Promise<string> {
  try {
    const root = e.baseUrl.replace(/\/+$/, "").replace(/\/v1$/, "");
    const r = await fetch(`${root}/props`, {
      headers: headers(e),
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(3000)]) : AbortSignal.timeout(3000),
    });
    if (!r.ok) return "";
    return textOf(((await r.json()) as { chat_template?: unknown }).chat_template);
  } catch {
    return ""; /* not llama-server, or too slow: nothing known of its thinking */
  }
}

/** The efforts a template accepts, as llamatop reads them: a list (`reasoning_effort not in ('xhigh', 'high', 'low',
 * 'off')`, Qwen4) or the keys of a map (`reasoning_effort_map = {'low': 8, 'high': 256}`, Muse Glimmer). */
function templateEfforts(t: string): string[] {
  const found = new Set<string>();
  for (const m of t.matchAll(/reasoning_effort\s+(?:not\s+)?in\s*[([]([^)\]]*)[)\]]/g))
    for (const q of m[1].matchAll(/['"]([\w-]+)['"]/g)) found.add(q[1]);
  for (const m of t.matchAll(/reasoning_effort\w*\s*=\s*\{([^}]*)\}/g))
    for (const q of m[1].matchAll(/['"]([\w-]+)['"]\s*:/g)) found.add(q[1]);
  return [...found];
}

export class Gateway {
  /** Servers that refused `chat_template_kwargs`, by address: asked without it from then on. */
  #noTemplateKwargs = new Set<string>();
  /** Servers that refused tools (llama-server without --jinja), by address: asked without them from then on. */
  #noTools = new Set<string>();
  /** Servers that refused `reasoning_effort`, by address. */
  #noEffort = new Set<string>();
  /** Servers that refused `reasoning_content` in the messages, by address. */
  #noReasoning = new Set<string>();

  /** Speech written down by the server's speech-to-text model (OpenAI's /audio/transcriptions), as Android's. */
  async transcribe(
    e: Endpoint,
    wav: Uint8Array,
    model: string,
    language = "",
    signal?: AbortSignal,
  ): Promise<string> {
    const form = new FormData();
    form.append("file", new Blob([new Uint8Array(wav)], { type: "audio/wav" }), "speech.wav");
    if (model) form.append("model", model);
    if (language) form.append("language", language);
    const { "content-type": _json, ...auth } = headers(e);
    let r: Response;
    try {
      r = await fetch(url(e, "/audio/transcriptions"), { method: "POST", headers: auth, body: form, signal });
    } catch (err) {
      throw friendly(e, err);
    }
    const text = await r.text();
    if (!r.ok) throw failure(r.status, text);
    return String((JSON.parse(text) as { text?: unknown }).text ?? "").trim();
  }

  async models(e: Endpoint, signal?: AbortSignal): Promise<Model[]> {
    let r: Response;
    try {
      r = await fetch(url(e, "/models"), { headers: headers(e), signal });
    } catch (err) {
      throw friendly(e, err);
    }
    const text = await r.text();
    if (!r.ok) throw failure(r.status, text);
    const data = (JSON.parse(text) as { data?: unknown[] }).data ?? [];
    const models = data.map((x) => {
      const m = x as {
        id: string;
        owned_by?: unknown;
        labels?: unknown;
        architecture?: { output_modalities?: unknown };
        meta?: {
          ready?: boolean;
          n_ctx?: number;
          kind?: string;
          efforts?: unknown;
          title?: unknown;
          description?: unknown;
          agent?: unknown;
          model?: unknown;
          enable_thinking?: unknown;
        };
      };
      // "default" is no effort sent: the window's own Default
      const efforts = (Array.isArray(m.meta?.efforts) ? m.meta.efforts : []).filter((e) => e !== "default");
      return {
        id: String(m.id),
        ready: m.meta?.ready ?? true,
        context: m.meta?.n_ctx ?? 0,
        kind:
          m.meta?.kind || (m.owned_by === "lemonade" ? kindOf(m.labels) : soundOnly(m) ? "speak" : "chat"),
        efforts: efforts
          .filter((e): e is string => typeof e === "string" && e !== "")
          .sort((a, b) => rank(a) - rank(b)),
        owner: typeof m.owned_by === "string" ? m.owned_by : "",
        title: textOf(m.meta?.title),
        description: textOf(m.meta?.description),
        agent: textOf(m.meta?.agent),
        opens: textOf(m.meta?.model),
        thinkingSwitch: m.meta?.enable_thinking === true,
      };
    });
    // llama-server on its own (one model, owned by "llamacpp") lists nothing of its template: its /props has it
    const only = models.length === 1 ? models[0] : null;
    if (only?.owner === "llamacpp" && !only.efforts.length && !only.thinkingSwitch) {
      const t = await template(e, signal);
      only.thinkingSwitch = /\benable_thinking\b/.test(t);
      only.efforts = templateEfforts(t).sort((a, b) => rank(a) - rank(b));
    }
    return models;
  }

  /**
   * Streams a chat completion. Thinking is turned on or off through the chat template (llama-server, vLLM,
   * SGLang…); a server that refuses the unknown field (OpenAI's own API) is asked again without it. An effort
   * goes as `reasoning_effort` (OpenAI's field, acp-chat's agents) and in the template's arguments too (where
   * llama.cpp's templates read it: Qwen4's).
   */
  async *stream(
    e: Endpoint,
    request: {
      model: string;
      messages: ApiMessage[];
      /** enable_thinking, for a template that reads it; left out: the model's own. */
      thinking?: boolean;
      /** The effort ("low", "high"…, or the model's "off"); none: the model's own. */
      effort?: string;
      tools?: unknown[];
      /** The chat's id (x-conversation). */
      conversation?: string;
      /** A request on its own, outside any chat (x-one-shot): a chat's title. */
      oneShot?: boolean;
    },
    signal?: AbortSignal,
  ): AsyncGenerator<Event> {
    const plain = () => request.messages.map((m) => ({ ...m, reasoning_content: undefined }));
    const thoughts = request.messages.some((m) => m.reasoning_content) && !this.#noReasoning.has(e.baseUrl);
    const body: Record<string, unknown> = {
      model: request.model,
      stream: true,
      messages: thoughts ? request.messages : plain(),
    };
    const kwargs = {
      ...(request.thinking !== undefined ? { enable_thinking: request.thinking } : {}),
      ...(request.effort ? { reasoning_effort: request.effort } : {}),
    };
    if (Object.keys(kwargs).length && !this.#noTemplateKwargs.has(e.baseUrl))
      body.chat_template_kwargs = kwargs;
    if (request.effort && !this.#noEffort.has(e.baseUrl)) body.reasoning_effort = request.effort;
    if (request.tools?.length && !this.#noTools.has(e.baseUrl)) body.tools = request.tools;
    const sent = {
      ...headers(e),
      ...(request.conversation ? { "x-conversation": request.conversation } : {}),
      ...(request.oneShot ? { "x-one-shot": "1" } : {}),
    };
    const send = async () => {
      try {
        return await fetch(url(e, "/chat/completions"), {
          method: "POST",
          headers: sent,
          body: JSON.stringify(body),
          signal,
        });
      } catch (err) {
        throw friendly(e, err);
      }
    };
    let r = await send();
    // a field the server refuses: asked again without it (each once)
    // (llama-server refuses tools without --jinja with a 500)
    for (let i = 0; i < 4 && r.status >= 400 && r.status <= 500; i++) {
      const text = await r.text();
      if ("reasoning_effort" in body && text.includes("reasoning_effort")) {
        this.#noEffort.add(e.baseUrl);
        delete body.reasoning_effort;
      } else if ("chat_template_kwargs" in body && text.includes("chat_template_kwargs")) {
        this.#noTemplateKwargs.add(e.baseUrl);
        delete body.chat_template_kwargs;
      } else if (thoughts && !this.#noReasoning.has(e.baseUrl) && text.includes("reasoning_content")) {
        this.#noReasoning.add(e.baseUrl);
        body.messages = plain();
      } else if ("tools" in body && /tool/i.test(text)) {
        this.#noTools.add(e.baseUrl);
        delete body.tools;
      } else throw failure(r.status, text);
      r = await send();
    }
    if (!r.ok || !r.body) throw failure(r.status, await r.text());

    const decoder = new TextDecoder();
    let buffer = "";
    for await (const chunk of r.body as unknown as AsyncIterable<Uint8Array>) {
      buffer += decoder.decode(chunk, { stream: true });
      let nl: number;
      while ((nl = buffer.indexOf("\n")) >= 0) {
        const line = buffer.slice(0, nl).trim();
        buffer = buffer.slice(nl + 1);
        if (!line.startsWith("data:")) continue;
        const data = line.slice(5).trim();
        if (data === "[DONE]") return;
        yield* parse(data);
      }
    }
  }
}

/** The events in one server-sent event's JSON. */
export function* parse(data: string): Generator<Event> {
  const j = JSON.parse(data) as {
    error?: { message?: string };
    choices?: {
      delta?: {
        content?: string | null;
        reasoning_content?: string | null;
        tool_calls?: { index?: number; id?: string; function?: { name?: string; arguments?: string } }[];
      };
    }[];
    timings?: { predicted_per_second?: number; cache_n?: number; prompt_n?: number; predicted_n?: number };
  };
  if (j.error) throw new GatewayError(j.error.message || data);
  const delta = j.choices?.[0]?.delta;
  if (delta) {
    const reasoning = delta.reasoning_content ?? undefined;
    const content = delta.content ?? undefined;
    if (reasoning || content) yield { type: "text", reasoning, content };
    for (const [k, t] of (delta.tool_calls ?? []).entries())
      yield {
        type: "tool",
        index: t.index ?? k,
        id: t.id,
        name: t.function?.name,
        arguments: t.function?.arguments,
      };
  }
  if (j.timings)
    yield {
      type: "stats",
      perSecond: j.timings.predicted_per_second ?? 0,
      cached: j.timings.cache_n ?? 0,
      prompt: j.timings.prompt_n ?? 0,
      predicted: j.timings.predicted_n ?? 0,
    };
}
