// A stand-in OpenAI-compatible server (llamatop's gateway, llama-server): lists models with llamatop's meta, and
// streams a chat completion as server-sent events, the reasoning first, then the text in pieces, then timings.
// It keeps the requests it got, for the tests to look at.

import { createServer, type IncomingMessage } from "node:http";

export interface Fake {
  url: string;
  /** `conversation`, `oneShot`: the x-conversation and x-one-shot headers (acp-chat's gateway reads them). */
  requests: {
    path: string;
    auth: string;
    body: Record<string, unknown>;
    conversation?: string;
    oneShot?: string;
  }[];
  close: () => void;
}

export interface FakeOptions {
  /** The words of every answer (one SSE event each). */
  words?: string[];
  reasoning?: string;
  /** Refuse chat_template_kwargs as OpenAI's API does (400 naming it). */
  strict?: boolean;
  /** Refuse reasoning_content in a message (400 naming it). */
  noReasoning?: boolean;
  /** Think this before calling the tools. */
  thought?: string;
  key?: string;
  /** Wait this long between words (ms). */
  delay?: number;
  /** Called (in pieces) when the chat's last message is the user's, before any words; answered after the results. */
  toolCalls?: { name: string; arguments: string }[];
  /** Call the tools on every request, even after their results and when offered none (a model that won't stop). */
  stubborn?: boolean;
  /** Refuse tools as llama-server without --jinja does. */
  noTools?: boolean;
  /** What /v1/models lists (llamatop's: qwen not ready, gemma ready, whisper for speech). */
  models?: {
    id: string;
    owned_by?: string;
    meta?: Record<string, unknown>;
    labels?: string[];
    architecture?: Record<string, unknown>;
  }[];
  /** Refuse this chat request (counting from 1) as longer than the context, as llama-server does. */
  fullAt?: number;
  /** llama-server's /props chat_template (served only when given). */
  template?: string;
}

const LLAMATOP_MODELS = [
  { id: "qwen", meta: { ready: false, n_ctx: 32768 } },
  { id: "gemma", meta: { ready: true, n_ctx: 8192 } },
  { id: "whisper", meta: { ready: true, kind: "transcribe" } },
];

const read = (req: IncomingMessage) =>
  new Promise<string>((done) => {
    let s = "";
    req.on("data", (c: Buffer) => (s += c.toString()));
    req.on("end", () => done(s));
  });

export async function fakeServer(o: FakeOptions = {}): Promise<Fake> {
  const requests: Fake["requests"] = [];
  const server = createServer((req, res) => {
    void (async () => {
      const text = await read(req);
      // a form (speech to write down) is kept as its text, under "form"
      const form = (req.headers["content-type"] ?? "").startsWith("multipart/");
      const body = form ? { form: text } : text ? (JSON.parse(text) as Record<string, unknown>) : {};
      const auth = req.headers.authorization ?? "";
      const header = (name: string) => {
        const value = req.headers[name];
        return typeof value === "string" ? value : undefined;
      };
      requests.push({
        path: req.url ?? "",
        auth,
        body,
        conversation: header("x-conversation"),
        oneShot: header("x-one-shot"),
      });
      if (o.key && auth !== `Bearer ${o.key}`) {
        res.writeHead(401, { "content-type": "application/json" });
        return res.end(JSON.stringify({ error: { message: "Invalid API key" } }));
      }
      if (req.url === "/v1/models") {
        res.writeHead(200, { "content-type": "application/json" });
        return res.end(JSON.stringify({ data: o.models ?? LLAMATOP_MODELS }));
      }
      if (req.url === "/v1/audio/transcriptions") {
        res.writeHead(200, { "content-type": "application/json" });
        return res.end(JSON.stringify({ text: " Remind me to call Sami at five. " }));
      }
      if (req.url === "/props" && o.template !== undefined) {
        res.writeHead(200, { "content-type": "application/json" });
        return res.end(JSON.stringify({ chat_template: o.template }));
      }
      if (req.url !== "/v1/chat/completions") {
        res.writeHead(404);
        return res.end();
      }
      if (o.fullAt && requests.filter((r) => r.path === "/v1/chat/completions").length === o.fullAt) {
        res.writeHead(400, { "content-type": "application/json" });
        return res.end(
          JSON.stringify({
            error: {
              code: 400,
              type: "exceed_context_size_error",
              message:
                "the request (9000 tokens) exceeds the available context size (8192 tokens), try increasing it",
            },
          }),
        );
      }
      if (o.strict && "chat_template_kwargs" in body) {
        res.writeHead(400, { "content-type": "application/json" });
        return res.end(
          JSON.stringify({ error: { message: "Unrecognized request argument: chat_template_kwargs" } }),
        );
      }
      if (o.noReasoning && text.includes('"reasoning_content"')) {
        res.writeHead(400, { "content-type": "application/json" });
        return res.end(
          JSON.stringify({
            error: { message: "messages.2.reasoning_content: Extra inputs are not permitted" },
          }),
        );
      }
      if (o.noTools && "tools" in body) {
        res.writeHead(500, { "content-type": "application/json" });
        return res.end(JSON.stringify({ error: { message: "tools param requires --jinja flag" } }));
      }
      res.writeHead(200, { "content-type": "text/event-stream" });
      const send = (x: unknown) => res.write(`data: ${JSON.stringify(x)}\n\n`);
      const messages = (body.messages ?? []) as { role: string }[];
      if (o.toolCalls && (o.stubborn || ("tools" in body && messages.at(-1)?.role === "user"))) {
        if (o.thought) send({ choices: [{ delta: { reasoning_content: o.thought } }] });
        for (const [index, c] of o.toolCalls.entries()) {
          const half = Math.floor(c.arguments.length / 2);
          send({
            choices: [
              {
                delta: {
                  tool_calls: [
                    {
                      index,
                      id: `t${index}`,
                      function: { name: c.name, arguments: c.arguments.slice(0, half) },
                    },
                  ],
                },
              },
            ],
          });
          send({
            choices: [
              { delta: { tool_calls: [{ index, function: { arguments: c.arguments.slice(half) } }] } },
            ],
          });
        }
        send({ choices: [{ delta: {}, finish_reason: "tool_calls" }] });
        return res.end("data: [DONE]\n\n");
      }
      if (o.reasoning) send({ choices: [{ delta: { reasoning_content: o.reasoning } }] });
      for (const w of o.words ?? ["Hello", " there", "!"]) {
        if (o.delay) await new Promise((r) => setTimeout(r, o.delay));
        if (res.destroyed) return;
        send({ choices: [{ delta: { content: w } }] });
      }
      send({
        choices: [{ delta: {}, finish_reason: "stop" }],
        timings: { predicted_per_second: 42.5, cache_n: 10, prompt_n: 20, predicted_n: 3 },
      });
      res.end("data: [DONE]\n\n");
    })();
  });
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  const addr = server.address();
  const port = typeof addr === "object" && addr ? addr.port : 0;
  return {
    url: `http://127.0.0.1:${port}/v1`,
    requests,
    close: () => {
      server.closeAllConnections();
      server.close();
    },
  };
}
