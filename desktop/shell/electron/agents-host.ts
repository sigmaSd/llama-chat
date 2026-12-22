// The agents' process: an Electron utility process (started by agents.ts, packed as dist/app/agents-host.mjs)
// running acp-chat's gateway (@sigmasd/acp-chat) on 127.0.0.1:9932, and on the user's tailnet while they
// share it. It downloads the agents' adapters when asked, and says its status after every change. The adapters
// and npm's script run on this process's executable as Node (acp-chat's `node` option), so the user needs no
// Node of their own.

import { type Gateway, gateway, gatewayAgents, installAdapters } from "@sigmasd/acp-chat";
import { mkdirSync } from "node:fs";
import { join } from "node:path";
import type { AgentsStatus } from "../../src/agents.ts";
import type { FromHost, ToHost } from "./agents.ts";
import { agentsStatus } from "./agents-status.ts";

/** Electron's side of a utility process: its messages to and from the main process. */
const port = (
  process as unknown as {
    parentPort: { on(e: "message", f: (m: { data: ToHost }) => void): void; postMessage(m: FromHost): void };
  }
).parentPort;

let running: Gateway | null = null;
let state: AgentsStatus["state"] = "off";
let installing = false;
let progress: string | null = null;
let error: string | null = null;
/** Each time the running gateway's agents changed (AgentsStatus.listed). */
let listed = 0;

const say = (m: FromHost) => port.postMessage(m);
const log = (line: string) => say({ type: "log", line });

function status(): AgentsStatus {
  const tailnet = running?.tailnet();
  return agentsStatus({
    state,
    port: running?.port ?? null,
    tailnet: tailnet?.addresses ?? [],
    installing,
    progress,
    error: error ?? tailnet?.error ?? null,
    listed,
  });
}

const tell = () => say({ type: "status", status: status() });

// Tailscale may come up (or go) later: what Settings shows of the tailnet is kept current
setInterval(() => running && tell(), 5000).unref();

async function start(tailnet: boolean, dir: string) {
  if (running) {
    await running.setTailnet(tailnet);
    return tell();
  }
  state = "starting";
  error = null;
  tell();
  const work = join(dir, "work");
  mkdirSync(work, { recursive: true });
  try {
    running = await gateway({
      agents: gatewayAgents(),
      // an empty folder: the agents work only through Llama Chat's tools
      cwd: work,
      state: join(dir, "gateway.json"),
      // another port for a copy being tested beside the user's own app, which has the usual one
      ...(Number(process.env.LLAMACHAT_AGENTS_PORT) > 0
        ? { port: Number(process.env.LLAMACHAT_AGENTS_PORT) }
        : {}),
      tailnet,
      log,
      // what /v1/models lists changed (an agent asked, its names learned): the window lists the models again
      onModels: () => {
        listed++;
        tell();
      },
    });
    state = "on";
  } catch (e) {
    state = "failed";
    error = `The agents couldn't start: ${e instanceof Error ? e.message : String(e)}`;
    throw e;
  } finally {
    tell();
  }
}

async function stop() {
  const g = running;
  running = null;
  state = "off";
  await g?.close();
  tell();
}

async function install() {
  if (installing) return;
  installing = true;
  error = null;
  progress = null;
  tell();
  try {
    await installAdapters({
      onProgress: (line) => {
        log(line);
        progress = line.slice(0, 120);
        tell();
      },
    });
    // a gateway already running serves the agents whose adapters just came, once it has their models (onModels
    // says when); the download is done meanwhile (Claude takes ~10 s to list its own)
    void running
      ?.setAgents(gatewayAgents())
      .catch((e: unknown) =>
        log(`The new agents couldn't be listed: ${e instanceof Error ? e.message : String(e)}`),
      );
  } catch (e) {
    error = `The adapters couldn't be downloaded: ${e instanceof Error ? e.message : String(e)}`;
    throw e;
  } finally {
    installing = false;
    progress = null;
    tell();
  }
}

port.on("message", ({ data: m }) => {
  const work =
    m.type === "start"
      ? start(m.tailnet, m.dir)
      : m.type === "stop"
        ? stop()
        : m.type === "install"
          ? install()
          : (running?.cancel(m.conversation) ?? Promise.resolve());
  work.then(
    () => say({ type: "done", id: m.id }),
    (e: unknown) => say({ type: "done", id: m.id, error: e instanceof Error ? e.message : String(e) }),
  );
});

tell();
